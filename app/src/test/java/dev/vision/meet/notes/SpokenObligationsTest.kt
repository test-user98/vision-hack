package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenObligationsTest {
    private fun row(id: Long, text: String, speaker: String? = "B") =
        Turn(id, id * 1000, id * 1000 + 800, text, speaker)

    private val first = "tomorrow I need to prepare for a certain interview with Acme"
    private val second = "this project we need to submit by 6 PM"
    private val one = Fact(1, FactType.ACTION, "Prepare for a certain interview with Acme", listOf(3), "Speaker B", "tomorrow")
    private val two = Fact(2, FactType.ACTION, "Submit the project", listOf(4), due = "6 PM")
    private fun notes(rows: List<Turn>, draft: String = "[]"): List<Fact> {
        val facts = try {
            NotesPipeline().extract(rows, 0, summary = { "[]" }) { draft }
        } catch (_: InvalidNotes) { emptyList() }
        return ExplicitCommitments.supplement(rows, facts)
    }

    @Test fun independentNeedsKeepTheirOwnDatesOnMergedAndSeparateCaptions() {
        assertEquals(listOf(one, two), notes(listOf(row(3, first), row(4, second, "A"))))
        for (link in listOf(" ", ". ", " and ", " and also ", " right and then ")) {
            val joined = listOf(row(3, "so you know " + first + link + second + " right"))
            assertEquals(link, listOf(one, two.copy(evidence = listOf(3))), notes(joined))
        }
        val sameVerb = notes(listOf(row(3, "I need to send slides by Friday and I need to send invoices by Monday")))
        assertEquals(listOf("Send slides", "Send invoices"), sameVerb.map { it.text })
        assertEquals(listOf("Friday", "Monday"), sameVerb.map { it.due })
    }

    @Test fun clockRequiresExplicitMeridiemAndAnActualTask() {
        for (line in listOf("We need to submit the project by six pm.", "We'll submit the project by 6pm.",
            "This project, we have to submit by 6 p.m.", "We will submit the project by 6 PM")) {
            assertEquals(line, listOf(two.copy(id = 1)), notes(listOf(row(4, line))))
        }
        for (bad in listOf("We need to submit the project by 6", "We need to submit the project by 14 PM",
            "Do we need to submit the project by 6 pm", "Maybe $second", "If approved, $second",
            "I need to ask when I need to submit the project by six PM", "I do not need to submit the project",
            "We need to confirm he said I need to submit the project by six PM.",
            "$second?", "$second or 7 PM")) assertTrue(bad, notes(listOf(row(1, bad))).isEmpty())
        assertTrue(notes(listOf(row(3, first, null))).isEmpty())
        val proposed = """[{"type":"action","text":"Prepare for interview","evidence":[1]}]"""
        assertTrue(notes(listOf(row(3, first, null)), proposed).single().review)
        assertTrue(notes(listOf(row(3, first).copy(overlap = true))).isEmpty())
    }

    @Test fun aFluentDraftCannotJoinTheObjectOfOneTaskToAnother() {
        val source = listOf(row(3, first), row(4, second, "A"))
        val proposed = """[{"type":"action","text":"Prepare for interview","owner":"B","due":"tomorrow","evidence":[1]},
            {"type":"action","text":"Submit project","due":"6 pm","evidence":[2]}]"""
        assertEquals(listOf(one, two), notes(source, proposed))
        val broad = """[{"type":"action","text":"Submit project","evidence":[1,2]}]"""
        assertEquals(listOf(one, two), notes(source, broad))
        for (bad in listOf("Submit interview", "Prepare project")) {
            val draft = """[{"type":"action","text":"$bad","due":"tomorrow","evidence":[1]}]"""
            assertEquals(listOf(one, two.copy(evidence = listOf(3))), notes(listOf(row(3, "$first and $second")), draft))
        }
    }

    @Test fun clockCorrectionCitesBothRowsAndCannotSkipAnObjection() {
        val start = row(4, second)
        for (reply in listOf("Actually, make it 7 PM.", "No, 7 PM instead.", "Make that seven pm.")) {
            val rows = listOf(start, row(5, "").copy(overlap = true), row(6, reply))
            assertEquals(listOf(two.copy(id = 1, due = "7 PM", evidence = listOf(4, 6))), notes(rows))
        }
        for (reply in listOf("Let's not submit it.", "Actually don't do that.", "Cancel that.", "No.", "No, postpone it.")) {
            assertTrue(reply, notes(listOf(start, row(5, reply))).isEmpty())
        }
        val skipped = listOf(start, row(5, "No."), row(6, "Actually 7 PM."))
        val draft = """[{"type":"action","text":"Submit project","due":"7 PM","evidence":[1,3]}]"""
        assertTrue(notes(skipped, draft).none { !it.review })
        val restated = notes(listOf(start, row(5, "We need to submit the project by 7 PM.")))
        assertEquals(listOf(two.copy(id = 1, due = "7 PM", evidence = listOf(5))), restated)
    }
}
