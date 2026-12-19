package dev.vision.meet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OutcomeSummaryTest {
    private val source = Turn(13, 200, 2200, "We agreed to start the pilot.", "A")
    private val decision = Fact(2, FactType.DECISION, "Start the pilot", listOf(13))
    private val task = Fact(7, FactType.ACTION, "Check inventory", listOf(13))
    private val detail = Detail(Meeting("d", "Test", 0), listOf(source), listOf(decision, task))

    @Test fun fallbackUsesOnlySupportedCurrentOutcomes() {
        assertEquals("Agreed — Start the pilot. Next steps — Check inventory.", detail.outcomeSummary())
        assertEquals("Next steps — Check the budget.", detail.copy(facts = listOf(
            decision.copy(review = true), task.copy(text = "Check the budget."))).outcomeSummary())
        assertNull(detail.copy(facts = emptyList()).outcomeSummary())
        assertNull(detail.copy(turns = emptyList()).outcomeSummary())
        assertNull(detail.copy(facts = listOf(task.copy(review = true))).outcomeSummary())
        assertNull(detail.copy(facts = listOf(task.copy(type = FactType.POINT), task)).outcomeSummary())
    }
}
