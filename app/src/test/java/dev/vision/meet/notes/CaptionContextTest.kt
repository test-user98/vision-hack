package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionContextTest {
    private fun line(id: Long, text: String) = Turn(id, id * 1_000, id * 1_000 + 800, text, "B")
    private fun notes(vararg text: String) = CaptionContext.supplement(
        text.mapIndexed { i, s -> line(i + 1L, s) }, emptyList())

    @Test fun reassemblesSplitCueVerbAndObjectWithRealSourceIds() {
        val interview = Fact(1, FactType.ACTION, "Give interview", listOf(1, 2), "Speaker B", "today")
        assertEquals(interview, notes("I need to", "give interview today").single())
        assertEquals(interview, notes("I need", "to give interview today").single())
        assertEquals(interview, notes("I need to give", "interview today").single())
        val incomplete = notes("I need to sub", "mit by 6 PM").single()
        assertEquals(Fact(1, FactType.ACTION, "Submit", listOf(1, 2), "Speaker B", "6 PM", review = true), incomplete)
        val first = line(1, "I need to sub-").copy(id = 42, wordTimesMs = listOf(1000, 1100, 1200, 1400))
        val second = line(2, "mit the report by 6").copy(id = 7)
        val third = line(3, "PM.").copy(id = 14)
        val result = CaptionContext.supplement(listOf(third, first, second), emptyList())
        assertEquals(Fact(1, FactType.ACTION, "Submit the report", listOf(42, 7, 14), "Speaker B", "6 PM"), result.single())
        assertEquals("I need to sub-", first.text)
        assertEquals(4, first.wordTimesMs.size)
    }

    @Test fun aSplitTitleDateAndClockHaveOnlyOneTask() {
        for (input in listOf(
            arrayOf("I need to submit the", "project today by", "six pm"),
            arrayOf("I need to submit the project today", "by 6 PM"),
            arrayOf("today", "I need to submit the project", "by 6 PM"),
        )) {
            val result = notes(*input)
            assertEquals(input.joinToString(), "Submit the project", result.single().text)
            assertEquals("today by 6 PM", result.single().due)
            assertEquals(input.indices.map { it + 1L }, result.single().evidence)
        }
        val corrected = notes("I need to submit the report by 6 PM", "Actually make it", "seven PM").single()
        assertEquals("7 PM", corrected.due)
        assertEquals(listOf(1L, 2L, 3L), corrected.evidence)
    }

    @Test fun separateNeedsDoNotTradeDatesOrCitations() {
        val result = notes("I need to", "give interview today and we need to", "submit the project by 6 PM")
        assertEquals(listOf("Give interview", "Submit the project"), result.map(Fact::text))
        assertEquals(listOf("today", "6 PM"), result.map(Fact::due))
        assertEquals(listOf("Speaker B", null), result.map(Fact::owner))
        assertEquals(listOf(listOf(1L, 2L), listOf(2L, 3L)), result.map(Fact::evidence))
    }

    @Test fun independentModelNotesKeepOrderAndSplitTasksAreNotDuplicated() {
        val point = Fact(9, FactType.POINT, "Interview timeline", listOf(2))
        val task = Fact(11, FactType.ACTION, "Give interview", listOf(2))
        val rows = listOf(line(1, "I need to"), line(2, "give interview today"))
        val actual = CaptionContext.supplement(rows, listOf(point, task))
        assertEquals(listOf(point, task.copy(evidence = listOf(1, 2), owner = "Speaker B", due = "today")), actual)
        val bare = listOf(line(1, "I need to submit"), line(2, "by six pm"))
        for (text in listOf("Submit", "Submit report")) {
            val draft = Fact(8, FactType.ACTION, text, listOf(1, 2))
            assertEquals(Fact(8, FactType.ACTION, "Submit", listOf(1, 2), "Speaker B", "6 PM", review = true),
                CaptionContext.supplement(bare, listOf(draft)).single())
        }
        val both = notes("Tomorrow I need to prepare for an interview",
            "with Acme and this project we need to submit by six PM.")
        assertEquals(listOf("Prepare for an interview with Acme", "Submit the project"), both.map(Fact::text))
    }

    @Test fun neverBorrowAnObjectAcrossAVoiceBoundaryPauseOrInterruption() {
        val a = line(1, "I need to")
        val b = line(2, "submit the report by 6 PM")
        val gap = Turn(9, 1800, 2000, "", overlap = true)
        for (rows in listOf(
            listOf(a, b.copy(speaker = "A")), listOf(a.copy(speaker = null), b.copy(speaker = null)),
            listOf(a.copy(speaker = "?"), b.copy(speaker = "?")), listOf(a, gap, b),
            listOf(a.copy(overlap = true), b), listOf(a, b.copy(overlap = true)),
            listOf(a, b.copy(startMs = 1799)), listOf(a, b.copy(startMs = 3001, endMs = 3800)),
            listOf(a.copy(text = "I need to?"), b),
        )) assertTrue(rows.toString(), CaptionContext.supplement(rows, emptyList()).isEmpty())
    }

    @Test fun unresolvedNegationsAndUnrelatedSentencesNeverBecomeTasks() {
        assertTrue(notes("I need to", "not submit the project by 6 PM").isEmpty())
        assertTrue(notes("If approved", "I need to submit the project by 6 PM").isEmpty())
        assertTrue(notes("I need to submit the report", "if approved").isEmpty())
        assertTrue(notes("I need to", "submit the report by 6 PM", "Cancel that.").isEmpty())
        assertTrue(notes("I need to", "how was your weekend").isEmpty())
        assertEquals("Send slides", notes("I need to send slides", "the weather is pleasant").single().text)
    }
}
