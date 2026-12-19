package dev.vision.meet

import dev.vision.meet.notes.SpokenObligations

/** An on-device evidence check, not a probability. Only fixed codes belong in diagnostics. */
internal object ReviewPolicy {
    enum class Check(val prompt: String) {
        OVERLAP("Voices overlap. What was agreed?"),
        QUANTITY("How many did the speaker mean?"),
        OWNER("Who took this on, if anyone, and by when?"),
        DATE("Is this the final due date?"),
        DECISION("Was this agreed or just suggested?"),
        SUMMARY("Does this match the discussion?"),
        DETAIL("What exactly needs to be done?"),
        ACTION("What task and deadline were agreed?")
    }

    fun check(fact: Fact, evidence: List<Turn>): Check? {
        if (evidence.any { it.overlap }) return Check.OVERLAP
        val speaker = fact.owner?.takeIf { it.startsWith("Speaker ") }?.removePrefix("Speaker ")
        if (speaker != null && evidence.none { it.speaker == speaker }) return Check.OWNER
        if (!fact.review) return null // A valid open action needs no invented owner.
        return when (fact.type) {
            FactType.POINT -> Check.SUMMARY
            FactType.DECISION -> Check.DECISION
            FactType.ACTION -> when {
                SpokenObligations.startsOrder(fact.text) &&
                    SpokenObligations.uncertainQuantity(evidence.joinToString(" ") { it.text }) -> Check.QUANTITY
                fact.text.trim().none { it.isWhitespace() } -> Check.DETAIL
                fact.owner.isNullOrBlank() -> Check.OWNER
                !fact.due.isNullOrBlank() -> Check.DATE
                else -> Check.ACTION
            }
        }
    }

    fun question(fact: Fact, evidence: List<Turn>): String =
        check(fact, evidence)?.prompt ?: "Does this match the recording?"

    /** One optional short clip. Never prompt for an arbitrary clip just to collect a rating. */
    fun suggest(detail: Detail): ReviewSuggestion? {
        if (detail.meeting.stage !in setOf(Stage.READY, Stage.PARTIAL)) return null
        val unresolved = detail.facts.filter {
            it.review && it.id !in detail.confirmedFactIds && it.id !in detail.skippedFactIds
        }
        val flagged = unresolved.flatMap { it.evidence }.toSet()
        val candidates = detail.turns.filter { turn ->
            val minimum = if (turn.overlap) 1L else 700L
            (turn.overlap || turn.text.isNotBlank()) && turn.endMs - turn.startMs in minimum..12_000L &&
                turn.id !in detail.feedback
        }
        val forNote = candidates.firstOrNull { it.id in flagged && it.overlap }
            ?: candidates.firstOrNull { it.id in flagged }
        if (forNote != null) {
            val fact = unresolved.first { forNote.id in it.evidence }
            val sources = detail.turns.filter { it.id in fact.evidence }
            return ReviewSuggestion(detail.meeting.id, forNote, question(fact, sources), fact.id)
        }
        // Skipping a note does not mean its source words were rated.
        val handled = detail.facts.filter {
            it.id in detail.skippedFactIds || it.id in detail.confirmedFactIds
        }.flatMapTo(mutableSetOf()) { it.evidence }
        val clips = candidates.filterNot { it.id in handled }
        val turn = clips.firstOrNull { it.audioOnlyOverlap }
            ?: clips.firstOrNull { it.overlap }
            ?: clips.firstOrNull { it.speaker == null }
            ?: return null
        val reason = when {
            turn.audioOnlyOverlap -> "Voices overlapped. Check this part of the recording."
            turn.overlap -> "Two voices may overlap."
            else -> "The speaker is unclear."
        }
        return ReviewSuggestion(detail.meeting.id, turn, reason)
    }

    /** A human confirmation is distinct from a correction, even when the review bit changed. */
    fun feedback(prior: Fact, current: Fact): List<String> = buildList {
        if (prior.owner != current.owner) add("OWNER_CORRECTED")
        if (prior.due != current.due) add("DATE_CORRECTED")
        if (prior.text != current.text) add("TEXT_CORRECTED")
        if (isEmpty()) add("FACT_CONFIRMED")
    }
}
