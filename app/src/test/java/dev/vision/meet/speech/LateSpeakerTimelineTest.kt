package dev.vision.meet.speech

import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LateSpeakerTimelineTest {
    // One earlier speaker, then two at the end, with a short final reply.
    private val opening = Turn(1, 0, 750, "Ready?")
    private val spans = listOf(
        SpeakerSpan(0, 750, 8), SpeakerSpan(298_000, 299_600, 3),
        SpeakerSpan(299_600, 299_850, 14),
    )
    private fun finalTurn(text: String, vararg pieces: String) =
        checkNotNull(timedTurn(2, 298_000, 300_000, text, arrayOf(*pieces),
            floatArrayOf(0.18f, 0.5f, 1.6f)))

    @Test fun formattingOnlySpacesDoNotSwallowTheLastSpeaker() {
        for (last in listOf(
            finalTurn("Send it yes", "▁Send", "▁it", "▁▁yes"),
            finalTurn("Send it   yes", "▁Send", "▁it", "▁yes"),
            finalTurn("Send it\tyes", "▁Send", "▁it", "▁yes"),
        )) {
            val actual = alignSpeakers(listOf(opening, last), spans, 300_000)
            assertEquals(listOf("A", "B", "C"), actual.map { it.speaker })
            assertEquals(listOf("Ready?", "Send it", "yes"), actual.map { it.text })
            assertEquals(listOf(1L, 2L, 3L), actual.map { it.id })
            assertEquals(listOf(298_180L, 298_500L), actual[1].wordTimesMs)
            assertEquals(listOf(299_600L), actual[2].wordTimesMs)
            assertEquals(299_600L, actual[1].endMs)
            assertEquals(299_600L, actual[2].startMs)
            assertEquals(299_920L, actual[2].endMs)
        }
    }

    @Test fun canonicallyEquivalentHindiWordsKeepTheOriginalGlyphsAndTimes() {
        val original = "\u095eाइल भेजो हाँ"
        val last = finalTurn(original, "▁\u092b\u093cाइल", "▁भेजो", "▁हाँ")
        assertEquals(original, last.text)
        assertEquals(listOf(298_180L, 298_500L, 299_600L), last.wordTimesMs)
        val actual = alignSpeakers(listOf(opening, last), spans, 300_000)
        assertEquals(listOf("A", "B", "C"), actual.map { it.speaker })
        assertEquals(listOf("Ready?", "\u095eाइल भेजो", "हाँ"), actual.map { it.text })
    }

    @Test fun lexicalMismatchDoesNotCreateWordTimingsOrResolveMixedSpeech() {
        for (last in listOf(
            finalTurn("Send 10 units", "▁Send", "▁1", "▁units"),
            finalTurn("Send it yes", "▁Send", "▁it", "▁no"),
            finalTurn("Send it yes!", "▁Send", "▁it", "▁yes"),
            finalTurn("Send it yes", "▁Send", "it", "▁yes"),
            finalTurn("Send it yes", "▁Send", "▁it", "▁Yes"),
        )) {
            assertTrue(last.wordTimesMs.isEmpty())
            val actual = alignSpeakers(listOf(opening, last), spans, 300_000)
            assertEquals(2, actual.size)
            assertNull(actual.last().speaker)
        }
    }

    @Test fun overlapAndMissingAudioEvidenceCannotManufactureSpeakerC() {
        val last = finalTurn("Send it yes", "▁Send", "▁it", "▁▁yes")
        val absent = alignSpeakers(listOf(opening, last), spans.take(2), 300_000)
        assertTrue(absent.none { it.speaker == "C" })
        val shared = alignSpeakers(listOf(opening, last), spans + SpeakerSpan(299_600, 299_900, 3), 300_000)
        assertEquals("B,C", shared.last().overlapVoices)
        assertTrue(shared.last().overlap)
        assertNull(shared.last().speaker)
        val unknown = alignSpeakers(listOf(opening, last), spans.take(1), 300_000)
        assertNull(unknown.last().speaker)
    }
}
