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
}
