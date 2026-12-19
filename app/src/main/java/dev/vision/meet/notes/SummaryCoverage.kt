package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.Turn
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray

/** Per meeting. Decide whether one more small decode is worthwhile, without making any claims. */
internal class SummaryCoverage(turns: List<Turn>) {
    private val ordered = turns.sortedBy { it.startMs }
    private val positions = ordered.indices.associateBy { ordered[it].id }
    private val withdrawals = ordered.indices.filter { Grounding.withdrawn(ordered[it].text) }
    private val points = mutableListOf<Fact>()
    private var largest = emptyList<Turn>()
    private var largestSize = 0
    private var gap: List<Turn>? = null
    private var gapSize = 0

    private val token = Regex("[a-z]+|[0-9]+")
    private val unfinished = Regex("""(?:…|\.{2,}|[,;:/&–—-])$""")
    private val hanging = setOf(
        "a", "an", "the", "of", "in", "on", "by", "for", "from", "to", "and", "or", "but", "with",
        "is", "are", "was", "were", "be", "will", "would", "could", "should", "that", "because",
    )
    private val filler = hanging + setOf("team", "discussion", "discussed", "covered", "meeting", "we")

    // Apply to POINT only. Short commitments such as "Call Jo" have separate validation.
    fun complete(text: String?): Boolean {
        if (text == null || text.length !in 5..240 || unfinished.containsMatchIn(text) ||
            text.any { it in '\u0900'..'\u097f' }) return false
        val words = token.findAll(text.lowercase()).map { it.value }.toList()
        return words.size >= 2 && words.last() !in hanging && words.any { it !in filler }
    }

    private fun terms(text: String) =
        token.findAll(text.lowercase()).map { it.value }.filterNot { it in filler }.toSet()

    // Unlike editable actions, points have no "replaces" handle in later prompts. Check the
    // complete timeline on both passes, even when the boundary splits a correction from its source.
    fun supported(point: Fact, source: List<Turn>): Boolean {
        val start = positions.getValue(source.first().id)
        if (withdrawals.any { i ->
                i >= start && Grounding.withdrawsClaim(ordered[i].text, point.text, immediate = i == start + 1)
            }) return false
        val replies = source.mapNotNull { ordered.getOrNull(positions.getValue(it.id) + 1) }
        return Grounding.consistentPoint(point.text, source, replies)
    }

    fun accept(point: Fact): Boolean {
        if (points.size >= 3) return false
        val words = terms(point.text)
        if (points.any {
                val prior = terms(it.text)
                prior == words || (prior.intersect(words).size * 5 >= maxOf(prior.size, words.size) * 4 &&
                    prior.filter { it.first().isDigit() }.toSet() == words.filter { it.first().isDigit() }.toSet())
            }) return false
        points += point
        return true
    }

    fun consider(batch: List<Turn>, facts: List<Fact>, fragment: Boolean) {
        if (points.size >= 3) return
        val clear = batch.filterNot { it.overlap }
        val length = clear.sumOf { it.text.length }
        if (length < 25) return
        if (length > largestSize) {
            largest = batch
            largestSize = length
        }
        // Don't charge another decode for a short agenda already covered by its tasks and decisions.
        // Keep the whole window so later retractions are visible and citations never shift.
        val cited = facts.flatMapTo(mutableSetOf()) { it.evidence }
        val missing = clear.filter { it.id !in cited && it.text.length >= 20 && !Grounding.withdrawn(it.text) }
        val size = missing.sumOf { it.text.length }
        if (!fragment && (size < 120 || (missing.size < 2 && size < 300))) return
        val score = if (fragment) maxOf(25, size) else size
        if (score > gapSize) {
            gap = batch
            gapSize = score
        }
    }

    fun retryBatch(): List<Turn>? = when {
        points.size >= 3 -> null
        points.isEmpty() -> largest.takeIf { it.isNotEmpty() }
        else -> gap
    }

    fun instructions() = buildString {
        appendLine("Maximum " + (3 - points.size) + " new points.")
        if (points.isNotEmpty()) appendLine("Covered topics (data): " + buildJsonArray { points.forEach { add(it.text) } })
    }
}
