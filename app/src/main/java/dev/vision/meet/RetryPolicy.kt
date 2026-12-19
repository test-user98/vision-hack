package dev.vision.meet

/** A failed retry must never replace good evidence with an empty or half-delivered result. */
internal fun keepExistingResult(
    previous: Detail?, complete: Boolean, labelled: List<Turn>,
    facts: List<Fact>, hasWarning: Boolean
): Boolean {
    if (previous == null) return false
    if (!complete || labelled.isEmpty()) return true
    if (previous.facts.isNotEmpty() && (facts.isEmpty() || hasWarning)) return true
    // Review is a property of the proposed evidence, even if an adapter emitted no warning.
    if (previous.facts.any { !it.review } && facts.any { it.review }) return true
    return previous.turns.any { it.speaker != null } && labelled.none { it.speaker != null }
}

// Live ASR has already consumed most of the audio. A retry reads the entire file after Stop.
// Use the same real-time-plus-three-minutes ceiling as the replay harness for long recordings.
internal fun processingBudgetMs(live: Boolean, durationMs: Long): Long = when {
    live && durationMs <= 360_000L -> 58_000L
    live -> 300_000L
    else -> maxOf(300_000L, durationMs.coerceIn(0L, 31 * 60_000L) + 180_000L)
}
