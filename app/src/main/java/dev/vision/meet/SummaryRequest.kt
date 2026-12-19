package dev.vision.meet

import dev.vision.meet.notes.Grounding

/** A temporary reading of saved speech. Speaker aliases, existing notes and audio stay out. */
internal fun Detail.summaryTurns(): List<Turn> = SummaryEvidence(turns, feedback).readings

/** Recheck against exactly what the user can read, keeping the original IDs for playback. */
internal class SummaryEvidence(turns: List<Turn>, feedback: Map<Long, TranscriptFeedback>) {
    // Keep omitted rows as empty boundaries only for validation. Without them an apparent
    // continuation could cross a disputed passage or an interruption with no recognised words.
    private val timeline by lazy(LazyThreadSafetyMode.NONE) {
        val ids = mutableSetOf<Long>()
        turns.sortedBy(Turn::startMs).map { turn ->
            if (!ids.add(turn.id)) return@lazy emptyList()
            val rating = feedback[turn.id]
            val text = when {
                turn.id <= 0 || turn.startMs < 0 || turn.endMs <= turn.startMs || turn.text.isBlank() -> ""
                rating?.vote == TranscriptVote.DOWN -> ""
                rating?.vote == TranscriptVote.CORRECTED ->
                    rating.correction?.takeIf { it.length <= 2_000 }?.trim().orEmpty()
                rating?.correction != null -> ""
                else -> turn.text
            }
            turn.copy(text = text, wordTimesMs = emptyList())
        }
    }

    // Nonempty overlapping speech can still withdraw an earlier idea, but cannot support a point.
    val readings by lazy(LazyThreadSafetyMode.NONE) {
        timeline.filter { it.text.isNotBlank() && !it.overlap }
    }
    private val byId by lazy(LazyThreadSafetyMode.NONE) { readings.associateBy(Turn::id) }

    fun supports(point: Fact): Boolean {
        if (point.type != FactType.POINT || point.review || point.owner != null || point.due != null ||
            point.evidence.size !in 1..3 || point.evidence.distinct().size != point.evidence.size) return false
        val sources = point.evidence.map { byId[it] ?: return false }
        return Grounding.supportsTopic(point.text, sources, timeline)
    }
}
