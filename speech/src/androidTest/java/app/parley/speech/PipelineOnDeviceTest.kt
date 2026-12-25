package app.parley.speech

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.parley.core.AudioAccess
import app.parley.core.CallApp
import app.parley.core.CallLanguages
import app.parley.core.Direction
import app.parley.core.Engine
import app.parley.core.LibraryFilter
import app.parley.core.LibraryItem
import app.parley.core.ModelState
import app.parley.core.Recording
import app.parley.core.RecordingRepository
import app.parley.core.Speaker
import app.parley.core.TranscriptStatus
import app.parley.core.TranscriptionPhase
import app.parley.core.Turn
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
import app.parley.speech.work.GeminiConsent
import app.parley.speech.work.Scratch
import app.parley.speech.work.SherpaEngines
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.time.Instant

/**
 * Speed and quality on a real phone. Reads from the test app's external files directory, `speech-test/`:
 * `models/` with the files of all languages under their paths in CallLanguages, and `audio/` with recordings called
 * `separate_he_*.ogg` or `mix_he-en_*.ogg`, where the middle has the languages to choose from. Next to a recording, `<name>.txt` may hold what was said, one `me: ...` or `other: ...` line per turn.
 * Separate ones run first, so that the user's voice is known for the mixes. Results go to logcat under ParleySpeechTest;
 * they are numbers only. Without the files the test is skipped.
 */
