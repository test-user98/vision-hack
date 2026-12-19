package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptSummaryTest {
    private fun row(n: Int, text: String) = Turn(80L + n * 7, n * 1_000L, n * 1_000L + 900, text, "A")
    private fun point(text: String, refs: String = "1") =
        """{"type":"point","text":"$text","evidence":[$refs]}"""

    private val subjects = mapOf(0 to "Screen brightness improved.", 6 to "Delivery costs fell.",
        12 to "Battery life increased.")

    // Six rows per window. Evidence positions are local to each prompt and are never saved as IDs.
    private fun meeting(): List<Turn> = List(18) { n ->
        val topic = subjects[n] ?: when (n) {
            1 -> "Packaging waste decreased."
            2 -> "Courier fees increased."
            else -> "Other matters."
        }
        row(n, ("Row$n. $topic " + "Further details. ".repeat(60)).take(990))
    }

    private fun answer(prompt: String): String {
        val rows = prompt.lineSequence().filter { it.startsWith("[") }.toList()
        val claims = subjects.values.mapNotNull { text ->
            val n = rows.indexOfFirst { text in it }
            if (n < 0) null else point(text, (n + 1).toString())
        }
        return claims.joinToString(prefix = "[", postfix = "]")
    }

    @Test fun dedicatedPassVisitsEveryWindowAndKeepsBeginningMiddleAndEnd() {
        val turns = meeting()
        val seen = mutableListOf<Int>()
        val facts = NotesPipeline().summarise(turns.reversed()) { prompt ->
            val ids = Regex("""Row(\d+)\.""").findAll(prompt).map { it.groupValues[1].toInt() }.toList()
            assertTrue(ids.size in 1..6)
            seen += ids
            if (0 in ids) listOf(point(subjects.getValue(0)), point("Packaging waste decreased.", "2"),
                point("Courier fees increased.", "3")).joinToString(prefix = "[", postfix = "]")
            else answer(prompt)
        }
        assertEquals(turns.indices.toList(), seen)
        assertEquals(subjects.values.toList(), facts.map(Fact::text))
        assertEquals(subjects.keys.map { turns[it].id }, facts.map { it.evidence.single() })
        assertTrue(facts.all { it.type == FactType.POINT && !it.review && it.owner == null && it.due == null })
        assertEquals(3, facts.distinctBy(Fact::id).size)
    }

    @Test fun normalInferenceCoversAllWindowsAndCanRetryAcrossThemInOneCall() {
        val turns = meeting()
        var calls = 0
        var retries = 0
        val facts = NotesPipeline().extract(turns, 0, summary = { prompt ->
            retries++
            assertTrue(prompt.length < 6_500)
            answer(prompt)
        }) { calls++; "[]" }
        assertEquals(3, calls)
        assertEquals(1, retries)
        assertEquals(subjects.values.toList(), facts.map(Fact::text))
        assertEquals(subjects.keys.map { turns[it].id }, facts.map { it.evidence.single() })
    }

    @Test fun splitSentenceRequiresAdjacentSoloRowsAndKeepsTheirTimes() {
        val first = row(1, "We discussed the battery")
        val next = row(2, "design and testing.")
        val text = "The team focused on battery design."
        val response = "[" + point(text, "1,2") + "]"
        val pipeline = NotesPipeline()
        val expected = listOf(Fact(1, FactType.POINT, text, listOf(first.id, next.id)))
        assertEquals(expected, pipeline.summarise(listOf(first, next)) { response })
        assertEquals(expected, pipeline.extract(listOf(first, next), 0) { response })
        assertTrue(Grounding.supportsTopic(text, listOf(first, next), listOf(first, next)))
        for (turns in listOf(
            listOf(first, next.copy(speaker = "B")),
            listOf(first.copy(speaker = null), next.copy(speaker = null)),
            listOf(first, next.copy(overlap = true)),
            listOf(first, next.copy(startMs = 3_101, endMs = 4_000)),
            listOf(first.copy(text = "We discussed the battery."), next),
            listOf(first, Turn(120, 1900, 2000, "", overlap = true), next),
            listOf(first, next, row(3, "Drop that.")),
        )) assertTrue(pipeline.summarise(turns) { response }.isEmpty())
    }

    @Test fun shortAndOverlapOnlyMeetingsGetAChanceWithoutInventingDetails() {
        val pipeline = NotesPipeline()
        val turn = row(1, "Repair costs rose.")
        val answer = "[" + point(turn.text) + "]"
        for (overlap in listOf(false, true)) {
            val source = listOf(turn.copy(overlap = overlap))
            val fact = pipeline.extract(source, 0, summary = { answer }) { "[]" }.single()
            assertEquals(overlap, fact.review)
            assertEquals(listOf(turn.id), fact.evidence)
        }
        val blank = turn.copy(overlap = true, text = "")
        assertTrue(pipeline.summarise(listOf(blank)) { error("No words") }.isEmpty())
    }

    @Test fun focusedPassCannotCreateTasksOrInventATranslationAmountOrDecision() {
        val input = listOf(row(1, "आज मौसम बहुत अच्छा है।"), row(2, "We discussed delivery costs."),
            row(3, "We dropped that idea."))
        for (claim in listOf(
            point("Hiring expenses rose."),
            point("Delivery costs were 50.", "2"),
            point("The team approved delivery costs.", "2"),
            point("Delivery costs.", "81"),
            """{"type":"decision","text":"Delivery costs","evidence":[2]}""",
            """{"type":"action","text":"Discuss delivery costs","evidence":[2]}""",
        )) assertTrue(claim, NotesPipeline().summarise(input) { "[$claim]" }.isEmpty())
    }

    @Test fun malformedMiddleDecodeCannotEraseOtherSupportedPoints() {
        val events = mutableListOf<String>()
        val notes = NotesPipeline { events += it }.summarise(meeting()) { prompt ->
            if ("Delivery costs fell." in prompt) "[{" else answer(prompt)
        }
        assertEquals(listOf(subjects[0], subjects[12]), notes.map(Fact::text))
        assertTrue("DRAFT_INVALID" in events)
        assertFalse(events.any { "costs" in it })
    }

    @Test fun aFormattedClockDoesNotMakeAConfirmedEnglishActionUnsupported() {
        for (clock in listOf("six PM", "6 pm", "6 PM")) {
            val source = row(2, "I need to submit the report by $clock.")
            val action = NotesPipeline().extract(listOf(source), 0) {
                """[{"type":"action","text":"Submit the report","owner":"A","due":"6 PM","evidence":[1]}]"""
            }.single()
            assertEquals(Fact(1, FactType.ACTION, "Submit the report", listOf(source.id), "Speaker A", "6 PM"), action)
        }
    }

    @Test fun earlierQuantitiesAndTrendsCannotOutliveSpokenCorrections() {
        for ((original, correction) in listOf(
            "Shipping costs increased by 20%." to "Correction, shipping costs increased by 10%.",
            "Shipping costs rose." to "Actually, shipping costs fell.",
            "Shipping costs increased." to "Actually shipping costs decreased.",
        )) {
            val turns = listOf(row(1, original), row(2, correction))
            val draft = "[" + point(original) + "]"
            assertTrue(NotesPipeline().summarise(turns) { draft }.isEmpty())
            assertFalse(Grounding.supportsTopic(original, turns.take(1), turns))
            val accepted = NotesPipeline().summarise(turns) {
                "[" + point(correction.substringAfter("shipping").let { "Shipping$it" }, "2") + "]"
            }
            assertEquals(listOf(turns[1].id), accepted.single().evidence)
        }
    }

    @Test fun speakerAndFailureWordsCannotBeDroppedAsFraming() {
        for ((source, changed) in listOf(
            "They approved the launch." to "We approved the launch.",
            "They approved the launch." to "The team approved the launch.",
            "The pilot failed to reduce shipping costs." to "The pilot reduces shipping costs.",
            "The pilot was unable to reduce shipping costs." to "The pilot reduced shipping costs.",
            "We decided to postpone launch." to "We decided to launch.",
            "We decided to delay the pilot." to "We decided on the pilot.",
            "We agreed to defer the trial." to "We agreed to the trial.",
        )) {
            val turns = listOf(row(1, source))
            assertTrue(NotesPipeline().summarise(turns) { "[" + point(changed) + "]" }.isEmpty())
            assertFalse(Grounding.supportsTopic(changed, turns))
        }
        val two = listOf(row(1, "They approved"), row(2, "the launch."))
        assertFalse(Grounding.supportsTopic("We approved the launch.", two))
        assertTrue(Grounding.supportsTopic("They approved the launch.", two))
        val delayed = listOf(row(1, "We decided to postpone"), row(2, "the launch."))
        assertFalse(Grounding.supportsTopic("We decided to launch.", delayed))
        assertTrue(Grounding.supportsTopic("We decided to postpone the launch.", delayed))
    }
}
