package dev.vision.meet

/** When the model produced no topic, summarise the supported outcomes already on screen.
 * This view is rebuilt from the linked facts after every edit, rejection and correction. */
internal fun Detail.outcomeSummary(): String? {
    if (facts.any { it.type == FactType.POINT }) return null
    val ids = turns.mapTo(hashSetOf()) { it.id }
    val supported = facts.filter {
        !it.review && it.evidence.isNotEmpty() && it.evidence.all(ids::contains) && it.text.isNotBlank()
    }
    val decisions = supported.filter { it.type == FactType.DECISION }
    val tasks = supported.filter { it.type == FactType.ACTION }
    fun phrases(items: List<Fact>) = items.map { it.text.trim().trimEnd('.', '।') }
        .distinct().take(3).joinToString(", ")
    return buildList {
        if (decisions.isNotEmpty()) add("Agreed — " + phrases(decisions) + ".")
        if (tasks.isNotEmpty()) add("Next steps — " + phrases(tasks) + ".")
    }.joinToString(" ").ifEmpty { null }
}
