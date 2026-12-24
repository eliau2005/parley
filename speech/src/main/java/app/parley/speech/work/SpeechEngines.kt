package app.parley.speech.work

import app.parley.core.ModelState
import app.parley.speech.models.ModelStore
import app.parley.speech.models.Models
import app.parley.speech.recognition.SherpaRecognizer
import app.parley.speech.recognition.SpeechRecognizer
import app.parley.speech.voice.SherpaEmbedder
import app.parley.speech.voice.VoiceEmbedder

/** The loaded models. Used by one transcription at a time. */
internal interface SpeechEngines {
    /** Are the model files there and undamaged? */
    suspend fun ready(): Boolean
    /** Quicker, and without a look inside the files. */
    val present: Boolean
    fun recognizer(): SpeechRecognizer
    fun embedder(): VoiceEmbedder
    fun release()
}

/** Loads each model when it is first needed. */
internal class SherpaEngines(private val store: ModelStore) : SpeechEngines {
    private var recognizer: SherpaRecognizer? = null
    private var embedder: SherpaEmbedder? = null

    override suspend fun ready() = store.verify()
    override val present get() = store.state.value == ModelState.Ready

    override fun recognizer(): SpeechRecognizer = recognizer
        ?: SherpaRecognizer(store.file(Models.ENCODER), store.file(Models.DECODER), store.file(Models.JOINER), store.file(Models.TOKENS))
            .also { recognizer = it }

    override fun embedder(): VoiceEmbedder = embedder ?: SherpaEmbedder(store.file(Models.VOICES)).also { embedder = it }

    override fun release() {
        recognizer?.close()
        embedder?.close()
        recognizer = null
        embedder = null
    }
}
