package dev.vision.meet

import org.junit.Assert.assertEquals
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
        for (preset in listOf("cpu", "fast", "balanced")) {
            for (hint in SpeechHint.entries) {
                val profile = RunProfile(preset, hint)
                assertEquals(profile, RunProfile.parse(profile.key))
            }
        }
    }

    @Test fun unrecognisedLanguageLabelsNeverReachTheNativeModel() {
        assertEquals("auto", RunProfile.parse("cpu/Hinglish").hint.code)
        assertEquals("en", RunProfile.parse("fast/en").hint.code)
        assertEquals("hi", RunProfile.parse("balanced/hi").hint.code)
        assertEquals("balanced", RunProfile.parse("unknown").key)
    }
}
