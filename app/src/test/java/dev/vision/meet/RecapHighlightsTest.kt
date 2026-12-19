package dev.vision.meet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecapHighlightsTest {
    private val meeting = Meeting("fiction", "Planning", 0, 30_000, Stage.READY)
    private val topic = Turn(17, 200, 2200, "Customer support needs more training.", "A")
    private val action = Turn(19, 2300, 5000, "I can prepare the slides by Friday.", "B")
    private val draft = Fact(7, FactType.ACTION, "Prepare slides", listOf(19), review = true)
    private val detail = Detail(meeting, listOf(topic, action), listOf(draft))

    @Test fun quotesTheActualProposalFirstWithoutInventingAnOwner() {
        assertEquals(listOf(action, topic), detail.reviewHighlights())
        for (type in FactType.entries) {
            val supported = draft.copy(type = type, review = false)
            assertTrue(detail.copy(facts = listOf(supported)).reviewHighlights().isEmpty())
        }
    }

    @Test fun excludesDisputesAndUsesTheSavedCorrectionWithItsAudioRange() {
        val changed = "हमें ग्राहक सहायता के लिए और समय चाहिए।"
        val edited = detail.copy(feedback = mapOf(
            19L to TranscriptFeedback(TranscriptVote.DOWN),
            17L to TranscriptFeedback(TranscriptVote.CORRECTED, changed),
        ))
        assertEquals(listOf(topic.copy(text = changed)), edited.reviewHighlights())
        assertEquals(topic, edited.turns.first())
    }

    @Test fun omitsGreetingsNoiseAndWithdrawnIdeasEvenAcrossAGap() {
        val words = listOf(
            Turn(1, 0, 300, "Hello everyone, good morning!"),
            Turn(2, 400, 800, "Maybe offer a free upgrade."),
            Turn(10, 800, 1200, "", overlap = true),
            Turn(3, 1200, 1800, "Let's drop that."),
            Turn(4, 1850, 1900, "Um, okay, yeah."),
            Turn(5, 1950, 2600, "नमस्कार दोस्तों, आप सभी कैसे हैं?"),
            Turn(6, 2700, 3400, "हाय देयर, और क्या बात हो रही है?"),
            Turn(7, 3500, 4300, "Thank you so much for coming today."),
        )
        assertTrue(Detail(meeting, words, emptyList()).reviewHighlights().isEmpty())
    }

    @Test fun limitsDistinctReadingsAndRetainsNonSequentialIds() {
        val deadline = topic.copy(text = "Submit invoices today.")
        assertEquals(listOf(deadline), Detail(meeting, listOf(deadline), emptyList()).reviewHighlights())
        val extra = Turn(2, 5600, 6100, "Shipping delays affect our launch.")
        val clips = listOf(action, topic, extra, action.copy(id = 8, text = action.text.uppercase()),
            Turn(3, 7000, 7600, "Recruiting starts next month."))
        assertEquals(listOf(topic, action, extra), Detail(meeting, clips, emptyList()).reviewHighlights())
    }
}
