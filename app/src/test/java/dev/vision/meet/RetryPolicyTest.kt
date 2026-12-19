package dev.vision.meet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryPolicyTest {
    private val old = Detail(
        Meeting("id", "Weekly", 0L),
        listOf(Turn(1, 100, 800, "Proposal", "A"), Turn(2, 950, 1800, "I will", "B")),
        listOf(Fact(1, FactType.ACTION, "Send proposal", listOf(1, 2), "Speaker B"))
    )

    @Test fun retriesBudgetForTheWholeAudioAndKeepLiveLimits() {
        assertEquals(58_000L, processingBudgetMs(true, 300_000))
        assertEquals(58_000L, processingBudgetMs(true, 360_000))
        assertEquals(300_000L, processingBudgetMs(true, 30 * 60_000))
        assertEquals(300_000L, processingBudgetMs(false, 60_000))
        assertEquals(480_000L, processingBudgetMs(false, 300_000))
        assertEquals(1_980_000L, processingBudgetMs(false, 30 * 60_000))
        assertEquals(2_040_000L, processingBudgetMs(false, Long.MAX_VALUE))
    }

    @Test fun previousTranscriptSurvivesDecoderExceptionBeforeLabels() {
        assertTrue(keepExistingResult(old.copy(facts = emptyList()), true, emptyList(), emptyList(), true))
    }

    @Test fun crashedWorkerDoesNotReplaceEvidenceWithAPartialBatch() {
        assertTrue(keepExistingResult(old, false, old.turns.take(1), emptyList(), false))
    }

    @Test fun noSilentDowngradeOfOwnersOrRevisedNotes() {
        assertTrue(keepExistingResult(old, true, old.turns.map { it.copy(speaker = null) }, old.facts, false))
        assertTrue(keepExistingResult(old, true, old.turns, emptyList(), false))
        assertTrue(keepExistingResult(old, true, old.turns, old.facts, true))
    }

    @Test fun flaggedReplacementCannotOverrideVerifiedNotesEvenWithoutAnAdapterWarning() {
        val uncertain = old.facts.map { it.copy(review = true) }
        assertTrue(keepExistingResult(old, true, old.turns, uncertain, false))
        assertFalse(keepExistingResult(old.copy(facts = uncertain), true, old.turns, old.facts, false))
    }

    @Test fun newRecordingCanSavePartialResultsAndSuccessfulReplaysCanReplaceOldOnes() {
        assertFalse(keepExistingResult(null, false, emptyList(), emptyList(), true))
        assertFalse(keepExistingResult(old, true, old.turns, old.facts, false))
    }
}
