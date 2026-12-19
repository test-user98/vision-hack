package dev.vision.meet.notes

import dev.vision.meet.FactType
import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests the same parsing and evidence rules as the native adapter without loading a model. */
class NotesPipelineTest {
    private fun turn(id: Long, text: String, speaker: String? = "A", overlap: Boolean = false) =
        Turn(id, id * 1_000, id * 1_000 + 500, text, speaker, overlap)

    private fun extract(vararg turns: Turn, answer: String) =
        NotesPipeline().extract(turns.toList(), 0L) { answer }

    @Test fun spokenAndRomanisedWeekdaysBecomeEnglishWithoutInventingAnOwner() {
        for ((day, aliases) in mapOf(
            "Monday" to listOf("मंडे", "somvaar"),
            "Tuesday" to listOf("ट्यूज़डे", "mangalwar"),
            "Wednesday" to listOf("वेडनेसडे", "budhvar"),
            "Thursday" to listOf("थर्सडे", "guruwar"),
            "Friday" to listOf("फ्राइडे", "फ़्राइडे", "shukrawar"),
            "Saturday" to listOf("सैटरडे", "shanivar"),
            "Sunday" to listOf("संडे", "raviwaar"),
        )) for (alias in aliases) {
            val source = listOf(turn(1, "Someone should send the report by $alias."))
            for (due in listOf(alias, day)) {
                val result = Grounding.validate(1, FactType.ACTION, "Send report", source, null, due, null, null)!!
                assertEquals(day, result.due)
                assertNull(result.owner)
                assertFalse(result.review)
            }
        }
    }

    @Test fun briefHindiCorrectionMustBeTheSameUninterruptedVoice() {
        val original = turn(5, "मैं report फ्राइडे तक भेज दूँगा।")
        val answer = """[{"type":"action","text":"Send report","owner":"A","due":"Friday","evidence":[1]}]"""
        for (reply in listOf("नहीं, मंडे।", "nahi Monday", "nahin somvar ko")) {
            val revised = extract(original, turn(6, reply), answer = answer).single()
            assertEquals("Monday", revised.due)
            assertEquals(listOf(5L, 6L), revised.evidence)
            assertEquals("Speaker A", revised.owner)
        }
        for (reply in listOf(turn(6, "नहीं, मंडे।", "B"), turn(6, "nahi Monday", overlap = true),
            turn(6, "नहीं, मंडे?"), turn(6, "nahi Monday is the budget meeting"))) {
            assertEquals("Friday", extract(original, reply, answer = answer).single().due)
        }
    }

    @Test fun uncertainDatesAndNamesRequireReviewAndNextWeekIsPreserved() {
        fun draft(spoken: String, due: String) = Grounding.validate(
            1, FactType.ACTION, "Send report", listOf(turn(1, "Someone should send the report $spoken.")),
            "Prashant", due, null, null,
        )!!
        for ((spoken, due) in listOf("कल" to "कल", "kal" to "tomorrow", "Somwari" to "Monday",
            "फ्राइडे नहीं, मंडे" to "Friday", "मंडे" to "Friday", "next week मंडे" to "Monday")) {
            val result = draft(spoken, due)
            assertNull(result.owner)
            assertNull(result.due)
            assertTrue(result.review)
        }
        assertEquals("Monday", draft("फ्राइडे नहीं, मंडे", "Monday").due)
        assertEquals("next week Friday", draft("अगले हफ्ते फ्राइडे", "next week Friday").due)
    }

    @Test fun negativeDaysAndDroppedModifiersRequireReviewEvenWhenOwnerIsOpen() {
        fun draft(spoken: String, due: String) = Grounding.validate(
            1, FactType.ACTION, "Send report", listOf(turn(1, "Someone should send the report $spoken.")),
            null, due, null, null,
        )!!
        for (phrase in listOf("agle somvar", "अगले सोमवार", "नेक्स्ट मंडे")) {
            assertNull(draft(phrase, "Monday").due)
            assertTrue(draft(phrase, "Monday").review)
            assertEquals("next Monday", draft(phrase, "next Monday").due)
        }
        for (phrase in listOf("on Monday, not Friday", "मंडे, फ्राइडे नहीं")) {
            val result = draft(phrase, "Friday")
            assertNull(result.due)
            assertTrue(result.review)
        }
        assertEquals("Friday", draft("फ्राइडे तक", "फ्राइडे तक").due)
        assertEquals("Monday", draft("somvar ko", "somvar ko").due)
    }

    @Test fun unresolvedAlternativesCannotCreateADeadline() {
        for (options in listOf("Friday or Monday", "फ्राइडे या मंडे", "shukravar ya somvar")) {
            val draft = Grounding.validate(1, FactType.ACTION, "Send report",
                listOf(turn(1, "Someone should send the report $options.")), null, "Monday", null, null)!!
            assertNull(draft.due)
            assertTrue(draft.review)
        }
    }

