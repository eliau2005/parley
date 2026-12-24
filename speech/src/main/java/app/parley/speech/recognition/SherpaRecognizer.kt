package app.parley.speech.recognition

import app.parley.speech.audio.SAMPLE_RATE
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File

/** More threads than two were slower on the phone. */
internal const val THREADS = 2

internal class SherpaRecognizer(encoder: File, decoder: File, joiner: File, tokens: File) : SpeechRecognizer, AutoCloseable {
    private val recognizer = OnlineRecognizer(
        config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(encoder.path, decoder.path, joiner.path),
                tokens = tokens.path,
                numThreads = THREADS,
                modelType = "zipformer2",
            ),
            enableEndpoint = false,
            decodingMethod = "modified_beam_search",
            maxActivePaths = 4,
        ),
    )

    override fun open() = object : SpeechRecognizer.Session {
        private val stream = recognizer.createStream()

        override fun accept(samples: FloatArray) {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            decode()
        }

        override fun finish(): List<Token> {
            stream.inputFinished()
            decode()
            val result = recognizer.getResult(stream)
            return result.tokens.zip(result.timestamps.asIterable()) { text, at -> Token(text, at) }
        }

        private fun decode() {
            while (recognizer.isReady(stream)) recognizer.decode(stream)
        }

        override fun close() = stream.release()
    }

    override fun close() = recognizer.release()
}
