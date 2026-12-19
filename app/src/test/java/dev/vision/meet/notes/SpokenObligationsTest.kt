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
        val uncertain = one.copy(owner = null, review = true)
        assertEquals(listOf(uncertain), notes(listOf(row(3, first, null))))
        val proposed = """[{"type":"action","text":"Prepare for interview","evidence":[1]}]"""
        assertTrue(notes(listOf(row(3, first, null)), proposed).single().review)
        assertEquals(listOf(uncertain), notes(listOf(row(3, first).copy(overlap = true))))
    }

    private val interview = "I need to give interview today"
    private val submission = "I need to submit by 6 PM"
    private val today = Fact(1, FactType.ACTION, "Give interview", listOf(3), "Speaker B", "today")
    private val timed = Fact(2, FactType.ACTION, "Submit", listOf(3), "Speaker B", "6 PM", review = true)

    @Test fun bareTimedVerbNeedsAnObjectEvenIfADraftTriesToSupplyOne() {
        val caption = row(3, "$interview and $submission.")
        for (draft in listOf("[]", " [ ] ", "not-json",
            """[{"type":"action","text":"Submit the interview","evidence":[1]}]""",
            """[{"type":"action","text":"Give an interview","evidence":[1]},
                {"type":"action","text":"Submit","evidence":[1]}]""")) {
            assertEquals(draft, listOf(today, timed), notes(listOf(caption), draft))
        }
        assertEquals(listOf(today, timed.copy(owner = "Speaker A", evidence = listOf(4))),
            notes(listOf(row(3, interview), row(4, submission, "A"))))
        assertEquals(listOf(today, timed), notes(listOf(row(3, "$interview I need to submit it by six p.m."))))
        for (article in listOf("an ", "the ", "")) {
            val text = "like I need to give " + article + "interview today, right, and like I need to submit by like six pm right"
            assertEquals(listOf(today.copy(text = "Give " + article + "interview"), timed), notes(listOf(row(3, text))))
        }
        assertEquals(listOf(today, timed.copy(evidence = listOf(3, 4), due = "7 PM")),
            notes(listOf(caption, row(4, "Actually make it seven P M."))))
        assertTrue(notes(listOf(row(3, "I need to submit"))).isEmpty())
        assertTrue(notes(listOf(row(3, "I need to submit by 6 PM?"))).isEmpty())
        assertTrue(notes(listOf(row(3, "I do not need to submit by 6 PM."))).isEmpty())
        assertTrue(notes(listOf(row(3, submission), row(4, "Drop that."))).isEmpty())
    }

    @Test fun aSubmissionReplyOnlyChangesTheMatchingUnderspecifiedTask() {
        val caption = row(3, "$interview and $submission.")
        for (reply in listOf("Drop the submission.", "No, cancel the submission.", "I won't submit.",
            "I don't need to submit.", "Don't submit it.", "Do not submit.")) {
            assertEquals(reply, listOf(today), notes(listOf(caption, row(4, reply))))
        }
        for (reply in listOf("Actually, submit by 7 PM.", "Move the submission to seven PM.")) {
            val rows = listOf(caption, row(4, reply))
            assertEquals(reply, listOf(today, timed.copy(evidence = listOf(3, 4), due = "7 PM")), notes(rows))
            assertEquals(listOf(today), notes(listOf(caption, row(4, reply, "A"))))
        }
        val onlyInterview = row(3, "I need to give an interview by 6 PM")
        assertEquals("6 PM", notes(listOf(onlyInterview, row(4, "Actually submit by 7 PM."))).single().due)
    }

    @Test fun uniqueProjectSubmissionCanBeWithdrawnByItsSpeaker() {
        val project = row(3, "I need to submit the project by six PM.")
        val draft = """[{"type":"action","text":"Submit the project","evidence":[1]}]"""
        for (reply in listOf("I won't submit it.", "Drop the submission.")) {
            val rows = listOf(project, row(4, reply))
            assertTrue(reply, notes(rows).isEmpty())
            assertTrue(reply, notes(rows, draft).isEmpty())
            assertEquals(listOf(today), notes(listOf(project.copy(text = "$interview and " + project.text), row(4, reply))))
        }
    }

    @Test fun explicitTimeChangeRequiresOneIdentifiableSubmission() {
        val project = "I need to submit the project by six PM."
        val corrected = Fact(1, FactType.ACTION, "Submit the project", listOf(3, 4), "Speaker B", "7 PM")
        for (reply in listOf("Actually, submit by 7 PM.", "Move the submission to seven PM.")) {
            val response = row(4, reply)
            val rows = listOf(row(3, project), response)
            assertEquals(listOf(corrected), notes(rows))
            assertEquals(listOf(corrected), notes(rows,
                """[{"type":"action","text":"Submit the project","due":"6 PM","evidence":[1]}]"""))
            assertEquals(listOf(today, corrected.copy(id = 2)), notes(listOf(row(3, "$interview and $project"), response)))
            val ambiguous = row(3, "I need to submit the report by five PM and $project")
            assertTrue(notes(listOf(ambiguous, response)).none { !it.review })
        }
    }

    @Test fun noReliableVoiceNeverProducesAPersonalAssignment() {
        val caption = row(3, "$interview and $submission")
        val expected = listOf(today.copy(owner = null, review = true), timed.copy(owner = null))
        for (source in listOf(caption.copy(overlap = true), caption.copy(speaker = null))) {
            assertEquals(expected, notes(listOf(source)))
            assertEquals(expected, notes(listOf(source),
                """[{"type":"action","text":"Give interview","owner":"Speaker B","evidence":[1]}]"""))
        }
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
