package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionBoundaryTest {
    private fun turn(i: Int, text: String) = Turn(i + 7L, i * 1000L, i * 1000L + 960, text, "A")
    private fun extract(vararg parts: String) = CaptionContext.supplement(parts.mapIndexed(::turn), emptyList())
    private fun details(fact: Fact) = listOf(fact.text, fact.owner, fact.due, fact.review)
    private val order = "post to demo videos as well by six thirty pm"
    private val interview = "i need to give an interview today"
    private val unknown = Fact(1, FactType.ACTION, "Post demo videos", listOf(7), due = "6:30 PM", review = true)

    private fun allCuts(text: String, expected: List<Fact>) {
        val tokens = text.split(" ")
        val fields = expected.map(::details)
        assertEquals(text, fields, extract(text).map(::details))
        for (cut in 1 until tokens.size) {
            val actual = extract(tokens.take(cut).joinToString(" "), tokens.drop(cut).joinToString(" "))
            assertEquals("cut $cut in $text", fields, actual.map(::details))
            assertTrue(actual.all { it.evidence.isNotEmpty() && it.evidence.all { id -> id in 7L..8L } })
        }
    }

    @Test fun timedInstructionsSurviveCutsAndTerminalFillers() {
        allCuts(order, listOf(unknown))
        allCuts("okay so like $order right and all", listOf(unknown))
        allCuts("the next action item is to $order", listOf(unknown))
        allCuts("पोस्ट टू डेमो वीडियोज़ ऐज़ वेल बाय सिक्स थर्टी पी एम", listOf(unknown))
        val clear = unknown.copy(text = "Post two demo videos", review = false)
        allCuts("post two demo videos as well by six thirty pm", listOf(clear))
        assertEquals(unknown.copy(evidence = listOf(7, 8, 9)), extract("post to", "demo videos", "as well by six thirty pm").single())
    }

    @Test fun adjacentTasksKeepTheirOwnDeadlinesAndTheExplicitSubject() {
        val task = Fact(1, FactType.ACTION, "Give an interview", listOf(7), "Speaker A", "today")
        allCuts("$interview and $order", listOf(task, unknown.copy(owner = "Speaker A")))
        allCuts("$order and send the report by seven pm", listOf(unknown,
            Fact(2, FactType.ACTION, "Send the report", listOf(7), due = "7 PM")))
        assertEquals(listOf(null, null), extract("we need to give an interview today and $order").map { it.owner })
        val unlabelled = turn(0, "$interview and $order").copy(speaker = null)
        for (line in listOf(unlabelled, unlabelled.copy(speaker = "A", overlap = true))) {
            val tasks = CaptionContext.supplement(listOf(line), emptyList())
            assertEquals(2, tasks.size)
            assertTrue(tasks.all { it.owner == null && it.review })
        }
    }

    @Test fun fourPartsMayCompleteASingleClockAndRetainAllEvidence() {
        val task = extract("i need to", "post to demo videos as well", "by six", "thirty pm").single()
        assertEquals(unknown.copy(owner = "Speaker A", evidence = listOf(7, 8, 9, 10)), task)
        val clipped = extract("i need to sub", "mit the project by six p", "m").single()
        assertEquals("Submit the project", clipped.text)
        assertEquals("6 PM", clipped.due)
        assertEquals(listOf(7L, 8L, 9L), clipped.evidence)
    }

    @Test fun noAuthorityAcrossSilenceUncertainVoicesOrUnsafePrefixes() {
        val start = turn(0, "post to demo")
        val end = turn(1, "videos as well by six thirty pm")
        for (other in listOf(end.copy(speaker = "B"), end.copy(speaker = null), end.copy(overlap = true),
            end.copy(startMs = 2660, endMs = 3200))) {
            assertTrue(CaptionContext.supplement(listOf(start, other), emptyList()).isEmpty())
        }
        for (prefix in listOf("if approved", "if approved i need to", "she said", "do not", "maybe", "should we")) {
            assertTrue(prefix, extract(prefix, order).isEmpty())
            assertTrue(prefix, extract("$prefix $order").isEmpty())
        }
        assertTrue(extract("post two demo", "videos as well by six thirty pm", "cancel that").isEmpty())
    }

    @Test fun anExplicitRequestDoesNotBorrowItsSpeakersIdentity() {
        val tasks = extract("i will send the report by six pm and please post two demo videos by seven pm")
        assertEquals(listOf("Speaker A", null), tasks.map { it.owner })
        assertEquals(listOf("6 PM", "7 PM"), tasks.map { it.due })
    }

    @Test fun qualifiersBeforeOrAfterTheCutBlockAutomaticConfirmation() {
        for (parts in listOf(
            arrayOf("i don't think", "i need to submit the project by six pm"),
            arrayOf("she said", "i will send the report by friday"),
            arrayOf("i will send the report", "by friday if approved"),
            arrayOf("i need to submit the project", "by six pm unless cancelled"),
            arrayOf("i need to submit the report", "by six pm or send the report by seven pm"),
            arrayOf("i need to submit the report by six pm", "or send the report by seven pm"),
            arrayOf("i need to submit the report by six pm or", "send the report by seven pm"),
        )) assertTrue(parts.toList().toString(), extract(*parts).none { !it.review })
    }

    @Test fun mixedPromisesRecoverAcrossCutsAndClockCorrectionsKeepTheDay() {
        val mixed = "main aaj 6:30 pm tak do demo videos post karunga"
        val task = Fact(1, FactType.ACTION, "Post two demo videos", listOf(7), "Speaker A", "today by 6:30 PM")
        allCuts(mixed, listOf(task))
        val corrected = extract(mixed, "actually make that seven pm").single()
        assertEquals(task.copy(evidence = listOf(7, 8), due = "today by 7 PM"), corrected)
    }
}
