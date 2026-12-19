package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic meetings exercise the same model-validation and recovery boundary as LocalNotes. */
class CommitmentCoverageTest {
    private fun turn(id: Long, text: String, speaker: String? = "A", overlap: Boolean = false) =
        Turn(id, id * 1000, id * 1000 + 900, text, speaker, overlap)

    private fun notes(turns: List<Turn>, draft: String = "[]"): List<Fact> =
        ExplicitCommitments.supplement(turns, NotesPipeline().extract(turns, 0) { draft })

    @Test fun fillsOnlyAbsentFieldsAndRetainsTheCorrectingTurn() {
        val turns = listOf(
            turn(11, "Aditi will share the contract by Tuesday.", "B"),
            turn(12, "Actually Thursday.", "B"),
            turn(13, "Someone should check the venue by Wednesday."),
        )
        val facts = notes(turns, """[
            {"type":"action","text":"Share contract","evidence":[1]},
            {"type":"action","text":"Check venue","evidence":[3],"owner":null}
        ]""")
        assertEquals(listOf(
            Fact(1, FactType.ACTION, "Share contract", listOf(11, 12), "Aditi", "Thursday"),
            Fact(2, FactType.ACTION, "Check venue", listOf(13), null, "Wednesday"),
        ), facts)
        assertEquals(facts, ExplicitCommitments.supplement(turns, facts))
    }

    @Test fun neverTransfersFieldsAcrossOwnersRolesOrSharedObjects() {
        val turns = listOf(
            turn(1, "Aditi will review the contract on Monday."),
            turn(2, "Vikas will review the contract on Tuesday."),
            turn(3, "Aditi will review the sales contract on Thursday."),
            turn(4, "Aditi will submit the contract on Friday."),
        )
        val facts = notes(turns, """[{"type":"action","text":"Review contract","evidence":[1]}]""")
        assertEquals(listOf("Aditi", "Vikas", "Aditi", "Aditi"), facts.map { it.owner })
        assertEquals(listOf("Monday", "Tuesday", "Thursday", "Friday"), facts.map { it.due })
        assertEquals(listOf(1L, 2L, 3L, 4L), facts.map { it.evidence.single() })
        assertFalse(facts.any { it.review })
    }

    @Test fun ambiguousOrContradictoryDraftIsNeverUpgradedByRecovery() {
        val turns = listOf(turn(7, "Tara will file the expense report by Friday."))
        val partial = Fact(11, FactType.ACTION, "File expense report", listOf(7))
        for (unsupported in listOf(
            partial.copy(review = true), partial.copy(owner = "Ajay"), partial.copy(due = "Monday"),
            partial.copy(text = "File report"), partial.copy(text = "Review expense report"),
            partial.copy(text = "File service report"),
        )) {
            assertEquals(listOf(unsupported), ExplicitCommitments.supplement(turns, listOf(unsupported)))
        }
        val competing = listOf(partial, partial.copy(id = 12, text = "File report"))
        assertEquals(competing, ExplicitCommitments.supplement(turns, competing))
        val recipient = notes(listOf(turn(8, "I will send the proposal to Ravi to review.")),
            """[{"type":"action","text":"Send proposal","owner":"Ravi","evidence":[1]}]""").single()
        assertTrue(recipient.review)
        assertNull(recipient.owner)
    }

    @Test fun mixedPromisesUseOnlyExplicitVoiceDatesAndActions() {
        val turns = listOf(
            turn(13, "Main slides somvar tak bhej dunga.", "B"),
            turn(14, "Nahi, Thursday ko.", "B"),
            turn(15, "मैं शुक्रवार तक रिपोर्ट शेयर कर दूँगी।", "C"),
            turn(16, "Mai invoice review karungi.", "D"),
            turn(17, "Someone should review the main contract."),
        )
        assertEquals(listOf(
            Fact(1, FactType.ACTION, "Send slides", listOf(13, 14), "Speaker B", "Thursday"),
            Fact(2, FactType.ACTION, "Share report", listOf(15), "Speaker C", "Friday"),
            Fact(3, FactType.ACTION, "Review invoice", listOf(16), "Speaker D"),
            Fact(4, FactType.ACTION, "Review the main contract", listOf(17)),
        ), notes(turns))
    }