    @Test fun extractsHinglishAndRemapsEvidenceToPermanentIds() {
        val facts = extract(
            turn(41, "मैं proposal Monday तक भेज दूँगा।", "B"),
            turn(42, "Monday नहीं, Tuesday.", "B"),
            turn(43, "Someone should check inventory."),
            turn(44, "We agreed to open two shops."),
            answer = """[
                {"type":"action","text":"Send proposal","owner":"B","due":"Tuesday","evidence":[2,1,2]},
                {"type":"action","text":"Check inventory","owner":null,"due":null,"evidence":[3]},
                {"type":"decision","text":"Open two shops","evidence":[4]}
            ]""",
        )
        assertEquals(3, facts.size)
        assertEquals(listOf(41L, 42L), facts[0].evidence)
        assertEquals("Speaker B", facts[0].owner)
        assertEquals("Tuesday", facts[0].due)
        assertFalse(facts[0].review)
        assertNull(facts[1].owner)
        assertNull(facts[1].due)
        assertFalse(facts[1].review)
        assertEquals(FactType.DECISION, facts[2].type)
    }

    @Test fun correctsOnlyACloselyFollowingSameSpeakerDeadlineAndKeepsBothSources() {
        val original = turn(80, "I'll send the proposal by Monday.")
        val correction = turn(81, "Actually Tuesday instead.")
        val answer = """[{"type":"action","text":"Send proposal","owner":"A","due":"Monday","evidence":[1]}]"""
        val updated = extract(original, correction, answer = answer).single()
        assertEquals("Tuesday", updated.due)
        assertEquals(listOf(80L, 81L), updated.evidence)
        for (different in listOf(correction.copy(speaker = "B"), correction.copy(overlap = true),
            correction.copy(text = "Actually the budget meeting is Friday."),
            correction.copy(text = "Actually Friday is a holiday."),
            correction.copy(text = "Actually Tuesday?"), correction.copy(startMs = 110_000L))) {
            assertEquals("Monday", extract(original, different, answer = answer).single().due)
        }
    }

    @Test fun negatedOrQuestionedAssignmentsAreNotConfirmedTasks() {
        for (text in listOf("Prashant will not send the report.", "Prashant will send the report?",
            "Prashant won't send the report.", "Prashant report नहीं भेजेगा।")) {
            val facts = extract(
                turn(25, "The deadline is Friday."),
                turn(26, text),
                answer = """[
                  {"type":"point","text":"Deadline is Friday","evidence":[1]},
                  {"type":"action","text":"Send report","owner":"Prashant","evidence":[2]}
                ]""",
            )
            assertEquals(FactType.POINT, facts.single().type)
        }
    }

    @Test fun rejectedProposalAndUnknownReferencesNeverBecomeFacts() {
        val events = mutableListOf<String>()
        val facts = NotesPipeline { events += it }.extract(
            listOf(
                turn(11, "Let's give a discount."),
                turn(12, "No, drop that idea.", "B"),
                turn(13, "We need to stock 15 units."),
            ), 0L,
        ) {
            """[
              {"type":"decision","text":"Give a discount","evidence":[1]},
              {"type":"decision","text":"Give a discount","evidence":[1,2]},
              {"type":"action","text":"Pay deposit","evidence":[3,99]},
              {"type":"point","text":"Stock 50 units","evidence":[3]},
              {"type":"point","text":"Stock 15 units","evidence":[3]}
            ]"""
        }
        assertEquals("Stock 15 units", facts.single().text)
        assertEquals(List(4) { "VALIDATION_FAILED" }, events)
    }

    @Test fun anInvitationOrMentionDoesNotProveAnOwner() {
        val fact = extract(
            turn(17, "Prashant, your thoughts on the budget?"),
            turn(18, "Before Prashant answers, someone should review the budget.", "B"),
            answer = """[{"type":"action","text":"Review budget","owner":"Prashant","due":"Friday","evidence":[1,2]}]""",
        ).single()
        assertTrue(fact.review)
        assertNull(fact.owner)
        assertNull(fact.due)
    }

    @Test fun aTentativeIdeaOrLaterWithdrawalIsNotADecision() {
        val facts = extract(
            turn(20, "Maybe we could offer a discount."),
            turn(21, "We agreed to hire a designer."),
            turn(22, "We will discuss the office tomorrow."),
            turn(23, "Cancel the designer hire."),
            answer = """[
              {"type":"decision","text":"Offer a discount","evidence":[1]},
              {"type":"decision","text":"Hire a designer","evidence":[2]},
              {"type":"point","text":"Discuss the office","evidence":[3]}
            ]""",
        )
        assertEquals(FactType.POINT, facts.single().type)
        assertFalse(Grounding.withdrawsClaim("Drop the discount.", "Hire a designer"))
        assertFalse(Grounding.withdrawsClaim("Drop that.", "Hire a designer"))
        assertTrue(Grounding.withdrawsClaim("Drop the designer hire.", "Hire a designer"))
    }

