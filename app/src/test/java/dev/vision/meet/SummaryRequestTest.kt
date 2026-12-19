package dev.vision.meet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SummaryRequestTest {
    private val meeting = Meeting("saved", "Fictional review", 1, stage = Stage.READY)
    private val raw = Turn(8, 0, 900, "Freight costs rose.", "A", wordTimesMs = listOf(0, 280, 550))
    private val point = Fact(1, FactType.POINT, raw.text, listOf(raw.id))
    private val correction = TranscriptFeedback(TranscriptVote.CORRECTED, "Freight costs fell.")

    @Test fun selectsEffectiveSpeechOnlyWithOriginalTimingAndIds() {
        val clean = Turn(2, 5_000, 6_000, "Customs checks increased.", "B")
        val discarded = listOf(
            Turn(91, 1_000, 1_400, "", overlap = true),
            Turn(92, 1_500, 1_900, " "),
            Turn(93, 2_000, 2_200, "Overlapping words", overlap = true),
            Turn(94, 2_300, 2_500, "Disputed words"),
            Turn(95, 2_600, 2_800, "Malformed edit"),
            Turn(96, 3_000, 3_200, "Oversize edit")
        )
        val detail = Detail(meeting, listOf(clean, raw) + discarded, listOf(point),
            feedback = mapOf(
                8L to correction, 2L to TranscriptFeedback(TranscriptVote.SKIP),
                91L to correction, 94L to TranscriptFeedback(TranscriptVote.DOWN),
                95L to correction.copy(correction = " "), 96L to correction.copy(correction = "x".repeat(2_001))
            ))
        assertEquals(listOf(raw.copy(text = "Freight costs fell.", wordTimesMs = emptyList()), clean),
            detail.summaryTurns())
        assertEquals(raw, detail.turns[1])
        assertTrue(detail.copy(turns = listOf(raw, raw)).summaryTurns().isEmpty())
    }

    @Test fun requiresCitationsToSupportOnlyTheCorrectedClaim() {
        val evidence = SummaryEvidence(listOf(raw), mapOf(raw.id to correction))
        val revised = point.copy(text = "Freight costs fell.")
        assertTrue(evidence.supports(revised))
        for (invalid in listOf(
            point, revised.copy(type = FactType.ACTION), revised.copy(type = FactType.DECISION),
            revised.copy(evidence = emptyList()), revised.copy(evidence = listOf(raw.id, raw.id)),
            revised.copy(evidence = listOf(300)), revised.copy(review = true),
            revised.copy(owner = "A"), revised.copy(due = "Friday"), revised.copy(text = "Freight costs fell 50%.")
        )) assertFalse(evidence.supports(invalid))
    }

    @Test fun cannotJoinSeparateRemarksAcrossAnOmittedTurn() {
        val start = raw.copy(text = "Freight costs")
        val end = Turn(2, 1_500, 1_900, "rose.", "A")
        val joined = point.copy(evidence = listOf(start.id, end.id))
        assertTrue(SummaryEvidence(listOf(start, end), emptyMap()).supports(joined))
        val gap = Turn(97, 1_000, 1_300, "", overlap = true)
        assertFalse(SummaryEvidence(listOf(start, gap, end), emptyMap()).supports(joined))
        val disputed = gap.copy(text = "Did not", overlap = false)
        val down = mapOf(gap.id to TranscriptFeedback(TranscriptVote.DOWN))
        assertFalse(SummaryEvidence(listOf(start, disputed, end), down).supports(joined))
    }

    @Test fun withdrawalsInOverlapAndCorrectedRepliesStillInvalidatePoints() {
        val reply = Turn(19, 1_000, 1_500, "Drop that.", "B", overlap = true)
        assertFalse(SummaryEvidence(listOf(raw, reply), emptyMap()).supports(point))
        val edited = mapOf(reply.id to correction.copy(correction = reply.text))
        assertFalse(SummaryEvidence(listOf(raw, reply.copy(text = "Okay", overlap = false)), edited).supports(point))
    }
}
