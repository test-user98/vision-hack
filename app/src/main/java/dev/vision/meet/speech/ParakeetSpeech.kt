package dev.vision.meet.speech

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import dev.vision.meet.SpeechEngine
import dev.vision.meet.StreamingSpeech
import dev.vision.meet.Turn
import java.io.File

/** English-only benchmark control. Run on sealed fixtures, never for live captions. */
internal class ParakeetSpeech(root: File, private val onEmpty: (() -> Unit)? = null) : SpeechEngine {
    private val folder = File(root, "parakeet")
    private val encoder = File(folder, "encoder.int8.onnx")
    private val decoder = File(folder, "decoder.int8.onnx")
    private val joiner = File(folder, "joiner.int8.onnx")
    private val tokens = File(folder, "tokens.txt")

    // Deployment verifies hashes. Check the four v2 components again before loading JNI.
    override fun available() = encoder.isFile && encoder.length() == 652_282_309L &&
        decoder.isFile && decoder.length() == 7_257_753L &&
        joiner.isFile && joiner.length() == 1_739_080L &&
        tokens.isFile && tokens.length() == 9_384L

    internal fun config() = OfflineRecognizerConfig(
        // Keep the NeMo recognizer's default feature settings for this export.
        featConfig = FeatureConfig(sampleRate = 16_000),
        modelConfig = OfflineModelConfig(
            transducer = OfflineTransducerModelConfig(
                encoder = encoder.path, decoder = decoder.path, joiner = joiner.path,
            ),
            tokens = tokens.path, modelType = "nemo_transducer", numThreads = 3, provider = "cpu",
        ),
        decodingMethod = "greedy_search",
    )

    override fun start(onPartial: (String) -> Unit, onTurn: (Turn) -> Unit): StreamingSpeech {
        check(available()) { "Parakeet pack missing or incomplete" }
        return offlineSession(config(), onTurn, onEmpty)
    }
}
