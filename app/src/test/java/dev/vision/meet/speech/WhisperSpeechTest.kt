package dev.vision.meet.speech

import com.k2fsa.sherpa.onnx.OfflineRecognizerResult
import dev.vision.meet.SpeechHint
import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WhisperSpeechTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun result(
        text: String = "कल review", tokens: Array<String> = emptyArray(),
        times: FloatArray = floatArrayOf(),
    ) = OfflineRecognizerResult(text, tokens, times, "", "", "", floatArrayOf(), intArrayOf())

    private fun voice(ms: Int) = ShortArray(16 * ms) { if (it % 2 == 0) 120 else -120 }

    @Test fun incompletePackStopsBeforeNativeLoadingAndHintsPreserveTranscription() {
        val root = temporary.root
        for ((hint, language) in listOf(SpeechHint.MIXED to "", SpeechHint.HINDI to "hi", SpeechHint.ENGLISH to "en")) {
            val engine = WhisperSpeech(root, hint)
            assertFalse(engine.available())
            assertThrows(IllegalStateException::class.java) { engine.start({}, {}) }
            val model = engine.config().modelConfig
            assertEquals(language, model.whisper.language)
            assertEquals("transcribe", model.whisper.task)
            assertFalse(model.whisper.enableTokenTimestamps)
            assertTrue(model.tokens.endsWith("/whisper/small-tokens.txt"))
            assertTrue(model.whisper.encoder.endsWith("/whisper/small-encoder.int8.onnx"))
            assertTrue(model.whisper.decoder.endsWith("/whisper/small-decoder.int8.onnx"))
        }
    }

    @Test fun allWhisperVariantsApplyBoundedTokenRateToEveryWindow() {
        for (pack in WhisperSpeech.Pack.entries) for (hint in SpeechHint.entries) {
            val engine = WhisperSpeech(temporary.root, hint, pack)
            repeat(2) {
                val options = mutableMapOf<String, String>()
                engine.configureWindow { key, value -> options[key] = value }
                val expected = mutableMapOf("max_tokens_per_second" to "18")
                if (hint == SpeechHint.MIXED) expected["language_candidates"] = "en,hi"
                assertEquals(expected, options)
            }
        }
    }

    @Test fun turboUsesSeparateAttentionPackAndLargerMelInput() {
        val engine = WhisperSpeech(temporary.root, pack = WhisperSpeech.Pack.TURBO)
        assertFalse(engine.available())
        assertThrows(IllegalStateException::class.java) { engine.start({}, {}) }
        val config = engine.config()
        assertEquals(128, config.featConfig.featureDim)
        assertEquals(80, WhisperSpeech(temporary.root).config().featConfig.featureDim)
        assertTrue(config.modelConfig.whisper.enableTokenTimestamps)
        assertFalse(config.modelConfig.whisper.enableSegmentTimestamps)
        assertTrue(config.modelConfig.tokens.endsWith("/turbo/turbo-tokens.txt"))
        assertTrue(config.modelConfig.whisper.encoder.endsWith("/turbo/turbo-encoder.int8.onnx"))
        assertTrue(config.modelConfig.whisper.decoder.endsWith("/turbo/turbo-decoder.int8.onnx"))
    }

    @Test fun trelisUsesUnprefixedMixedCodePackWithoutAttentionAndRespectsLanguageHint() {
        for (hint in SpeechHint.entries) {
            val engine = WhisperSpeech(temporary.root, hint, WhisperSpeech.Pack.TRELIS)
            assertFalse(engine.available())
            assertThrows(IllegalStateException::class.java) { engine.start({}, {}) }
            val config = engine.config()
            val model = config.modelConfig
            assertEquals(128, config.featConfig.featureDim)
            assertFalse(model.whisper.enableTokenTimestamps)
            assertEquals(if (hint == SpeechHint.MIXED) "" else hint.code, model.whisper.language)
            assertTrue(model.whisper.encoder.endsWith("/trelis/encoder.int8.onnx"))
            assertTrue(model.whisper.decoder.endsWith("/trelis/decoder.int8.onnx"))
            assertTrue(model.tokens.endsWith("/trelis/tokens.txt"))
        }
    }

    @Test fun silenceDcAndAnIsolatedClickNeverReachDecoder() {
        var released = 0
        val session = OfflineWindowSession({ error("No turns expected") }, { released++ }) { error("Silent window") }
        session.use {
            it.accept(ShortArray(16_000 * 60))
            it.accept(ShortArray(16_000) { 1024 })
            it.accept(voice(20))
            it.finish()
            it.finish()
            assertThrows(IllegalStateException::class.java) { session.accept(voice(20)) }
        }
        session.close()
        assertEquals(1, released)
    }

    @Test fun arbitraryFeedSizesKeepAbsoluteTimesAcrossSilenceAndPartialFinalFrame() {
        val pcm = ShortArray(16_000) + voice(600) + ShortArray(16_000) + voice(407)
        fun run(block: Int): List<Turn> {
            val turns = mutableListOf<Turn>()
            OfflineWindowSession({ turns.add(it) }, {}) { result() }.use {
                for (i in pcm.indices step block) it.accept(pcm.copyOfRange(i, minOf(i + block, pcm.size)))
                it.finish()
                it.finish()
            }
            return turns
        }
        assertEquals(listOf(
            Turn(1, 840, 1760, "कल review"),
            Turn(2, 2440, 3007, "कल review")
        ), run(137))
        assertEquals(run(1600), run(pcm.size))
    }

    @Test fun continuousInputHasBoundedWindowsAndNoPaddedEvidence() {
        val sizes = mutableListOf<Int>()
        val turns = mutableListOf<Turn>()
        OfflineWindowSession({ turns.add(it) }, {}) { audio ->
            assertTrue(audio.all { it in -1f..1f })
            sizes += audio.size
            result()
        }.use {
            it.accept(voice(33_730))
            it.finish()
        }
        assertEquals(listOf(256_000, 256_000, 27_680), sizes)
        assertEquals(listOf(0L, 16_000L, 32_000L), turns.map { it.startMs })
        assertEquals(listOf(16_000L, 32_000L, 33_730L), turns.map { it.endMs })
        assertTrue(turns.all { it.wordTimesMs.isEmpty() })
    }

    @Test fun hardBoundaryPreservesTinySpeechTailsAcrossFinishAndPause() {
        for (duration in listOf(16_001, 16_060, 16_999, 32_060)) {
            for (trailingSilence in listOf(0, 1_000)) {
                val turns = mutableListOf<Turn>()
                val audio = voice(duration)
                var active = 0
                OfflineWindowSession({ turns.add(it) }, {}) { window ->
                    assertTrue(window.size in 16_000..256_000)
                    active += window.count { it != 0f }
                    result()
                }.use {
                    it.accept(audio)
                    it.accept(ShortArray(16 * trailingSilence))
                    it.finish()
                }
                assertEquals(audio.size, active)
                assertEquals(0L, turns.first().startMs)
                assertTrue(turns.zipWithNext().all { (a, b) -> a.endMs == b.startMs })
                if (trailingSilence == 0) assertEquals(duration.toLong(), turns.last().endMs)
                else assertTrue(turns.last().endMs - duration in 140L..180L)
            }
        }
    }

    @Test fun acceptsOnlyCredibleAlignedWordStarts() {
        val tokens = arrayOf(" कल", " review")
        fun turn(vararg seconds: Float) =
            checkNotNull(offlineTurn(1, 2_000, 3_000, result(" कल review ", tokens, seconds)))
        assertEquals(listOf(2_100L, 2_540L), turn(.1f, .54f).wordTimesMs)
        for (bad in listOf(turn(), turn(0f), turn(.6f, .5f), turn(.5f, .5f),
            turn(.1f, 1f), turn(-.1f, .2f), turn(Float.NaN, .2f))) {
            assertEquals(Turn(1, 2_000, 3_000, "कल review"), bad)
        }
        assertNull(offlineTurn(4, 0, 300, result(" ... ")))
    }

    @Test fun referenceOnlyCountsEmptyWindowsWithoutRetimingOrRenumberingLaterWords() {
        val turns = mutableListOf<Turn>()
        var empty = 0
        var calls = 0
        OfflineWindowSession({ turns.add(it) }, {}, { empty++ }) {
            if (++calls == 2) result("Today") else result(" ... ")
        }.use {
            repeat(3) { _ -> it.accept(voice(500) + ShortArray(16_000)) }
            it.finish()
        }
        assertEquals(2, empty)
        assertEquals(Turn(1, 1_340, 2_160, "Today"), turns.single())
    }

    @Test fun referenceRejectsAnEntirelyEmptyRunAndNeverSwallowsNativeErrors() {
        for (fail in listOf(false, true)) {
            var empty = 0
            var released = 0
            assertThrows(IllegalStateException::class.java) {
                OfflineWindowSession({}, { released++ }, { empty++ }) {
                    if (fail) error("Synthetic native failure")
                    result("")
                }.use {
                    it.accept(voice(500))
                    it.finish()
                }
            }
            assertEquals(if (fail) 0 else 1, empty)
            assertEquals(1, released)
        }
    }

    @Test fun emptyActiveDecodeAndDecoderFailuresFailClosedAndReleaseTheSession() {
        for (bad in listOf("", " ... ", null)) {
            val turns = mutableListOf<Turn>()
            var calls = 0
            var released = 0
            val session = OfflineWindowSession({ turns.add(it) }, { released++ }) {
                if (++calls == 1) result("First")
                else result(bad ?: error("Synthetic decoder failure"))
            }
            assertThrows(IllegalStateException::class.java) {
                session.use {
                    repeat(3) { session.accept(voice(500) + ShortArray(16_000)) }
                    session.finish()
                }
            }
            assertEquals(2, calls)
            assertEquals(1, released)
            assertEquals(Turn(1, 0, 660, "First"), turns.single())
        }
    }
}
