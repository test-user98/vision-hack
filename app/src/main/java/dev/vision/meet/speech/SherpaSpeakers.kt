package dev.vision.meet.speech

import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import dev.vision.meet.SpeakerEngine
import dev.vision.meet.Turn
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToLong

class SherpaSpeakers(root: File, private val speakerCount: Int? = null) : SpeakerEngine {
    private val segmentation = File(root, "speech/segmentation.int8.onnx")
    private val embedding = File(root, "speech/titanet.onnx")

    override fun available() = segmentation.length() > 1_000_000 && embedding.length() > 39_000_000

    internal fun config(): OfflineSpeakerDiarizationConfig {
        // Only a retry can confirm a count. Sample each ten-second window more
        // often for groups. Auto and two-voice meetings keep the four-second stride.
        val denser = speakerCount != null && speakerCount >= 3
        return OfflineSpeakerDiarizationConfig(
            segmentation = OfflineSpeakerSegmentationModelConfig(
                pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(
                    model = segmentation.path, windowShiftRatio = if (denser) 0.2f else 0.4f,
                ),
                numThreads = 2,
            ),
            embedding = SpeakerEmbeddingExtractorConfig(model = embedding.path, numThreads = 2),
            // Positive values request an exact count and bypass the automatic threshold.
            clustering = FastClusteringConfig(numClusters = speakerCount ?: -1, threshold = 0.71f),
            minDurationOn = 0.2f, minDurationOff = 0.2f,
        )
    }

    override fun label(pcm: File, turns: List<Turn>): List<Turn> {
        if (turns.isEmpty()) return emptyList()
        check(available()) { "Speaker model files missing or incomplete" }
        val engine = OfflineSpeakerDiarization(config = config())
        val spans = try {
            check(engine.sampleRate() == 16_000)
            engine.process(readPcm(pcm)).map { segment ->
                SpeakerSpan(
                    (segment.start * 1000).roundToLong().coerceAtLeast(0L),
                    (segment.end * 1000).roundToLong(), segment.speaker,
                )
            }
        } finally {
            engine.release()
        }
        check(spans.isNotEmpty()) { "No speaker activity detected" }
        // PCM16 mono at 16 kHz. Overlap may continue beyond the last decoded word.
        return alignSpeakers(turns, spans, durationMs = pcm.length() / 32L)
    }
}

// sherpa's offline API takes a single FloatArray. Convert from disk in blocks
// so we never retain an additional full PCM byte array on the Java heap.
internal fun readPcm(file: File): FloatArray {
    val count = file.length() / 2
    // Include a buffer for capture stopping just beyond the 30-minute limit.
    require(count in 1L..(31L * 60 * 16_000)) { "Invalid PCM duration" }
    val runtime = Runtime.getRuntime()
    val room = runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory()
    check(count * 4 + 16L * 1024 * 1024 < room) { "Insufficient memory for speaker pass" }
    val result = FloatArray(count.toInt())
    val block = ByteArray(32 * 1024)
    val shorts = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    DataInputStream(file.inputStream()).use { input ->
        var offset = 0
        while (offset < result.size) {
            val size = minOf(shorts.capacity(), result.size - offset)
            input.readFully(block, 0, size * 2)
            for (index in 0 until size) result[offset + index] = shorts.get(index) / 32768f
            offset += size
        }
    }
    return result
}
