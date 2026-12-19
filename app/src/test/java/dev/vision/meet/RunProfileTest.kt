package dev.vision.meet

import dev.vision.meet.speech.canResetEndpoint
import dev.vision.meet.speech.ParakeetSpeech
import dev.vision.meet.speech.SherpaSpeech
import dev.vision.meet.speech.WhisperSpeech
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RunProfileTest {
    @Test fun existingMeetingKeysStillMeanMixedSpeech() {
        for (preset in listOf("cpu", "fast", "balanced")) {
            val profile = RunProfile.parse(preset)
            assertEquals(SpeechHint.MIXED, profile.hint)
            assertEquals(preset, profile.key)
        }
    }

    @Test fun theLanguageIsIndependentOfTheRuntimeAndEncoder() {
        for (preset in RunProfile.presets) {
            for (hint in SpeechHint.entries) {
                val profile = RunProfile(preset, hint)
                assertEquals(profile, RunProfile.parse(profile.key))
            }
        }
    }

    @Test fun experimentalRecognisersStayOutOfLiveSettingsAndCannotFallBackToBaseline() {
        val root = File("absent-pack")
        assertEquals(setOf("balanced", "cpu", "recall", "fast"), RunProfile.livePresets)
        for (name in listOf("whisper", "turbo", "parakeet", "trelis")) {
            val run = RunProfile.parse(name)
            assertEquals(name, run.key)
            val engine = Models.speechFor(root, run)
            assertFalse(engine.available())
            if (name == "parakeet") assertTrue(engine is ParakeetSpeech)
            else {
                val config = (engine as WhisperSpeech).config()
                val prefix = mapOf("turbo" to "turbo-", "whisper" to "small-", "trelis" to "").getValue(name)
                assertTrue(config.modelConfig.whisper.encoder.endsWith("/$name/" + prefix + "encoder.int8.onnx"))
                assertEquals(name == "turbo", config.modelConfig.whisper.enableTokenTimestamps)
            }
        }
    }

    @Test fun beamComparisonChangesSearchOnly() {
        fun config(preset: String) =
            (Models.speechFor(File("."), RunProfile.parse(preset)) as SherpaSpeech).config()
        val control = config("recall")
        val trial = config("beam")
        assertEquals("greedy_search", control.decodingMethod)
        assertEquals("modified_beam_search", trial.decodingMethod)
        assertEquals(4, trial.maxActivePaths)
        assertEquals(control.modelConfig.transducer.encoder, trial.modelConfig.transducer.encoder)
        assertEquals(control.blankPenalty, trial.blankPenalty, 0f)
        assertEquals(1f, trial.blankPenalty, 0f)
        val sensitive = config("recall125")
        assertEquals(1.25f, sensitive.blankPenalty, 0f)
        assertEquals(control.decodingMethod, sensitive.decodingMethod)
        assertEquals(control.modelConfig.transducer.encoder, sensitive.modelConfig.transducer.encoder)
        assertEquals(0f, config("balanced").blankPenalty, 0f)
    }

    @Test fun onlyExplicitRecallRunsAndBeamTrialsApplyTheBlankPenalty() {
        for (key in listOf("cpu", "fast/en", "balanced", "unknown", "balanced/recall")) {
            assertEquals(0f, RunProfile.parse(key).blankPenalty, 0f)
        }
        val original = RunProfile.parse("recall/hi")
        assertEquals(1f, original.blankPenalty, 0f)
        val retry = original.copy(speakerCount = 4)
        assertEquals("recall/hi/speakers=4", retry.key)
        assertEquals(1f, RunProfile.parse(retry.key).blankPenalty, 0f)
        assertEquals("recall/hi", original.key)
    }

    @Test fun paddingCannotStartANewSegmentBeyondTheRecording() {
        assertTrue(canResetEndpoint(false, 300_000, 300_000))
        assertTrue(canResetEndpoint(true, 299_920, 300_000))
        assertFalse(canResetEndpoint(true, 300_000, 300_000))
        assertFalse(canResetEndpoint(true, 300_480, 300_000))
    }

    @Test fun unrecognisedLanguageLabelsNeverReachTheNativeModel() {
        assertEquals("auto", RunProfile.parse("cpu/Hinglish").hint.code)
        assertEquals("en", RunProfile.parse("fast/en").hint.code)
        assertEquals("hi", RunProfile.parse("balanced/hi").hint.code)
        assertEquals("balanced", RunProfile.parse("unknown").key)
    }

    @Test fun confirmedCountAppliesOnlyToTheChosenRetry() {
        for (preset in RunProfile.presets) {
            for (hint in SpeechHint.entries) {
                val original = RunProfile(preset, hint)
                for (count in 2..6) {
                    val retry = original.copy(speakerCount = count)
                    assertEquals("${original.key}/speakers=$count", retry.key)
                    assertEquals(retry, RunProfile.parse(retry.key))
                }
                assertNull(RunProfile.parse(original.key).speakerCount)
            }
        }
    }

    @Test fun malformedProfilesCannotForceASpeakerCount() {
        for (suffix in listOf("", "0", "-1", "1", "7", "03", "+3", "3/extra", "3/speakers=4")) {
            assertEquals("fast/en", RunProfile.parse("fast/en/speakers=$suffix").key)
        }
        assertNull(RunProfile.parse("broken/speakers=3").speakerCount)
        assertNull(RunProfile.parse("cpu/unknown/speakers=4").speakerCount)
        assertThrows(IllegalArgumentException::class.java) { RunProfile("cpu", SpeechHint.MIXED, 7) }
    }
}
