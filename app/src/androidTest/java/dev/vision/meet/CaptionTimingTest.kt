package dev.vision.meet

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptionTimingTest {
    @Test fun changedSuffixAndWordsOnlyVisibleAtCommitUseLaterTimestamps() {
        val clock = CaptionTiming()
        clock.partial("send tonight", 300)
        clock.partial("send tomorrow", 1_200)
        clock.partial("", 1_500)
        clock.commit(Turn(1, 0, 1_500, "send tomorrow morning", wordTimesMs = listOf(0, 350, 900)), 1_500)
        assertEquals(850L, clock.p95())
        assertEquals(3, clock.count)
        clock.commit(Turn(2, 2_000, 2_500, "send", wordTimesMs = listOf(2_000)), 3_000)
        assertEquals(1_000L, clock.p95())
        assertEquals(4, clock.count)
    }

    @Test fun missingAlignmentAndInvalidSamplesAreExcludedFromNearestRank() {
        val clock = CaptionTiming()
        clock.commit(Turn(1, 0, 900, "unknown"), 1_000)
        clock.commit(Turn(2, 900, 1_500, "early", wordTimesMs = listOf(1_100)), 1_000)
        assertEquals(-1L, clock.p95())
        for (i in 1L..20L) clock.commit(Turn(i, 0, 50, "जी", wordTimesMs = listOf(0L)), i)
        assertEquals(19L, clock.p95())
    }
}
