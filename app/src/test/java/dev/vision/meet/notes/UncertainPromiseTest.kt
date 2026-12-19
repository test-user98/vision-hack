package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UncertainPromiseTest {
    private val report = Turn(8, 100, 2_200, "I will send the report by Friday.", "A")
    private val slides = Turn(9, 2_400, 4_100, "I will prepare the slides by Monday.", "B")
    private val expected = Fact(1, FactType.ACTION, "Send the report", listOf(8), "Speaker A", "Friday")
    private fun recover(vararg turns: Turn) = CaptionContext.supplement(turns.toList(), emptyList())

    @Test fun laterFeedbackAboutTheSameObjectsDoesNotWithdrawEarlierPromises() {
        val discussion = (10L..270L).map { Turn(it, it * 5000, it * 5000 + 3500, "The initial trial went well.", "C") }
        val final = Turn(300, 1_380_000, 1_383_000, "Actually the slides and report are excellent.", "C")
        val all = listOf(report, slides) + discussion + final
        val jobs = listOf(expected, Fact(2, FactType.ACTION, "Prepare the slides", listOf(9), "Speaker B", "Monday"))
        assertEquals(jobs, CaptionContext.supplement(all, emptyList()))
        assertEquals(jobs, CaptionContext.supplement(all, jobs))
    }

    @Test fun distantRevocationsAndChangesStillPreventConfirmation() {
        for (reply in listOf("Cancel the report.", "Actually, the report is cancelled.", "Actually, the report is due Tuesday.",
            "Actually the report isn't needed.", "Actually, Mira will send the report.",
            "Actually, scratch the report.", "Actually, forget the report.", "Actually the report belongs to Mira now.",
            "Actually the report is optional.", "Actually the report is unnecessary.", "Actually the report is off.",
            "Actually the report has already been sent.", "Actually, the report can wait.",
            "Actually, the report looks great. No need to send it.")) {
            val change = Turn(300, 1_380_000, 1_383_000, reply, "C")
            assertTrue(reply, recover(report, change).isEmpty())
            val item = CaptionContext.supplement(listOf(report, change), listOf(expected)).single()
            assertTrue(reply, item.review)
            assertEquals(listOf(report.id, change.id), item.evidence)
        }
    }

    @Test fun uncertainPromiseKeepsOnlyItsOwnEvidenceAndNoOwner() {
        for (line in listOf(report.copy(speaker = null), report.copy(speaker = null, overlap = true, overlapVoices = "B,C"),
            report.copy(overlap = true))) {
            val task = expected.copy(owner = null, review = true)
            assertEquals(listOf(task), recover(line))
            assertEquals(listOf(task), CaptionContext.supplement(listOf(line), listOf(expected)))
            assertEquals(listOf(task), CaptionContext.supplement(listOf(line), listOf(task)))
            val second = slides.copy(text = "Okay.")
            val wider = expected.copy(evidence = listOf(line.id, second.id))
            assertEquals(listOf(wider.copy(owner = null, review = true)),
                CaptionContext.supplement(listOf(line, second), listOf(wider)))
            assertFalse(ExplicitCommitments.supportsReading(line, expected.text))
            assertEquals(listOf(task.copy(due = null)), recover(line.copy(text = "I will send the report.")))
            assertTrue(recover(line, slides.copy(text = "Cancel that.")).isEmpty())
            assertTrue(recover(line, slides.copy(text = "Actually Monday.")).isEmpty())
        }
    }

    @Test fun uncertainSpeechCannotInventObjectsOrConvertGuessesIntoTasks() {
        for (text in listOf("I will send it.", "I will send the report by kal.", "I will not send the report.",
            "I will send the report if approved.", "Maybe I will send the report.", "I will send the report?",
            "I will send the report by Monday or Tuesday.", "I will send the report by 12.")) {
            assertTrue(text, recover(report.copy(text = text, speaker = null)).isEmpty())
            assertTrue(text, recover(report.copy(text = text, speaker = null, overlap = true)).isEmpty())
        }
    }

    @Test fun aHindiRefusalAlsoFlagsAnExistingDraftEvenIfAlreadyCited() {
        val first = report.copy(text = "Main aaj 6:30 pm tak do demo videos post karunga.")
        val refusal = slides.copy(text = "नहीं, मैं वीडियो पोस्ट नहीं करूँगा।", speaker = "A")
        val post = expected.copy(text = "Post two demo videos", due = "today by 6:30 PM")
        val both = listOf(first.id, refusal.id)
        for (draft in listOf(post, post.copy(evidence = both))) {
            val actual = CaptionContext.supplement(listOf(first, refusal), listOf(draft))
            assertEquals(listOf(post.copy(evidence = both, review = true, due = null)), actual)
        }
    }
}
