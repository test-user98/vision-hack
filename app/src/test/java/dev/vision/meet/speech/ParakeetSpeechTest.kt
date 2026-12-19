package dev.vision.meet.speech

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult
import dev.vision.meet.Turn
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ParakeetSpeechTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun offlineTdtUsesOnlyItsOwnLocalFilesAndCpu() {
        val config = ParakeetSpeech(temporary.root).config()
        assertEquals(16_000, config.featConfig.sampleRate)
        assertEquals(FeatureConfig(), config.featConfig)
        assertEquals("greedy_search", config.decodingMethod)
        val model = config.modelConfig
        assertFalse(model.debug)
        assertEquals("cpu", model.provider)
        assertEquals(3, model.numThreads)
        assertEquals("nemo_transducer", model.modelType)
        val folder = File(temporary.root, "parakeet")
        assertEquals(File(folder, "encoder.int8.onnx").path, model.transducer.encoder)
        assertEquals(File(folder, "decoder.int8.onnx").path, model.transducer.decoder)
        assertEquals(File(folder, "joiner.int8.onnx").path, model.transducer.joiner)
        assertEquals(File(folder, "tokens.txt").path, model.tokens)
    }

    @Test fun absentOrTruncatedPackFailsBeforeNativeLoadingOrCallbacks() {
        val engine = ParakeetSpeech(temporary.root)
        fun refused() {
            assertFalse(engine.available())
            assertThrows(IllegalStateException::class.java) {
                engine.start({ fail("Unexpected partial") }, { fail("Unexpected turn") })
            }
        }
        refused()
        val folder = temporary.newFolder("parakeet")
        for (file in listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt")) {
            File(folder, file).writeBytes(ByteArray(4))
        }
        refused()
    }

    @Test fun transducerSubwordsNeedExactReconstructionAndDistinctWordTimes() {
        val window = Turn(2, 4_000, 5_000, "Pricing confirmed.")
        val aligned = OfflineRecognizerResult(
            window.text, arrayOf("▁Pric", "ing", "▁confirmed", "."),
            floatArrayOf(.08f, .08f, .48f, .72f), "", "", "", floatArrayOf(), intArrayOf(),
        )
        fun turn(result: OfflineRecognizerResult) = offlineTurn(2, 4_000, 5_000, result)
        assertEquals(window.copy(wordTimesMs = listOf(4_080L, 4_480L)), turn(aligned))
        assertEquals(window, turn(aligned.copy(timestamps = floatArrayOf(.08f, .08f, .08f, .72f))))
        assertEquals(window, turn(aligned.copy(timestamps = floatArrayOf(.08f, .08f, .48f, 1f))))
        assertEquals(window, turn(aligned.copy(tokens = arrayOf("▁Price", "ing", "▁confirmed", "."))))
        assertNull(turn(aligned.copy(text = "…")))
    }
}
