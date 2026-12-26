package app.parley.speech

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import app.parley.core.AudioAccess
import app.parley.core.AudioFormats
import app.parley.core.CallLanguages
import app.parley.core.ModelFile
import app.parley.core.RecordingRepository
import app.parley.core.SettingsRepository
import app.parley.core.TranscriptRepository
import app.parley.core.TranscriptionController
import app.parley.speech.audio.MediaCodecDecoder
import app.parley.speech.gemini.AudioFile
import app.parley.speech.gemini.GeminiCatalogue
import app.parley.speech.gemini.GeminiEngine
import app.parley.speech.gemini.GeminiKeyStore
import app.parley.speech.gemini.GeminiQuota
import app.parley.speech.gemini.KeystoreBox
import app.parley.speech.models.ModelStore
import app.parley.speech.voice.VoiceBook
import app.parley.speech.work.CallTranscriber
import app.parley.speech.work.GeminiAvailability
import app.parley.speech.work.NetworkStatus
import app.parley.speech.work.RequestQueue
import app.parley.speech.work.ScratchStore
import app.parley.speech.work.SherpaEngines
import app.parley.speech.work.SpeechWork
import app.parley.speech.work.SpeechWorkerFactory
import app.parley.speech.work.TranscriptionRunner
import app.parley.speech.work.isFromOutside
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileNotFoundException
import java.io.OutputStream

/**
 * Everything about turning calls into text. Create one per process. WorkManager is first used when work is scheduled, so
 * this may be built while the app is still putting its WorkManager configuration together, but [start] may not.
 */
class SpeechModule(
    context: Context, recordings: RecordingRepository, transcripts: TranscriptRepository, settings: SettingsRepository,
    audio: AudioAccess, appScope: CoroutineScope,
) {
    private val app = context.applicationContext
    /** Voiceprints and the key must not end up in a backup. */
    private val home = File(app.noBackupFilesDir, "speech").apply { mkdirs() }
    private val pcm = File(app.cacheDir, "speech-pcm")

    private val http = OkHttpClient()
    private val db = SpeechDb(app, File(home, "speech.db"))
    private val models = ModelStore(File(home, "models"), http, filesHere(), onDamaged = { controller.downloadModels(allowMetered = false) })
    private val engines = SherpaEngines(models)
    private val voices = VoiceBook(db, recordings)
    private val queue = RequestQueue(db)
    private val scratch = ScratchStore(File(home, "parts"))
    private val geminiKey = GeminiKeyStore(File(home, "gemini.key"), KeystoreBox())
    private val quota = GeminiQuota(File(home, "gemini-quota.json"))
    private val catalogue = GeminiCatalogue(File(home, "gemini-models.json"))
    private val gemini = GeminiEngine(http, quota, catalogue)

    private val work = SpeechWork { WorkManager.getInstance(app) }

    private val availability = object : GeminiAvailability {
        override fun blockedUntil(model: String?) = gemini.blockedUntil(model)
        override fun isRefused(model: String?) = gemini.isRefused(model)
    }

    private val runner = TranscriptionRunner(
        recordings, transcripts, settings, queue,
        CallTranscriber(audio, MediaCodecDecoder(app), engines, gemini, geminiKey, voices, pcm, open = ::audioFile),
        engines, { geminiKey.isSet.value }, availability, voices, scratch, Network(app),
        endedFromOutside = ::lastEndedFromOutside,
    )
    private val speech = SpeechController(
        recordings, transcripts, settings, queue, runner, work, models, voices, scratch, gemini, geminiKey,
        quota, catalogue, appScope,
    )

    val controller: TranscriptionController get() = speech

    val workerFactory: WorkerFactory = SpeechWorkerFactory({ runner }, work, { models }, speech::onModelsReady)

    /** Call once at app start, when WorkManager can be used. */
    fun start() {
        // Left behind if the process died while decoding.
        pcm.listFiles()?.forEach { it.delete() }
        speech.start()
    }

    /** What is needed is in the settings, which take a moment to read. Until then, what the phone has tells it well enough. */
    private fun filesHere(): List<ModelFile> {
        fun here(file: ModelFile) = File(home, "models/${file.path}").length() == file.bytes
        val languages = CallLanguages.ALL.filter { language -> language.model.files.all.all(::here) }.ifEmpty { CallLanguages.ALL }
        return CallLanguages.files(languages.map { it.code }.toSet())
    }

    private fun lastEndedFromOutside() = app.getSystemService(ActivityManager::class.java)
        .getHistoricalProcessExitReasons(app.packageName, 0, 1).firstOrNull()?.let { isFromOutside(it.reason) } == true

    private fun audioFile(address: String): AudioFile {
        val uri = Uri.parse(address)
        val resolver = app.contentResolver
        val open = { resolver.openInputStream(uri) ?: throw FileNotFoundException() }
        val known = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1
        val size = if (known >= 0) known else open().use { it.copyTo(OutputStream.nullOutputStream()) }
        val type = resolver.getType(uri)?.takeIf { it.startsWith("audio/") } ?: AudioFormats.typeOf(uri.path.orEmpty())
        // Android's names for these are not among those Gemini lists.
        val forGemini = when (type) { "audio/mp4" -> "audio/m4a"; "audio/x-wav" -> "audio/wav"; "audio/aac-adts" -> "audio/aac"; else -> type }
        return AudioFile(size, forGemini, open)
    }

    private class Network(context: Context) : NetworkStatus {
        private val manager = context.getSystemService(ConnectivityManager::class.java)
        private fun has(capability: Int) = manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(capability) == true
        override val online get() = has(NetworkCapabilities.NET_CAPABILITY_INTERNET) && has(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        override val unmetered get() = online && has(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}
