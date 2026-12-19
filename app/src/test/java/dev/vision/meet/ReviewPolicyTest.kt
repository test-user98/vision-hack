package dev.vision.meet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReviewPolicyTest {
    private val voice = Turn(1, 300, 700, "I'll send it on Friday", "A")
    private val task = Fact(13, FactType.ACTION, "Send it", listOf(1), "Speaker A", "Friday")

    @Test fun leavesSupportedAndOpenActionsAlone() {
        assertNull(ReviewPolicy.check(task, listOf(voice)))
        assertNull(ReviewPolicy.check(task.copy(owner = null), listOf(voice)))
    }

    @Test fun ambiguousNumberPromptsForQuantityInsteadOfInventingAnOwner() {
        val open = task.copy(text = "Post demo videos", owner = null, due = "6:30 PM", review = true)
        listOf("Post to demo videos", "पोस्ट टू डेमो वीडियोज").forEach {
            val line = voice.copy(text = it)
            assertEquals(ReviewPolicy.Check.QUANTITY, ReviewPolicy.check(open, listOf(line)))
            assertEquals(ReviewPolicy.Check.DETAIL, ReviewPolicy.check(open.copy(text = "Submit"), listOf(line)))
            assertEquals(ReviewPolicy.Check.OVERLAP, ReviewPolicy.check(open, listOf(line.copy(overlap = true))))
        }
        assertEquals(ReviewPolicy.Check.OWNER,
            ReviewPolicy.check(open, listOf(voice.copy(text = "Post two demo videos"))))
    }

    @Test fun highRiskSourcesComeBeforeOtherFields() {
        val mismatch = task.copy(owner = "Speaker B")
        assertEquals(ReviewPolicy.Check.OWNER, ReviewPolicy.check(mismatch, listOf(voice)))
        assertEquals(ReviewPolicy.Check.OVERLAP,
            ReviewPolicy.check(mismatch, listOf(voice.copy(overlap = true))))
        assertEquals(ReviewPolicy.Check.OWNER,
            ReviewPolicy.check(task.copy(review = true, owner = null), listOf(voice)))
    }

    @Test fun directsPeopleToTheUncertainDetailWithoutRevealingTextInLogs() {
        val flagged = task.copy(review = true)
        assertEquals(ReviewPolicy.Check.DETAIL, ReviewPolicy.check(flagged.copy(text = "Submit"), listOf(voice)))
        assertEquals("Is this the final due date?", ReviewPolicy.question(flagged, listOf(voice)))
        for ((type, reason) in listOf(FactType.ACTION to ReviewPolicy.Check.ACTION,
            FactType.DECISION to ReviewPolicy.Check.DECISION, FactType.POINT to ReviewPolicy.Check.SUMMARY)) {
            assertEquals(reason, ReviewPolicy.check(flagged.copy(type = type, due = null), listOf(voice)))
        }
    }

    @Test fun oneCorrectionCanChangeMultipleFieldsWithoutBecomingAConfirmation() {
        val flagged = task.copy(review = true)
        assertEquals(listOf("FACT_CONFIRMED"), ReviewPolicy.feedback(flagged, task))
        assertEquals(listOf("OWNER_CORRECTED", "DATE_CORRECTED", "TEXT_CORRECTED"),
            ReviewPolicy.feedback(flagged, task.copy(owner = null, due = "Tuesday", text = "Send slides")))
    }

    @Test fun promptPrioritisesAFlaggedClipThenLeavesAllRatedClipsAlone() {
        val short = voice.copy(id = 1, endMs = 1600)
        val uncertain = short.copy(id = 2, startMs = 2000, endMs = 4300, overlap = true)
        val other = short.copy(id = 3, startMs = 5000, endMs = 7000, speaker = null)
        val meeting = Meeting("demo", "Example", 100L, 8000, Stage.READY)
        val detail = Detail(meeting, listOf(other, short, uncertain),
            listOf(task.copy(review = true, evidence = listOf(1, 2))))
        assertEquals(uncertain, ReviewPolicy.suggest(detail)?.turn)
        val skipped = mapOf(2L to TranscriptFeedback(TranscriptVote.SKIP))
        assertEquals(short, ReviewPolicy.suggest(detail.copy(feedback = skipped))?.turn)
        val rated = skipped + (1L to TranscriptFeedback(TranscriptVote.UP))
        assertEquals(other, ReviewPolicy.suggest(detail.copy(feedback = rated))?.turn)
        assertNull(ReviewPolicy.suggest(detail.copy(feedback = rated + (3L to TranscriptFeedback(TranscriptVote.DOWN)))))
    }

    @Test fun noPromptsDuringCaptureOrForLongClipsAndClearSpeech() {
        val clear = voice.copy(endMs = 2400)
        val meeting = Meeting("demo", "Example", 100L, 8000, Stage.READY)
        val detail = Detail(meeting, listOf(clear), listOf(task))
        assertNull(ReviewPolicy.suggest(detail))
        for (stage in listOf(Stage.RECORDING, Stage.PROCESSING, Stage.INTERRUPTED)) {
            assertNull(ReviewPolicy.suggest(detail.copy(meeting = meeting.copy(stage = stage),
                turns = listOf(clear.copy(overlap = true)))))
        }
        assertNull(ReviewPolicy.suggest(detail.copy(turns = listOf(clear.copy(overlap = true, endMs = 16000)))))
    }

    @Test fun aNotePromptCarriesItsOwnIdentityAndRespectsConfirmedAndSkippedNotes() {
        val clip = voice.copy(endMs = 2400, overlap = true)
        val detail = Detail(Meeting("demo", "Example", 100L, 8000, Stage.READY),
            listOf(clip), listOf(task.copy(review = true)))
        assertEquals(task.id, ReviewPolicy.suggest(detail)?.factId)
        assertEquals(clip, ReviewPolicy.suggest(detail)?.turn)
        assertNull(ReviewPolicy.suggest(detail.copy(skippedFactIds = setOf(task.id))))
        assertNull(ReviewPolicy.suggest(detail.copy(confirmedFactIds = setOf(task.id))))
    }

    @Test fun shortInterruptedSpeechAndGapsCanBeReviewedOrDismissed() {
        val clip = voice.copy(speaker = null, overlap = true)
        val marker = Turn(8, 1100, 1500, "", overlap = true)
        val detail = Detail(Meeting("demo", "Example", 100L, 2000, Stage.READY),
            listOf(clip, marker), emptyList())
        val suggestion = ReviewPolicy.suggest(detail)!!
        assertEquals(marker, suggestion.turn)
        assertNull(suggestion.factId)
        val skip = TranscriptFeedback(TranscriptVote.SKIP)
        assertEquals(clip, ReviewPolicy.suggest(detail.copy(feedback = mapOf(marker.id to skip)))?.turn)
        assertNull(ReviewPolicy.suggest(detail.copy(feedback = mapOf(marker.id to skip, clip.id to skip))))
        assertNull(ReviewPolicy.suggest(detail.copy(turns = listOf(marker),
            facts = listOf(task.copy(id = -1, evidence = listOf(marker.id))), confirmedFactIds = setOf(-1))))
        assertNull(ReviewPolicy.suggest(detail.copy(turns = listOf(marker.copy(endMs = marker.startMs)))))
    }
}
