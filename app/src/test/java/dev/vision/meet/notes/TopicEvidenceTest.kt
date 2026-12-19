package dev.vision.meet.notes

import dev.vision.meet.FactType
import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TopicEvidenceTest {
    private fun turn(id: Long, line: String, overlap: Boolean = false) =
        Turn(id, id * 1000, id * 1000 + 999, line, "A", overlap)

    // A real row number alone is not evidence. Exercise both decodes with an independent action.
    private fun rejected(topic: String, vararg source: Turn) {
        val events = mutableListOf<String>()
        val point = """{"type":"point","text":"$topic","evidence":[${source.indices.joinToString { (it + 1).toString() }}]}"""
        val meeting = source.toList() + turn(90, "I will send the report before the office closes.")
        val facts = NotesPipeline { events += it }.extract(meeting, 0, summary = { "[$point]" }) {
            """[$point,{"type":"action","text":"Send report","owner":"A","evidence":[${meeting.size}]}]"""
        }
        assertEquals(FactType.ACTION, facts.single().type)
        assertEquals(listOf(90L), facts.single().evidence)
        assertEquals(2, events.count { it == "CLAIM_REJECTED" })
        assertEquals(2, events.count { it == "VALIDATION_FAILED" })
        assertEquals(1, events.count { it == "SUMMARY_RETRY" })
    }

    @Test fun noModelInstructionsSeedConcreteMeetingContent() {
        for (prompt in listOf(NotesPipeline.INSTRUCTION, NotesPipeline.SUMMARY)) {
            assertFalse(Regex("recruitment|hiring|shortlist|Pune", RegexOption.IGNORE_CASE).containsMatchIn(prompt))
        }
    }

    @Test fun unsupportedModifiersNeverSurviveAWeakSharedWordOrScriptMismatch() {
        rejected("The discussion covered recruitment costs.", turn(1, "Freight costs went up."))
        rejected("Discussion about the maintenance cost.", turn(1, "We discussed the packaging cost."))
        rejected("The discussion covered costs.", turn(1, "We discussed costs."))
        rejected("Store closure", turn(1, "The bookstore had an enclosure."))
        rejected("Advertising budget", turn(1, "आज मौसम बहुत अच्छा है।"))
        rejected("Renovation costs fell.", turn(1, "Shipping costs fell.", overlap = true))
    }

    @Test fun separateClausesAndOppositesCannotBeStitchedIntoEvidence() {
        rejected("Maintenance costs", turn(1, "Maintenance is complete."), turn(2, "Packaging costs rose."))
        rejected("Maintenance costs", turn(1, "Maintenance is complete. Packaging costs rose."))
        rejected("Maintenance costs", turn(1, "Maintenance is complete and packaging costs rose."))
        rejected("Delivery costs fell.", turn(1, "Delivery costs rose but warehouse costs fell."))
        rejected("Delivery costs fell.", turn(1, "Delivery costs did not fall."))
        rejected("Cost of delivery was 20.", turn(1, "Cost of delivery was 30."), turn(2, "Cost of storage was 20."))
        rejected("Freight costs fall to 30.", turn(1, "We saw freight costs fall from 30 to 20."))
        rejected("No freight costs rose.", turn(1, "No questions. Freight costs rose."))
        rejected("Freight costs rose.", turn(1, "Freight costs rose. Freight costs never rose."))
    }

    @Test fun strongEvidenceRecoversTheActualTopicWithoutBlacklistingWordsFromTheOldPrompt() {
        val events = mutableListOf<String>()
        val points = NotesPipeline { events += it }.extract(listOf(
            turn(19, "Our recruitment costs fell this quarter."),
            turn(35, "We discussed battery design in detail."),
        ), 0, summary = {
            """[{"type":"point","text":"Discussion about the recruitment cost.","evidence":[1]},
                {"type":"point","text":"Battery design","evidence":[2]}]"""
        }) { """[{"type":"point","text":"Property costs fell.","evidence":[1]}]""" }
        assertEquals(listOf(19L, 35L), points.map { it.evidence.single() })
        assertTrue(points.none { it.review })
        assertEquals(1, events.count { it == "CLAIM_REJECTED" })
    }

    @Test fun hypotheticalAndOverlappingTopicsRemainReviewableWithMatchingAnchorsOnly() {
        for (source in listOf(
            turn(1, "If logistics costs fall, we can expand."),
            turn(1, "Logistics costs may fall."),
            turn(1, "Logistics costs fall?"),
            turn(1, "Logistics costs fall.", overlap = true),
        )) {
            assertFalse(Grounding.supportsTopic("Logistics costs fall.", listOf(source)))
            val events = mutableListOf<String>()
            val point = NotesPipeline { events += it }.extract(listOf(source), 0) {
                """[{"type":"point","text":"Logistics costs fall.","evidence":[1]}]"""
            }.single()
            assertTrue(point.review)
            assertEquals(listOf("CLAIM_REVIEW", "VALIDATION_FAILED"), events)
        }
    }

    @Test fun readingLegacyTopicsRechecksTheirSourceAndLaterCorrections() {
        val source = listOf(turn(10, "No questions. Freight costs rose."))
        assertTrue(Grounding.supportsTopic("Freight costs rose.", source))
        assertFalse(Grounding.supportsTopic("Freight costs rose.", emptyList()))
        assertFalse(Grounding.supportsTopic("Freight costs rose…", source))
        assertFalse(Grounding.supportsTopic("Recruitment costs rose.", source))
        assertFalse(Grounding.supportsTopic("Freight costs rose.", source,
            source + turn(20, "Actually freight costs never rose.")))
        assertFalse(Grounding.supportsTopic("Freight costs rose.", source,
            source + turn(20, "Drop that.")))
        assertTrue(Grounding.supportsTopic("Freight costs fall to 30.",
            listOf(turn(30, "We saw freight costs fall to 30."))))
    }

    @Test fun sharedSubjectWordsDoNotAuthoriseAnOppositeActionOrDecision() {
        for ((kind, lead) in listOf(FactType.ACTION to "I will", FactType.DECISION to "We agreed to")) {
            for ((spoken, wrong) in listOf("reduce" to "increase", "raise" to "lower")) {
                val source = listOf(turn(1, "$lead $spoken shipping costs."))
                fun check(verb: String) = Grounding.validate(
                    1, kind, "$verb shipping costs", source, null, null, null, null,
                )
                assertEquals(null, check(wrong))
                assertFalse(check(spoken)!!.review)
            }
        }
    }
}
