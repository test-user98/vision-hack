package dev.vision.meet

/**
 * Replay-only estimate from the recogniser's word clock to its stable callback.
 * It excludes rendering. A revision resets first appearance for the changed suffix.
 * Skip turns with no reliable word alignment rather than guess or divide by zero.
 */
internal class CaptionTiming {
    private val words = Regex("""\S+""")
    private val seen = mutableListOf<Pair<String, Long>>()
    private val delays = mutableListOf<Long>()
    val count get() = delays.size

    fun partial(text: String, elapsed: Long) {
        if (text.isBlank()) return // Decoder clears the draft just before committing the turn.
        val current = words.findAll(text).map { it.value }.toList()
        var common = 0
        while (common < minOf(current.size, seen.size) && current[common] == seen[common].first) common++
        seen.subList(common, seen.size).clear()
        for (i in common until current.size) seen.add(current[i] to elapsed)
    }

    fun commit(turn: Turn, elapsed: Long) {
        partial(turn.text, elapsed)
        if (turn.wordTimesMs.size == seen.size) {
            turn.wordTimesMs.forEachIndexed { index, time ->
                val delay = seen[index].second - time
                if (delay >= 0) delays.add(delay)
            }
        }
        seen.clear()
    }

    fun p95(): Long = if (count == 0) -1L else delays.sorted()[(95 * count - 1) / 100]
}
