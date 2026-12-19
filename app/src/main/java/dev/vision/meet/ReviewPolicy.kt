package dev.vision.meet

/** An on-device evidence check, not a probability. Only fixed codes belong in diagnostics. */
internal object ReviewPolicy {
    enum class Check(val prompt: String) {
        OVERLAP("Voices overlap. What was agreed?"),
        OWNER("Who took this on, if anyone, and by when?"),
        DATE("Is this the final due date?"),
        DECISION("Was this agreed or just suggested?"),
        SUMMARY("Does this match the discussion?"),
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
        val flagged = detail.facts.filter { it.review }.flatMap { it.evidence }.toSet()
        val candidates = detail.turns.filter { turn ->
            turn.text.isNotBlank() && turn.endMs - turn.startMs in 700L..12_000L &&
                turn.id !in detail.feedback
        }
        val turn = candidates.firstOrNull { it.id in flagged && it.overlap }
            ?: candidates.firstOrNull { it.id in flagged }
            ?: candidates.firstOrNull { it.overlap }
            ?: candidates.firstOrNull { it.speaker == null }
            ?: return null
        val reason = when {
            turn.overlap -> "Two voices may overlap."
            turn.id in flagged -> "A note needs checking."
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
