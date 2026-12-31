package app.parley.speech.work

import app.parley.core.CallLanguages
import app.parley.core.ModelState
import app.parley.core.SpeechModelInfo
import app.parley.speech.models.ModelStore
import app.parley.speech.recognition.NemoTransducer
import app.parley.speech.recognition.SpeechRecognizer
import app.parley.speech.recognition.StreamingZipformer
import app.parley.speech.recognition.StretchRecognizer
import app.parley.speech.voice.SherpaEmbedder
import app.parley.speech.voice.VoiceEmbedder

/** The loaded models. Used by one transcription at a time. */
internal interface SpeechEngines {
    /** Are the models of the user's languages there and undamaged, those for [languages] among them? */
    suspend fun ready(languages: Set<String> = emptySet()): Boolean
    /** Quicker, and without a look inside the files. */
    val present: Boolean
    /** The models to hear [languages] with, of those that the user's languages need. */
    fun models(languages: Set<String>): List<SpeechModelInfo>
    /** For a model that hears a whole call. */
    fun streaming(model: SpeechModelInfo): SpeechRecognizer
    /** For a model that hears a stretch of speech at a time. */
    fun stretches(model: SpeechModelInfo): StretchRecognizer
    fun embedder(): VoiceEmbedder
    fun release()
}

/** Loads each model when it is first needed. */
internal class SherpaEngines(private val store: ModelStore) : SpeechEngines {
    private val streaming = mutableMapOf<String, StreamingZipformer>()
    private val stretches = mutableMapOf<String, NemoTransducer>()
    private var embedder: SherpaEmbedder? = null

    override suspend fun ready(languages: Set<String>) = store.verify() &&
        store.files.map { it.path }.containsAll(models(languages).flatMap { it.files.all }.map { it.path })

    override fun models(languages: Set<String>): List<SpeechModelInfo> {
        val needed = store.files.map { it.path }
        return CallLanguages.modelsAmong(languages) { it.files.encoder.path in needed }
    }

    override val present get() = store.state.value == ModelState.Ready

    override fun streaming(model: SpeechModelInfo): SpeechRecognizer = streaming.getOrPut(model.id) {
        model.files.run { StreamingZipformer(store.file(encoder), store.file(decoder), store.file(joiner), store.file(tokens)) }
    }

    override fun stretches(model: SpeechModelInfo): StretchRecognizer = stretches.getOrPut(model.id) {
        model.files.run { NemoTransducer(store.file(encoder), store.file(decoder), store.file(joiner), store.file(tokens)) }
    }

    override fun embedder(): VoiceEmbedder = embedder ?: SherpaEmbedder(store.file(CallLanguages.VOICES)).also { embedder = it }

    override fun release() {
        streaming.values.forEach { it.close() }
        stretches.values.forEach { it.close() }
        embedder?.close()
        streaming.clear()
        stretches.clear()
        embedder = null
    }
}