@RunWith(AndroidJUnit4::class)
class PipelineOnDeviceTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val input = File(app.getExternalFilesDir(null), "speech-test")
    private val scratchDir = File(app.cacheDir, "speech-test")

    @Test fun transcribesTestCalls() = runBlocking {
        val calls = File(input, "audio").listFiles { f -> f.extension != "txt" }.orEmpty()
            .sortedWith(compareBy({ !it.name.startsWith("separate") }, { it.name }))
        val models = ModelStore(File(input, "models"), OkHttpClient(), CallLanguages.files(CallLanguages.ALL.map { it.code }.toSet()))
        assumeTrue("No test calls", calls.isNotEmpty())
        assumeTrue("No models", models.state.value == ModelState.Ready)
        assertTrue("Damaged models", models.verify())

        scratchDir.deleteRecursively()
        scratchDir.mkdirs()
        val db = SpeechDb(app, File(scratchDir, "speech.db"))
        val voices = VoiceBook(db, NoLibrary)
        val engines = SherpaEngines(models)
        val http = OkHttpClient()
        val transcriber = CallTranscriber(
            FileAudio, MediaCodecDecoder(app), engines, GeminiEngine(http, GeminiQuota(File(scratchDir, "quota")), GeminiCatalogue(File(scratchDir, "models.json"))),
            GeminiKeyStore(File(scratchDir, "key"), KeystoreBox("parley.test")), voices, File(scratchDir, "pcm"),
        ) { AudioFile(0, "audio/ogg") { throw IOException() } }

        try {
            calls.forEachIndexed { i, call -> check(i, call, transcriber, voices) }
        } finally {
            engines.release()
            db.close()
            scratchDir.deleteRecursively()
        }
    }

    private suspend fun check(number: Int, call: File, transcriber: CallTranscriber, voices: VoiceBook) {
        val separate = call.name.startsWith("separate")
        val starts = LinkedHashMap<TranscriptionPhase, Long>()
        val languages = call.name.substringAfter('_').substringBefore('_').split('-').toSet()
        val began = System.nanoTime()
        val done = transcriber.transcribe(recording(call), listOf(Engine.ON_DEVICE), languages, true, NoScratch, GeminiConsent { false }) { phase, _ ->
            starts.getOrPut(phase) { System.nanoTime() }
        }
        val ended = System.nanoTime()
        done.voices?.let(voices::save)
        val turns = done.transcript.turns
        val times = starts.entries.toList()
        val phases = times.mapIndexed { i, (phase, at) -> "$phase ${((times.getOrNull(i + 1)?.value ?: ended) - at) / 1_000_000} ms" }
        val seconds = (turns.lastOrNull()?.endMs ?: 0) / 1000
        Log.i(TAG, "call $number: ${if (separate) "separate" else "mix"}, about $seconds s, ${turns.size} turns, took ${(ended - began) / 1_000_000} ms, $phases")
        Log.i(TAG, "call $number: Java heap ${Runtime.getRuntime().run { totalMemory() - freeMemory() } shr 20} MB, native ${Debug.getNativeHeapAllocatedSize() shr 20} MB")

        assertTrue("call $number has no text", turns.isNotEmpty())
        assertEquals("call $number: wrong layout", separate, done.voices?.separate ?: separate)
        assertTrue(turns.zipWithNext().all { (a, b) -> a.startMs <= b.startMs })
        if (separate) assertFalse(turns.any { it.speaker == Speaker.UNKNOWN })

        val expected = File(call.path.substringBeforeLast('.') + ".txt").takeIf { it.exists() } ?: return
        compare(number, expected.readLines(), turns)
    }

    /** Words found in both, by longest common subsequence, and how many of them are on the right side. */
    private fun compare(number: Int, expected: List<String>, turns: List<Turn>) {
        val want = expected.flatMap { line ->
            val me = line.startsWith("me:")
            words(line.substringAfter(':')).map { it to if (me) Speaker.ME else Speaker.OTHER }
        }
        val got = turns.flatMap { turn -> words(turn.text).map { it to turn.speaker } }
        val best = Array(want.size + 1) { IntArray(got.size + 1) }
        for (i in want.indices.reversed()) for (j in got.indices.reversed()) {
            best[i][j] = if (want[i].first == got[j].first) best[i + 1][j + 1] + 1 else maxOf(best[i + 1][j], best[i][j + 1])
        }
        var i = 0
        var j = 0
        var right = 0
        while (i < want.size && j < got.size) when {
            want[i].first == got[j].first -> { if (want[i].second == got[j].second) right++; i++; j++ }
            best[i + 1][j] >= best[i][j + 1] -> i++
            else -> j++
        }
        val common = best[0][0]
        val named = turns.all { it.speaker == Speaker.ME || it.speaker == Speaker.OTHER }
        Log.i(TAG, "call $number: ${want.size} words expected, ${got.size} heard, $common in common, ${if (named) "$right on the right side" else "voices unnamed"}")
        assertTrue("call $number: too few words recognised", common >= .5 * want.size)
        if (named) assertTrue("call $number: speakers mixed up", right >= .8 * common)
    }

    private fun words(text: String) = text.replace('-', ' ').replace('\u05BE', ' ').replace(Regex("[^\\p{L}\\p{N}\\s]"), "")
        .split(Regex("\\s+")).filter { it.isNotEmpty() }

    @Test fun keystoreKeepsAKey() {
        val file = File(app.cacheDir, "key-test")
        val store = GeminiKeyStore(file, KeystoreBox("parley.test"))
        store.save("a key")
        assertFalse("a key" in String(file.readBytes()))
        assertEquals("a key", GeminiKeyStore(file, KeystoreBox("parley.test")).read())
        store.clear()
    }

    private fun recording(file: File) = Recording(
        file.path, Instant.now(), Direction.INCOMING, CallApp.OTHER, null, null, 0, file.length(), "file://${file.path}", null, TranscriptStatus.NONE,
    )

    private object FileAudio : AudioAccess {
        override fun playbackUri(recording: Recording) = recording.localUri
        override suspend fun openForDecoding(recording: Recording) = recording.localUri!!
        override fun releaseTemp(uri: String) = Unit
    }

    /** The test calls belong to nobody. */
    private object NoLibrary : RecordingRepository by unused() {
        override fun library(query: String, filter: LibraryFilter, partyKey: String?): Flow<List<LibraryItem>> = flowOf(emptyList())
    }

    private object NoScratch : Scratch {
        override fun get(name: String): ByteArray? = null
        override fun put(name: String, bytes: ByteArray) = Unit
    }

    private companion object { const val TAG = "ParleySpeechTest" }
}

private inline fun <reified T> unused(): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> error("${method.name} is not used here") } as T
