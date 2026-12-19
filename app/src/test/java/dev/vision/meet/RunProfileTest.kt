package dev.vision.meet

import dev.vision.meet.speech.canResetEndpoint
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

    @Test fun onlyExplicitRecallRunsAndRetriesApplyTheBlankPenalty() {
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
