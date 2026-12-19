package dev.vision.meet.speech

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import dev.vision.meet.SpeechEngine
import dev.vision.meet.SpeechHint
import dev.vision.meet.StreamingSpeech
import dev.vision.meet.Turn
import java.io.File

private const val RATE = 16_000

/** Only for replay of a sealed recording. The caller keeps the live streaming engine separate. */
internal class WhisperSpeech(
    root: File, private val hint: SpeechHint = SpeechHint.MIXED, private val pack: Pack = Pack.SMALL,
    private val onEmpty: (() -> Unit)? = null,
) : SpeechEngine {
    enum class Pack(
        val folder: String, val prefix: String, val encoderBytes: Long, val decoderBytes: Long,
        val featureDim: Int, val tokenTimestamps: Boolean,
    ) {
        SMALL("whisper", "small-", 112_442_483L, 262_226_114L, 80, false),
        TURBO("turbo", "turbo-", 674_716_477L, 361_152_887L, 128, true),
        TRELIS("trelis", "", 766_590_125L, 1_008_201_478L, 128, false),
    }

    private val folder = File(root, pack.folder)
    private val encoder = File(folder, pack.prefix + "encoder.int8.onnx")
    private val decoder = File(folder, pack.prefix + "decoder.int8.onnx")
    private val tokens = File(folder, pack.prefix + "tokens.txt")

    // Deployment verifies the SHA-256 pins. Reject an incomplete installation before JNI.
    override fun available() = encoder.isFile && encoder.length() == pack.encoderBytes &&
        decoder.isFile && decoder.length() == pack.decoderBytes &&
        tokens.isFile && tokens.length() == 816_730L

    internal fun config() = OfflineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = RATE, featureDim = pack.featureDim),
        modelConfig = OfflineModelConfig(
            whisper = OfflineWhisperModelConfig(
                encoder = encoder.path, decoder = decoder.path,
                language = if (hint == SpeechHint.MIXED) "" else hint.code,
                task = "transcribe", tailPaddings = 300,
                // Only our pinned Turbo export supplies attention outputs for DTW alignment.
                enableTokenTimestamps = pack.tokenTimestamps, enableSegmentTimestamps = false,
            ),
            tokens = tokens.path, numThreads = 3, provider = "cpu",
        )
    )

    internal fun configureWindow(setOption: (String, String) -> Unit) {
        // Bounded replay trial. Sherpa 2.0.4 defaults to 6 tokens per unpadded second,
        // which can truncate Hindi mid-phrase. Keep its separate context limit intact.
        setOption("max_tokens_per_second", "18")
        if (hint == SpeechHint.MIXED) setOption("language_candidates", "en,hi")
    }

    override fun start(onPartial: (String) -> Unit, onTurn: (Turn) -> Unit): StreamingSpeech {
        check(available()) { "Whisper pack missing or incomplete" }
        return offlineSession(config(), onTurn, onEmpty) { stream ->
            configureWindow(stream::setOption)
        }
    }
}
