package dev.vision.meet.speech

import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TimelineTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun codeSwitchKeepsOriginalTextAndAbsoluteWordOffsets() {
        val text = "मैं proposal Tuesday को भेजूँगा।"
        val turn = checkNotNull(timedTurn(
            2, 5_000, 8_000, " $text ",
            arrayOf(" मैं", " pro", "posal", "▁Tuesday", " ", "को", " भेजूँगा", "।"),
            floatArrayOf(0.2f, 0.4f, 0.5f, 1.0f, 1.2f, 1.25f, 1.6f, 1.7f),
        ))
        assertEquals(text, turn.text)
        assertEquals(listOf(5200L, 5400L, 6000L, 6250L, 6600L), turn.wordTimesMs)
        assertEquals(5020L, turn.startMs)
        assertEquals(7020L, turn.endMs)
    }

    @Test fun paddingIsNeverPresentedAsEvidence() {
        val short = checkNotNull(timedTurn(
            1, -240, 280, "हाँ जी", arrayOf(" हाँ", " जी"), floatArrayOf(0.1f, 0.6f),
        ))
        assertEquals(0L, short.startMs)
        assertEquals(280L, short.endMs)
        assertEquals(listOf(0L, 279L), short.wordTimesMs)
        assertNull(timedTurn(2, 340, 280, "tail", emptyArray(), floatArrayOf()))
        assertNull(timedTurn(2, 0, 280, " ", emptyArray(), floatArrayOf()))
    }

    @Test fun mismatchedTokensPreserveOnlyTheUtteranceRange() {
        val expected = Turn(1, 10, 800, "15")
        assertEquals(expected, timedTurn(1, 10, 800, "15", arrayOf("fifteen"), floatArrayOf(0f)))
        assertEquals(expected, timedTurn(1, 10, 800, "15", arrayOf("15"), floatArrayOf(Float.NaN)))
    }

    @Test fun sequentialSpeakersSplitAtRecognisedWordsAndKeepRecurringIdentity() {
        val turns = listOf(
            Turn(1, 0, 2000, "Good morning हाँ बोलो", wordTimesMs = listOf(0, 400, 1000, 1400)),
            Turn(2, 2100, 2700, "Thanks"),
        )
        val result = alignSpeakers(turns, listOf(
            SpeakerSpan(1000, 2000, 0), SpeakerSpan(0, 1000, 7), SpeakerSpan(2100, 2700, 7),
        ))
        assertEquals(listOf("A", "B", "A"), result.map { it.speaker })
        assertEquals(listOf("Good morning", "हाँ बोलो", "Thanks"), result.map { it.text })
        assertEquals(listOf(1L, 2L, 3L), result.map { it.id })
        assertEquals(1000L, result[0].endMs)
        assertEquals(1000L, result[1].startMs)
        assertTrue(result.none { it.overlap })
    }

    @Test fun overlappingCommitmentHasNoGuessedOwner() {
        val result = alignSpeakers(
            listOf(Turn(1, 0, 1500, "I will do this", wordTimesMs = listOf(0, 500, 500, 1000))),
            listOf(SpeakerSpan(0, 1000, 2), SpeakerSpan(500, 1500, 1)),
        )
        assertEquals(listOf("I", "will do", "this"), result.map { it.text })
        assertEquals(listOf("A", null, "B"), result.map { it.speaker })
        assertEquals(listOf(false, true, false), result.map { it.overlap })
        assertTrue(result.all { it.endMs > it.startMs })
    }

    @Test fun uncertainSequentialVoicesDoNotImplyOverlap() {
        val turn = Turn(1, 0, 1000, "Monday No")
        assertEquals(listOf(turn), alignSpeakers(listOf(turn), listOf(
            SpeakerSpan(0, 500, 1), SpeakerSpan(500, 1000, 2),
        )))
        assertEquals(listOf(turn), alignSpeakers(listOf(turn), emptyList()))
    }

    @Test fun longInvitationCannotAbsorbShortPromiseWithoutTimingEvidence() {
        val turn = Turn(1, 0, 10_000, "Can you share it by Friday? I will.")
        val tagged = alignSpeakers(listOf(turn), listOf(
            SpeakerSpan(0, 9000, 0), SpeakerSpan(9000, 10_000, 1),
        )).single()
        assertNull(tagged.speaker)
        assertTrue(!tagged.overlap)
    }

    @Test fun incidentalCoverageCannotAssignAnEntireTurn() {
        val turn = Turn(1, 0, 10_000, "I will.")
        val output = alignSpeakers(listOf(turn), listOf(SpeakerSpan(9990, 11_000, 3)))
        assertNull(output.single().speaker)
    }

    @Test fun pcmUsesLittleEndianAcrossBlockBoundariesAndDropsOnlyAnIncompleteSample() {
        val file = temporary.newFile()
        val data = ByteBuffer.allocate(32773).order(ByteOrder.LITTLE_ENDIAN)
        data.putShort(0, Short.MIN_VALUE)
        data.putShort(32766, Short.MAX_VALUE)
        data.putShort(32768, 16384)
        data.putShort(32770, -16384)
        file.writeBytes(data.array())
        val audio = readPcm(file)
        assertEquals(16386, audio.size)
        assertEquals(-1f, audio[0], 0f)
        assertEquals(32767f / 32768, audio[16383], 0f)
        assertEquals(0.5f, audio[16384], 0f)
        assertEquals(-0.5f, audio[16385], 0f)
    }
}
