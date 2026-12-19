package dev.vision.meet.notes

import dev.vision.meet.FactType
import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SummaryCoverageTest {
    private fun turn(id: Long, text: String) = Turn(id, id * 1000, id * 1000 + 999, text, "A")

    private val meeting = listOf(
        turn(12, "The battery design improved."),
        turn(28, "The warranty covers repairs for all the units sold through our stores."),
        turn(84, "The factory moved production closer to the warehouse to reduce transit time."),
    )

    @Test fun partialCoverageGetsOneRetryAndPreservesDistinctCitations() {
        var calls = 0
        val facts = NotesPipeline().extract(meeting, 0, summary = { prompt ->
            calls++
            assertTrue("Maximum 2" in prompt)
            assertTrue("battery design" in prompt)
            """[
                {"type":"point","text":"The team discussed battery design.","evidence":[1]},
                {"type":"point","text":"The warranty covers repairs.","evidence":[2]},
                {"type":"point","text":"Production moved closer to the warehouse.","evidence":[3]}
            ]"""
        }) { """[{"type":"point","text":"Battery design","evidence":[1]}]""" }
        assertEquals(1, calls)
        assertEquals(listOf(12L, 28L, 84L), facts.map { it.evidence.single() })
        assertEquals(listOf(1L, 2L, 3L), facts.map { it.id })
    }

    @Test fun missingSummaryRecoversSeveralPointsWithoutInventingSupport() {
        val facts = NotesPipeline().extract(meeting, 0, summary = {
            """[
                {"type":"point","text":"Battery design improved.","evidence":[1]},
                {"type":"point","text":"Warranty covers 80 repairs.","evidence":[2]},
                {"type":"point","text":"The factory moved production.","evidence":[3]}
            ]"""
        }) { "invalid" }
        assertEquals(listOf(12L, 84L), facts.map { it.evidence.single() })
    }

    @Test fun fragmentsOnEitherPassNeverReplaceOrRemoveAShortTask() {
        val turns = meeting.take(1) + turn(22, "I will call Jo.")
        val task = """{"type":"action","text":"Call Jo","evidence":[2],"owner":"A"}"""
        for (cut in listOf("Battery design and", "Battery design is.", "Battery design…", "Battery design...", "Battery")) {
            val fragment = """{"type":"point","text":"$cut","evidence":[1]}"""
            var retries = 0
            val facts = NotesPipeline().extract(turns, 0, summary = {
                retries++
                "[$fragment]"
            }) { "[$fragment,$task]" }
            assertEquals(1, retries)
            assertEquals(FactType.ACTION, facts.single().type)
            assertEquals("Speaker A", facts.single().owner)
            assertEquals(listOf(22L), facts.single().evidence)
        }
    }

    @Test fun fullSummaryDoesNotConsumeAdditionalCallsOrDisplaceActions() {
        val facts = NotesPipeline().extract(meeting + turn(97, "I will send the invoice."), 0,
            summary = { error("Summary already complete") }) {
            """[
                {"type":"point","text":"Battery design improved.","evidence":[1]},
                {"type":"point","text":"Warranty covers repairs.","evidence":[2]},
                {"type":"point","text":"The factory moved production.","evidence":[3]},
                {"type":"point","text":"The warehouse reduced transit time.","evidence":[3]},
                {"type":"action","text":"Send invoice","evidence":[4],"owner":"A"}
            ]"""
        }
        assertEquals(3, facts.count { it.type == FactType.POINT })
        assertEquals(FactType.ACTION, facts.last().type)
        assertEquals(listOf(97L), facts.last().evidence)
    }

    @Test fun compactTopicWithExplicitCommitmentsDoesNotTriggerAnExtraDecode() {
        val facts = NotesPipeline().extract(meeting + turn(97, "I will send the invoice."), 0,
            summary = { error("All substantive turns already accounted for") }) {
            """[
                {"type":"point","text":"Battery design improved.","evidence":[1]},
                {"type":"decision","text":"Warranty covers repairs.","evidence":[2]},
                {"type":"decision","text":"The factory moved production.","evidence":[3]},
                {"type":"action","text":"Send invoice","evidence":[4],"owner":"A"}
            ]"""
        }
        assertEquals(4, facts.size)
    }

    @Test fun bothPassesRejectStaleDatesInventedAssignmentsAndFlippedNegation() {
        val turns = listOf(
            turn(1, "I will send the invoice by Monday."),
            turn(2, "Actually Tuesday."),
            turn(3, "The battery design is not final."),
        )
        val extra = """{"type":"point","text":"The invoice deadline is Monday.","evidence":[1]},
            {"type":"point","text":"Neha will send the invoice.","evidence":[1]},
            {"type":"point","text":"The battery design is final.","evidence":[3]}"""
        val facts = NotesPipeline().extract(turns, 0, summary = { "[$extra]" }) {
            """[$extra,{"type":"action","text":"Send invoice","owner":"A","due":"Monday","evidence":[1]}]"""
        }
        assertEquals("Tuesday", facts.single().due)
        assertEquals(listOf(1L, 2L), facts.single().evidence)
    }

    @Test fun aLaterWindowCanWithdrawAnEarlierTopicOnBothPasses() {
        val turns = listOf(
            turn(1, "We agreed to offer a discount."),
            turn(2, "This topic is unrelated. ".repeat(290)),
            turn(3, "Drop the discount."),
            turn(4, "I will call Jo."),
        )
        val draft = """[{"type":"point","text":"Offer a discount","evidence":[1]}]"""
        var calls = 0
        val facts = NotesPipeline().extract(turns, 0, summary = { calls++; draft }) { prompt ->
            if ("offer a discount" in prompt) draft else {
                val index = prompt.lineSequence().single { "call Jo" in it }.substringAfter('[').substringBefore(',')
                """[{"type":"action","text":"Call Jo","owner":"A","evidence":[$index]}]"""
            }
        }
        assertEquals(1, calls)
        assertEquals(listOf(4L), facts.single().evidence)
    }

    @Test fun englishContractionsAndHinglishNegationCannotBecomeAffirmativeTopics() {
        for (phrase in listOf("isn't final", "wasn’t final", "final nahi hai", "final nahin hai",
            "final nhi hai", "final नही है", "final नहीं है")) {
            val turns = listOf(turn(1, "The battery design $phrase."), turn(2, "I will send the invoice."))
            val extra = """{"type":"point","text":"The battery design is final.","evidence":[1]},
                {"type":"point","text":"Neha to send the invoice.","evidence":[2]},
                {"type":"point","text":"Send the invoice assigned to Neha.","evidence":[2]}"""
            var retries = 0
            val facts = NotesPipeline().extract(turns, 0, summary = { retries++; "[$extra]" }) {
                """[$extra,{"type":"action","text":"Send invoice","owner":"A","evidence":[2]}]"""
            }
            assertEquals(1, retries)
            assertEquals("Speaker A", facts.single().owner)
        }
    }

    @Test fun anAdjacentCorrectionDisplacesThePositiveClaimWithoutSuppressingOtherTopics() {
        val turns = listOf(
            turn(1, "The battery design changed."),
            turn(2, "No, the battery design did not change."),
            turn(3, "The factory relocated."),
        )
        val facts = NotesPipeline().extract(turns, 0) {
            """[
                {"type":"point","text":"The battery design changed.","evidence":[1]},
                {"type":"point","text":"The battery design did not change.","evidence":[2]},
                {"type":"point","text":"The factory relocated.","evidence":[3]}
            ]"""
        }
        assertEquals(listOf(2L, 3L), facts.map { it.evidence.single() })
    }
}
