package dev.vision.meet

/** A failed retry must never replace good evidence with an empty or half-delivered result. */
internal fun keepExistingResult(
    previous: Detail?, complete: Boolean, labelled: List<Turn>,
    facts: List<Fact>, hasWarning: Boolean
): Boolean {
    if (previous == null) return false
    if (!complete || labelled.isEmpty()) return true
    if (previous.facts.isNotEmpty() && (facts.isEmpty() || hasWarning)) return true
    return previous.turns.any { it.speaker != null } && labelled.none { it.speaker != null }
}
