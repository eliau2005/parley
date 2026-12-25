package app.parley.speech.recognition

import app.parley.speech.audio.SAMPLE_RATE
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File

/** More threads than two were slower on the phone. */
internal const val THREADS = 2

/** For [app.parley.core.ModelType.ZIPFORMER2_STREAMING]. */
internal class StreamingZipformer(encoder: File, decoder: File, joiner: File, tokens: File) : SpeechRecognizer, AutoCloseable {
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
            return result.tokens.zip(result.timestamps.asIterable()).mapIndexed { i, (text, at) -> Token(text, at, result.ysProbs.getOrNull(i)) }
        }

        private fun decode() {
            while (recognizer.isReady(stream)) recognizer.decode(stream)
        }

        override fun close() = stream.release()
    }

    override fun close() = recognizer.release()
}

/** For [app.parley.core.ModelType.NEMO_TRANSDUCER]. */
internal class NemoTransducer(encoder: File, decoder: File, joiner: File, tokens: File) : StretchRecognizer, AutoCloseable {
    private val recognizer = OfflineRecognizer(
        config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(encoder.path, decoder.path, joiner.path),
                tokens = tokens.path,
                numThreads = THREADS,
                modelType = "nemo_transducer",
            ),
        ),
    )

    override fun recognize(samples: FloatArray): List<Token> {
        val stream = recognizer.createStream()
        try {
            // Half a second of silence, so that the last word is written too.
            stream.acceptWaveform(samples + FloatArray(SAMPLE_RATE / 2), SAMPLE_RATE)
            recognizer.decode(stream)
            val result = recognizer.getResult(stream)
            return result.tokens.zip(result.timestamps.asIterable()) { text, at -> Token(text, at) }
        } finally {
            stream.release()
        }
    }

    override fun close() = recognizer.release()
}