    @Test fun weakContentMatchRequiresReviewEvenWithRealTurnId() {
        val fact = extract(
            turn(41, "We agreed to print the report."),
            answer = """[{"type":"decision","text":"Destroy the report","evidence":[1]}]""",
        ).single()
        assertTrue(fact.review)
    }

    @Test fun numbersThatAreNotDatesAreNeverUsedAsDueDates() {
        for (date in listOf("15", "15 units")) {
            val fact = extract(turn(17, "I will stock 15 units."),
                answer = """[{"type":"action","text":"Stock 15 units","due":"$date","evidence":[1]}]""").single()
            assertNull(fact.due)
            assertTrue(fact.review)
        }
    }

    @Test fun explicitAssignmentIsSeparateFromThePersonSpeaking() {
        val fact = extract(
            turn(72, "Ravi will submit the budget on Friday.", "C"),
            answer = """[{"type":"action","text":"Submit budget","owner":"Ravi","due":"Friday","evidence":[1]}]""",
        ).single()
        assertEquals("Ravi", fact.owner)
        assertEquals("Friday", fact.due)
        assertFalse(fact.review)
    }

    @Test fun uncertainVoicesNeverAcquireInventedOwners() {
        for (speaker in listOf(turn(12, "I will send the report.", null),
            turn(12, "I will send the report.", "C", true), turn(12, "I will send the report.", "B"))) {
            val fact = extract(speaker,
                answer = """[{"type":"action","text":"Send report","owner":"C","evidence":[1]}]""").single()
            assertTrue(fact.review)
            assertNull(fact.owner)
        }
    }

    @Test fun emptyAndCorruptRepliesAreDistinct() {
        assertTrue(NotesPipeline().extract(emptyList(), 0) { error("Unexpected inference") }.isEmpty())
        assertTrue(extract(turn(1, "Hello"), answer = "[]").isEmpty())
        var calls = 0
        assertThrows(InvalidNotes::class.java) {
            NotesPipeline().extract(listOf(turn(7, "Some words")), 0) {
                calls++
                "malformed response"
            }
        }
        assertEquals(2, calls)
        assertThrows(InvalidNotes::class.java) {
            extract(turn(7, "Hello"), answer = """[{"type":"action","text":"Send a payment","evidence":[9]}]""")
        }
    }

    @Test fun correctionInAnotherBatchReplacesAnActionWithoutForgettingEvidence() {
        val turns = listOf(
            turn(100, "I will deliver the report on Monday. " + "background ".repeat(470)),
            turn(101, "Background. ".repeat(380)),
            turn(102, "Actually I will deliver the report on Friday."),
        )
        val facts = NotesPipeline().extract(turns, 0L) { prompt ->
            when {
                "Monday" in prompt.substringAfter("transcript]:") ->
                    """[{"type":"action","text":"Deliver report","owner":"A","due":"Monday","evidence":[1]}]"""
                "Actually" in prompt -> {
                    assertTrue(prompt.contains("Earlier notes"))
                    val index = prompt.lineSequence().single { "Actually" in it }.substringAfter('[').substringBefore(',')
                    """[{"type":"action","text":"Deliver report","owner":"A","due":"Friday","replaces":1,"evidence":[$index]}]"""
                }
                else -> "[]"
            }
        }
        assertEquals("Friday", facts.single().due)
        assertEquals(listOf(100L, 102L), facts.single().evidence)
    }

    @Test fun anUnrelatedWithdrawalInALaterBatchDoesNotEraseTheEarlierDecision() {
        val turns = listOf(
            turn(1, "We agreed to hire a designer. " + "background ".repeat(470)),
            turn(2, "Background. ".repeat(380)),
            turn(3, "Drop the discount."),
        )
        val facts = NotesPipeline().extract(turns, 0L) { prompt ->
            when {
                "designer" in prompt.substringAfter("transcript]:") ->
                    """[{"type":"decision","text":"Hire a designer","evidence":[1]}]"""
                "Drop the discount." in prompt -> {
                    val index = prompt.lineSequence().single { "Drop the discount." in it }
                        .substringAfter('[').substringBefore(',')
                    """[{"type":"drop","replaces":1,"evidence":[$index]}]"""
                }
                else -> "[]"
            }
        }
        assertEquals("Hire a designer", facts.single().text)
        assertEquals(listOf(1L), facts.single().evidence)
    }

    @Test fun malformedOpeningBatchDoesNotSuppressALaterCommitment() {
        val events = mutableListOf<String>()
        val facts = NotesPipeline { events += it }.extract(
            listOf(turn(1, "Background. ".repeat(600)), turn(2, "I will send the report.")), 0L,
        ) { prompt ->
            if ("send the report" !in prompt) "malformed"
            else {
                val index = prompt.lineSequence().single { "send the report" in it }
                    .substringAfter('[').substringBefore(',')
                """[{"type":"action","text":"Send report","owner":"A","evidence":[$index]}]"""
            }
        }
        assertEquals(listOf(2L), facts.single().evidence)
        assertTrue("VALIDATION_FAILED" in events)
    }
}