    @Test fun aNameAndDeadlineFromTwoDifferentPromisesCannotBeCombined() {
        val changes = listOf(
            turn(1, "Aditi will share the contract by Friday."),
            turn(2, "Actually Vikas will share the contract by Thursday.", "B"),
        )
        val result = notes(changes,
            """[{"type":"action","text":"Share contract","owner":"Aditi","due":"Thursday","evidence":[1,2]}]""").single()
        assertEquals(Fact(1, FactType.ACTION, "Share contract", listOf(1, 2), review = true), result)
        for (join in listOf("or", "and", "ya")) {
            val pair = notes(listOf(turn(1, "Aditi $join Vikas will share the contract by Friday.")),
                """[{"type":"action","text":"Share contract","owner":"Vikas","due":"Friday","evidence":[1]}]""").single()
            assertTrue(pair.review)
            assertNull(pair.owner)
            assertNull(pair.due)
        }
    }

    @Test fun citingTheObjectionCannotConcealAReversalOrSecondChange() {
        for (objectName in listOf("contract", "signed contract")) for (reply in listOf("No.", "Actually Vikas will share it.")) {
            val first = turn(1, "Aditi will share the $objectName by Friday.")
            val disputed = notes(listOf(first, turn(2, reply)),
                """[{"type":"action","text":"Share contract","owner":"Aditi","due":"Friday","evidence":[1,2]}]""").single()
            assertTrue(disputed.review)
            assertNull(disputed.due)
            if (reply.contains("Vikas")) assertNull(disputed.owner)
            assertEquals(listOf(1L, 2L), disputed.evidence)
        }
        val corrected = listOf(turn(1, "I will share the contract by Friday."), turn(2, "Actually Monday."))
        val direct = notes(corrected,
            """[{"type":"action","text":"Share contract","owner":"A","due":"Monday","evidence":[1,2]}]""").single()
        assertFalse(direct.review)
        assertEquals("Monday", direct.due)
        val second = notes(corrected + turn(3, "No, Tuesday."),
            """[{"type":"action","text":"Share contract","owner":"A","due":"Monday","evidence":[1,2,3]}]""").single()
        assertTrue(second.review)
        assertNull(second.due)
        assertEquals(listOf(1L, 2L, 3L), second.evidence)
    }

    @Test fun uncertainMixedPromisesAndInterruptedCorrectionsAreNotConfirmed() {
        val original = turn(1, "Main report Friday tak bhej dunga.")
        for (row in listOf(
            original.copy(overlap = true), original.copy(speaker = null),
            turn(1, "Main kal tak report share karunga."), turn(1, "Main report nahi bhej dunga."),
            turn(1, "Main report ya slides bhej dunga."), turn(1, "मैं रिपोर्ट शेयर कर दूँगी?"),
            turn(1, "Main report Friday tak bhej dunga agar approved."),
            turn(1, "Main Monday tak report Friday tak bhej dunga."),
        )) assertTrue(notes(listOf(row)).isEmpty())
        for (correction in listOf(turn(2, "Friday nahi Monday.", "B"),
            turn(2, "Nahi, Tuesday.", overlap = true), turn(2, "Actually Tuesday?"))) {
            assertTrue(notes(listOf(original, correction)).isEmpty())
        }
    }

    @Test fun explicitDecisionsAreSeparateFromSuggestionsAndWithdrawals() {
        val facts = notes(listOf(
            turn(1, "We've decided to open a studio."),
            turn(2, "Actually, we changed our minds."),
            turn(3, "The team approved the safety plan."),
            turn(4, "The team agreed to extend the trial."),
            turn(5, "We should approve the hiring plan."),
            turn(6, "We have approved the launch if funding arrives."),
        ))
        assertEquals(listOf(
            Fact(1, FactType.DECISION, "Approved the safety plan", listOf(3)),
            Fact(2, FactType.DECISION, "Extend the trial", listOf(4)),
        ), facts)
    }

    @Test fun laterDirectEvidenceCanDisplaceTentativePointsWithoutReusingCitations() {
        val turns = listOf(
            turn(1, "Maybe battery costs fell."), turn(2, "Maybe repair costs fell."),
            turn(3, "Maybe labour costs fell."), turn(4, "Battery costs fell."),
            turn(5, "Our warranty covers repairs."),
        )
        val facts = notes(turns, """[
            {"type":"point","text":"Battery costs fell.","evidence":[1]},
            {"type":"point","text":"Repair costs fell.","evidence":[2]},
            {"type":"point","text":"Labour costs fell.","evidence":[3]},
            {"type":"point","text":"Battery costs fell.","evidence":[4]},
            {"type":"point","text":"Our warranty covers repairs.","evidence":[5]}
        ]""")
        assertEquals(3, facts.size)
        assertEquals(listOf(4L, 5L), facts.filterNot { it.review }.flatMap { it.evidence })
        assertEquals(1, facts.count { it.review })
        assertEquals(3, facts.map { it.id }.distinct().size)
    }
}
