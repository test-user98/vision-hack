package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HindiCommitmentsTest {
    private val project = "mujhe aaj project submit karna hai"
    private val videos = "main aaj 6:30 pm tak do demo videos post karunga"
    private val source = Turn(17, 8_000, 10_000, project, "C", wordTimesMs = listOf(8_180, 9_410))
    private val submit = Fact(0, FactType.ACTION, "Submit the project", listOf(17), "Speaker C", "today")
    private val post = submit.copy(text = "Post two demo videos", due = "today by 6:30 PM")

    @Test fun romanAndDevanagariFirstPersonObligationsRetainTheExactSource() {
        for (line in listOf(project, "मुझे आज प्रोजेक्ट सबमिट करना है।", "Mujhko आज project submit करना है!"))
            assertEquals(line, submit, HindiCommitments.inTurn(source.copy(text = line)))
        for (line in listOf(videos, "मैं आज ६:३० पी एम तक दो डेमो वीडियो पोस्ट करूँगा।",
            "मैं आज छह तीस पी एम तक दो डेमो वीडियोज़ पोस्ट करूँगी।",
            "Main Aaj 6:30 p.m. tak 2 demo videos post karungi.",
            "मैं आज six thirty pm तक २ demo videos post करूंगा।"))
            assertEquals(line, post, HindiCommitments.inTurn(source.copy(text = line)))
        assertEquals(project, source.text)
        assertEquals(listOf(8_180L, 9_410L), source.wordTimesMs)
    }

    @Test fun doesNotInferAnOwnerOrQuantityWhenEvidenceIsUnclear() {
        for (turn in listOf(source.copy(speaker = null), source.copy(overlap = true),
            source.copy(speaker = "A,B"), source.copy(speaker = "Someone")))
            assertEquals(submit.copy(owner = null, review = true), HindiCommitments.inTurn(turn))
        for (count in listOf("to", "टू", "टु")) {
            val turn = source.copy(text = videos.replace("do demo", "$count demo"))
            assertEquals(post.copy(text = "Post demo videos", review = true), HindiCommitments.inTurn(turn))
        }
    }

    @Test fun requiresUnambiguousFirstPersonGrammarDayAndClock() {
        for (line in listOf("क्या $project?", "shayad $project", "अगर $project", "He said $project.",
            "मुझे आज प्रोजेक्ट सबमिट नहीं करना है।", "main aaj project submit nahi karunga",
            "mujhe kal project submit karna hai", "Hum aaj project submit karenge", "Rani aaj project submit karegi",
            "मुझे आज प्रोजेक्ट सबमिट करूँगा", "मैं आज प्रोजेक्ट सबमिट करना है",
            "$project aur $videos", "$videos if approved", "$videos?", videos.replace(" pm", ""),
            videos.replace("6:30", "6:90"), videos.replace("6:30", "13:30"), videos.replace("tak", ""),
            videos.replace("do demo videos", "do"), videos.replace("do demo videos", "Ravi"),
            videos.replace("do demo videos", "three demo videos"), "main aaj project cancel karunga"))
            assertNull(line, HindiCommitments.inTurn(source.copy(text = line)))
    }

    @Test fun missedDraftRecoversDatedActionsWithoutTranslatingUnrelatedHindi() {
        val second = source.copy(id = 22, startMs = 11_000, endMs = 14_000, text = videos, speaker = "B")
        val expected = listOf(submit.copy(id = 1), post.copy(id = 2, evidence = listOf(22), owner = "Speaker B"))
        assertEquals(expected, CaptionContext.supplement(listOf(source, second), emptyList()))
        for (text in listOf("Main kal tak report share karunga.", "अभी एक सवाल पूछना है।", "अच्छा ठीक है।"))
            assertTrue(CaptionContext.supplement(listOf(source.copy(text = text)), emptyList()).isEmpty())
    }

    @Test fun onlyTheOriginalVoiceCanRetractItsMatchingPromise() {
        val reply = Turn(22, 10_100, 12_400, "नहीं, मैं वीडियो पोस्ट नहीं करूँगा।", "C")
        val original = source.copy(text = videos)
        for (text in listOf(reply.text, "Main demo videos post nahi karungi.", "मैं डेमो वीडियो पोस्ट नहीं करूंगी।")) {
            val refusal = reply.copy(text = text)
            assertTrue(text, HindiCommitments.withdraws(post, refusal))
            assertTrue(text, CaptionContext.supplement(listOf(original, refusal), emptyList()).isEmpty())
            val disputed = CaptionContext.supplement(listOf(original, refusal), listOf(post.copy(id = 1))).single()
            assertTrue(text, disputed.review)
            assertNull(disputed.due)
            assertEquals(listOf(17L, 22L), disputed.evidence)
        }
        assertTrue(HindiCommitments.withdraws(submit, reply.copy(text = "Mujhe project submit nahi karna hai.")))
        for (other in listOf(reply.copy(speaker = null), reply.copy(speaker = "A"), reply.copy(overlap = true),
            reply.copy(text = "मैं वीडियो अपलोड नहीं करूँगा।"), reply.copy(text = "मैं रिपोर्ट पोस्ट नहीं करूँगा।"),
            reply.copy(text = "मैं वीडियो पोस्ट नहीं करूँगा?"), reply.copy(text = "Mira said main video post nahi karungi.")))
            assertFalse(HindiCommitments.withdraws(post, other))
    }

    @Test fun shortFragmentsAndClockChangesRetainAllSourceIds() {
        val turns = listOf("मैं आज", "६:३० पी एम तक", "दो डेमो वीडियो", "पोस्ट करूँगा।").mapIndexed { i, text ->
            Turn(i + 1L, i * 1_000L, i * 1_000L + 800L, text, "C")
        }
        val task = post.copy(id = 1, evidence = listOf(1, 2, 3, 4))
        assertEquals(listOf(task), CaptionContext.supplement(turns, emptyList()))
        val correction = Turn(5, 4_000, 5_000, "नहीं, दस पी एम।", "C")
        val corrected = task.copy(evidence = task.evidence + 5L, due = "today by 10 PM")
        assertEquals(listOf(corrected), CaptionContext.supplement(turns + correction, emptyList()))
        val interrupted = turns.take(2) + turns.drop(2).map { it.copy(speaker = "A") }
        assertTrue(CaptionContext.supplement(interrupted, emptyList()).isEmpty())
    }
}
