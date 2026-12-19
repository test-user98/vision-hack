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

    @Test fun evidenceReviewDoesNotLeaveMeetingsStuckInRetry() {
        val warning = "Some claims could not be verified. Kept the previous transcript and notes."
        val partial = old.meeting.copy(stage = Stage.PARTIAL, message = warning)
        val ready = partial.copy(stage = Stage.READY, message = null)
        assertEquals(ready, partial.reviewState())
        assertEquals(ready, partial.copy(message = "No supported notes found. Review the transcript.").reviewState())
        val retry = partial.copy(profile = "recall", stage = Stage.PROCESSING)
        assertEquals(ready, finishState(retry, old.copy(meeting = partial), true, true, emptyList()))
        assertEquals(ready.copy(profile = "recall"), finishState(retry, null, false, true, emptyList()))
    }

    @Test fun keepsOperationalWarningsAndInterruptionsVisible() {
        val warning = "Some claims could not be verified."
        val failed = old.meeting.copy(stage = Stage.PARTIAL, message = "Audio interrupted.")
        val interrupted = failed.copy(stage = Stage.INTERRUPTED, message = warning)
        assertEquals(failed, failed.copy(message = "$warning Audio interrupted.").reviewState())
        assertEquals(interrupted, interrupted.reviewState())
        assertEquals(failed, finishState(old.meeting, null, false, true, listOf("Audio interrupted.")))
        assertEquals(Stage.PARTIAL, finishState(old.meeting, null, false, false, emptyList()).stage)
    }

    @Test fun aManualTaskIsNotAnObligationForTheGenerator() {
        val manual = old.copy(facts = listOf(old.facts.single().copy(id = -1L)))
        assertFalse(keepExistingResult(manual, true, old.turns, emptyList(), false))
        assertFalse(keepExistingResult(manual, true, old.turns, listOf(old.facts.single().copy(review = true)), false))
    }

    @Test fun successfulSummaryOnlyRetryCannotEraseAllTasksOrViceVersa() {
        val topic = listOf(Fact(12, FactType.POINT, "The proposal is ready", listOf(1)))
        assertTrue(keepExistingResult(old, true, old.turns, topic, false))
        assertTrue(keepExistingResult(old.copy(facts = topic), true, old.turns, old.facts, false))
        assertFalse(keepExistingResult(old, true, old.turns, old.facts + topic, false))
    }

    @Test fun sealedLabelsSurviveTimeoutButDraftFactsRequireDone() {
        val marker = Turn(89, 805, 930, "", overlap = true)
        val all = listOf(old.turns.first(), marker, old.turns.last())
        val delivery = DeliveredNotes()
        all.forEach(delivery::label)
        delivery.seal(all.size.toLong())
        delivery.draft(old.facts.single())
        assertEquals(all to emptyList<Fact>(), delivery.finish(false))
        assertEquals(all to old.facts, delivery.finish(true))
        delivery.draft(old.facts.single().copy(id = 99, evidence = listOf(marker.id)))
        assertEquals(all to emptyList<Fact>(), delivery.finish(true))
    }

    @Test fun incompleteOrDuplicateBatchesCannotSupplyEvidenceEvenWithDone() {
        val invalid = listOf(
            DeliveredNotes().apply { label(old.turns.first()) },
            DeliveredNotes().apply { label(old.turns.first()); seal(2) },
            DeliveredNotes().apply { repeat(2) { label(old.turns.first()) }; seal(2) },
            DeliveredNotes().apply { label(old.turns.first()); seal(1); label(old.turns.last()) },
            DeliveredNotes().apply { label(old.turns.first()); seal(1); seal(1) }
        )
        for (delivery in invalid) {
            delivery.draft(old.facts.single())
            for (done in listOf(false, true))
                assertEquals(emptyList<Turn>() to emptyList<Fact>(), delivery.finish(done))
        }
    }

    @Test fun additionalTaskCanNeedReviewWithoutDowngradingAnyVerifiedCategory() {
        val point = Fact(7, FactType.POINT, "Proposal ready", listOf(1))
        val first = old.copy(facts = listOf(point))
        val task = old.facts.single()
        val extra = task.copy(id = 3, review = true)
        assertFalse(keepExistingResult(first, true, old.turns, listOf(point, task, extra), false))
        assertTrue(keepExistingResult(first, true, old.turns, listOf(task, extra), false))
        assertTrue(keepExistingResult(first, true, old.turns, listOf(point.copy(review = true), task), false))
        assertTrue(keepExistingResult(first, false, old.turns, listOf(point, task), false))
        assertTrue(keepExistingResult(old, true, old.turns, listOf(task, extra), false))
        assertTrue(losesVerifiedCoverage(listOf(task, task.copy(id = 5)), listOf(task)))
    }
    @Test fun failedRetryCannotTurnAnInterruptedCheckpointIntoCompletedSpeech() {
        val interrupted = old.copy(meeting = old.meeting.copy(stage = Stage.INTERRUPTED))
        val failed = finishState(old.meeting, interrupted, true, false, listOf("Timed out."))
        assertEquals(Stage.INTERRUPTED, failed.stage)
    }
}
