package dev.vision.meet

/** A deliberate rollback after reconciling local corrections, distinct from an I/O failure. */
internal class RetainPreviousResult : IllegalStateException()

/** A failed retry must never replace good evidence with an empty or half-delivered result. */
internal fun keepExistingResult(
    previous: Detail?, complete: Boolean, labelled: List<Turn>,
    facts: List<Fact>, hasWarning: Boolean
): Boolean {
    if (previous == null) return false
    if (!complete || labelled.isEmpty()) return true
    // User-created actions are reconciled separately with their original source in RoomStore.
    val generated = previous.facts.filter { it.id >= 0 }
    if (generated.isNotEmpty() && (facts.isEmpty() || hasWarning)) return true
    // An otherwise successful summary-only retry must not discard every verified task.
    if (generated.any { prior -> !prior.review && facts.none { it.type == prior.type && !it.review } }) return true
    // Review is a property of the proposed evidence, even if an adapter emitted no warning.
    if (generated.any { !it.review } && facts.any { it.review }) return true
    return previous.turns.any { it.speaker != null } && labelled.none { it.speaker != null }
}

// Live ASR has already consumed most of the audio. A retry reads the entire file after Stop.
// Use the same real-time-plus-three-minutes ceiling as the replay harness for long recordings.
internal fun processingBudgetMs(live: Boolean, durationMs: Long): Long = when {
    live && durationMs <= 360_000L -> 58_000L
    live -> 300_000L
    else -> maxOf(300_000L, durationMs.coerceIn(0L, 31 * 60_000L) + 180_000L)
}

// These exact strings were stored by version one even on a successful run.
// Reclassify only evidence warnings. Preserve interruptions and operational errors.
internal fun Meeting.reviewState(): Meeting {
    if (stage != Stage.PARTIAL || message.isNullOrBlank()) return this
    val reason = message
        .replace("Some claims could not be verified.", "")
        .replace("No supported notes found. Review the transcript.", "")
        .replace("Kept the previous transcript and notes.", "")
        .trim().replace(Regex(" +"), " ")
    return if (reason.isEmpty()) copy(stage = Stage.READY, message = null)
    else copy(message = reason)
}

internal fun finishState(
    meeting: Meeting, previous: Detail?, keep: Boolean, complete: Boolean, warnings: Collection<String>,
): Meeting {
    if (keep && previous != null && complete && warnings.isEmpty()) {
        // An alternative that needs more review cannot make the saved result fail.
        return previous.meeting.reviewState()
    }
    val base = if (keep && previous != null) previous.meeting else meeting
    val reasons = warnings.toMutableList()
    if (keep) reasons += "Kept the previous transcript and notes."
    return base.copy(
        stage = if (complete && warnings.isEmpty()) Stage.READY else Stage.PARTIAL,
        durationMs = meeting.durationMs, message = reasons.joinToString(" ").ifBlank { null }
    )
}
