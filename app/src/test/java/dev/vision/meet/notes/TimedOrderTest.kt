package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimedOrderTest {
    private val spoken = "Post two demo videos as well by 6:30 p.m."
    private val expected = Fact(1, FactType.ACTION, "Post two demo videos", listOf(1), due = "6:30 PM")
    private fun row(id: Long, text: String) = Turn(id, id * 1000, id * 1000 + 800, text, "A")
    private fun notes(vararg lines: String, draft: String = "[]"): List<Fact> {
        val rows = lines.mapIndexed { i, text -> row(i + 1L, text) }
        val facts = try {
            NotesPipeline().extract(rows, 0L, summary = { "[]" }) { draft }
        } catch (_: InvalidNotes) { emptyList() }
        return CaptionContext.supplement(rows, facts)
    }

    @Test fun personalAndCollectiveReadingsRetainQuantityUncertainty() {
        for (count in listOf("to", "टू", "टु")) {
            val line = "post $count demo videos as well by 6:30 PM"
            val unclear = expected.copy(text = "Post demo videos", review = true)
            assertEquals(listOf(unclear), notes(line))
            assertEquals(listOf(unclear.copy(owner = "Speaker A")), notes("I will $line"))
            assertEquals(listOf(unclear), notes("We need to $line"))
        }
        assertEquals(listOf(expected.copy(owner = "Speaker A")), notes("I need to post two demo videos by six thirty PM"))
    }

    @Test fun preserveSpokenCountsAndNeverTurnAPrepositionIntoAQuantity() {
        for (draft in listOf("[]", """[{"type":"action","text":"Post demo videos","evidence":[1]}]""",
            """[{"type":"action","text":"Post two demo videos","evidence":[1]}]""")) {
            assertEquals(listOf(expected), notes(spoken, draft = draft))
            assertEquals(listOf(expected.copy(text = "Post demo videos", review = true)),
                notes("Post to demo videos as well by 6:30 p.m.", draft = draft))
        }
        assertEquals(listOf(expected.copy(text = "Post the demo videos")), notes("Post the demo videos by six thirty PM."))
        assertEquals(listOf(expected.copy(text = "Upload 2 reports", due = "9:15 AM")),
            notes("Please upload 2 reports as well by nine fifteen AM."))
        val partial = expected.copy(text = "Post demo videos", owner = "Speaker A", due = null)
        val fixed = CaptionContext.supplement(listOf(row(1, spoken)), listOf(partial)).single()
        assertEquals(expected.copy(review = true), fixed)
    }

    @Test fun joinOnlyWithAClearVoiceAndKeepAllClockEvidence() {
        for (parts in listOf(
            listOf("Post two demo videos as well by", "6:30 p.m."),
            listOf("Post two demo videos as well", "by six thirty PM."),
            listOf("Post two demo videos", "by", "6:30 PM"),
            listOf("Post two demo videos by", "6:30", "PM."),
        )) assertEquals(parts.toString(), listOf(expected.copy(evidence = parts.indices.map { it + 1L })),
            notes(*parts.toTypedArray()))
        val left = row(1, "Post two demo videos by")
        val right = row(2, "6:30 PM")
        for (other in listOf(right.copy(speaker = "B"), right.copy(overlap = true),
            right.copy(startMs = 3100, endMs = 3900)))
            assertTrue(CaptionContext.supplement(listOf(left, other), emptyList()).isEmpty())
    }

    @Test fun mixedScriptFragmentsKeepEvidenceAndVerifiedTimeCorrections() {
        assertTrue(SpokenObligations.uncertainQuantity("आई विल पोस्ट टू डेमो वीडियोज"))
        assertEquals(listOf(expected.copy(text = "Post demo videos", evidence = listOf(1, 2), owner = "Speaker A", review = true)),
            notes("आई विल पोस्ट टू डेमो वीडियोज", "बाय सिक्स थर्टी पी एम।"))
        assertEquals(listOf(expected.copy(text = "Post the demo videos", evidence = listOf(1, 2), owner = "Speaker A", due = "1 PM")),
            notes("आई विल पोस्ट द डेमो वीडियोज़ बाय टेन पी एम", "नहीं, वन पी एम।"))
    }

    @Test fun onlyExplicitInstructionsQualify() {
        for (text in listOf("Should we post two demo videos by 6:30 PM?", "Do not post videos by 6:30 PM.",
            "We discussed posting videos by 6:30 PM", "Post videos was discussed by 6:30 PM",
            "She said, “Post demo videos by 6:30 PM.”", "“Post videos by 6:30 PM”",
            "If we get approval post videos by 6:30 PM.", "Post videos by 6:30 PM?",
            "Post videos by 6:30", "Post videos by 6:89 PM", "Post by 6:30 PM",
            "Post two by 6:30 PM", "Post videos maybe by 6:30 PM")) assertTrue(text, notes(text).isEmpty())
        val draft = """[{"type":"action","text":"Post two demo videos","evidence":[1]}]"""
        for (intro in listOf("No need to", "Do not", "Should we", "She said", "We discussed")) {
            assertTrue(intro, notes("$intro $spoken", draft = draft).isEmpty())
            assertTrue(intro, notes(intro, spoken).isEmpty())
        }
        assertTrue(notes("“$spoken”", draft = draft).isEmpty())
    }

    @Test fun anExplicitClockDenialCannotLeaveTheOldDeadline() {
        val original = "I will post two demo videos by ten p.m."
        val changed = "I will post to demo videos by 6:30 PM."
        for (draft in listOf("[]", """[{"type":"action","text":"Post two demo videos","evidence":[1]}]""")) {
            assertTrue(notes(original, "No, not ten PM.", draft = draft).isEmpty())
            assertTrue(notes(original, "No, not 10:00 PM.", draft = draft).isEmpty())
            assertTrue(notes("I will post two demo videos by 10:00 PM.", "No, not 10PM.", draft = draft).isEmpty())
            for (different in listOf("10:01 PM", "10:00 AM", "1 PM")) {
                assertEquals("10 PM", notes(original, "No, not $different.", draft = draft).single().due)
            }
            assertEquals(listOf(expected.copy(text = "Post demo videos", owner = "Speaker A",
                evidence = listOf(1, 2), due = "1:00 PM", review = true)),
                notes(changed, "No, change that to 1:00 PM.", draft = draft))
        }
    }

    @Test fun followUpsCanCorrectOrCancelAnOrder() {
        for (draft in listOf("[]", """[{"type":"action","text":"Post two demo videos","evidence":[1]}]""")) {
            for (reply in listOf("Don't post them.", "Drop the videos.", "Cancel that.", "Do not post.",
                "Don't post the videos.", "Cancel them.", "Let's not post anything.")) {
                assertTrue(reply, notes(spoken, reply, draft = draft).isEmpty())
            }
            for (reply in listOf("Actually, make it seven thirty PM.", "No, 7:30 p.m. instead.",
                "Actually, post them by seven thirty p.m.", "Actually post the demo videos by 7:30 PM.")) {
                assertEquals(reply, listOf(expected.copy(due = "7:30 PM", evidence = listOf(1, 2))),
                    notes(spoken, reply, draft = draft))
            }
        }
    }
}
