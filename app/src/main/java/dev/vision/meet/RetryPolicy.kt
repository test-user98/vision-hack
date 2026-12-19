package dev.vision.meet

/** A deliberate rollback after reconciling local corrections, distinct from an I/O failure. */
internal class RetainPreviousResult : IllegalStateException()

/** A complete speaker pass and a complete model reply are separate boundaries. */
internal class DeliveredNotes {
    private val pending = mutableListOf<Turn>()
    private val drafts = mutableListOf<Fact>()
    private var expected: Long? = null

    fun label(turn: Turn) { pending += turn }
    fun seal(count: Long) {
        expected = if (expected == null && pending.size.toLong() == count) count else -1L
    }
    fun draft(fact: Fact) { drafts += fact }

    fun finish(done: Boolean): Pair<List<Turn>, List<Fact>> {
        if (pending.isEmpty() || expected != pending.size.toLong() ||
            pending.any { it.startMs < 0 || it.endMs <= it.startMs || it.text.isBlank() && !it.audioOnlyOverlap } ||
            pending.distinctBy { it.id }.size != pending.size) return emptyList<Turn>() to emptyList()
        val labels = pending.toList()
        if (!done) return labels to emptyList()
        val spoken = labels.filterNot { it.audioOnlyOverlap }.mapTo(mutableSetOf()) { it.id }
        if (drafts.distinctBy { it.id }.size != drafts.size ||
            drafts.any { it.id < 0 || it.text.isBlank() || it.evidence.isEmpty() || !spoken.containsAll(it.evidence) })
            return labels to emptyList()
        return labels to drafts.toList()
    }
}

/** A new task needing a check is additive when the previous result had no tasks at all. */
internal fun losesVerifiedCoverage(previous: List<Fact>, fresh: List<Fact>): Boolean {
    val verified = previous.filterNot { it.review }
    if (verified.isEmpty()) return false
    val hasTasks = previous.any { it.type == FactType.ACTION }
    if (fresh.any { it.review && (it.type != FactType.ACTION || hasTasks) }) return true
    return FactType.entries.any { type ->
        fresh.count { it.type == type && !it.review } < verified.count { it.type == type }
    }
}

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
    if (losesVerifiedCoverage(generated, facts)) return true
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
        stage = when {
            keep && previous?.meeting?.stage == Stage.INTERRUPTED -> Stage.INTERRUPTED
            complete && warnings.isEmpty() -> Stage.READY
            else -> Stage.PARTIAL
        },
        durationMs = meeting.durationMs, message = reasons.joinToString(" ").ifBlank { null }
    )
}
