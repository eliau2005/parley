package app.parley.speech.voice

import app.parley.speech.audio.SAMPLE_RATE
import app.parley.speech.recognition.THREADS
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.File

internal fun interface VoiceEmbedder {
    /** A unit vector that is similar for two recordings of the same voice. */
    fun embed(samples: FloatArray): FloatArray
}

internal class SherpaEmbedder(model: File) : VoiceEmbedder, AutoCloseable {
    private val extractor = SpeakerEmbeddingExtractor(
        config = SpeakerEmbeddingExtractorConfig(model = model.path, numThreads = THREADS, debug = false, provider = "cpu"),
    )

    override fun embed(samples: FloatArray): FloatArray {
        val stream = extractor.createStream()
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            stream.inputFinished()
            return extractor.compute(stream).unit()
        } finally {
            stream.release()
        }
    }

    override fun close() = extractor.release()
}
