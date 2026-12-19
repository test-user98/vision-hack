package dev.vision.meet

import dev.vision.meet.audio.Pcm16
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackRangeTest {
    private val first = Turn(8, 200, 900, "We agree")
    private val last = Turn(3, 3_000, 4_000, "Friday")
    private val turns = listOf(first, last)

    @Test fun editorCanHearMissingWordsAfterLastTimestampWithoutExtendingEvidence() {
        val size = Pcm16.BYTES_PER_SECOND * 7L + 1
        fun end(edit: Boolean) = Pcm16.range(size, last.startMs, playbackEndMs(last, turns, edit)).endExclusive
        assertEquals(4_450L * 32, end(false))
        assertEquals(size - 1, end(true))
        assertEquals(0L, playbackEndMs(null, turns, false))
        assertEquals(4_000L, last.endMs)
    }

    @Test fun editorIncludesGapBeforeNextLineAndKeepsShortClipPadding() {
        assertEquals(1_350L, playbackEndMs(first, turns, false))
        assertEquals(last.startMs, playbackEndMs(first, turns, true))
        assertEquals(1_350L, playbackEndMs(first, listOf(first, last.copy(startMs = 940)), true))
    }

    @Test fun audioOnlyGapsDoNotShortenTranscriptEditsOrChangeTheSourceRange() {
        val marker = Turn(11, 1300, 1700, "", overlap = true)
        val timeline = listOf(first, marker, last)
        assertEquals(2150L, playbackEndMs(marker, timeline, false))
        assertEquals(3000L, playbackEndMs(first, timeline, true))
        assertEquals(0L, playbackEndMs(first, timeline.take(2), true))
    }
}
