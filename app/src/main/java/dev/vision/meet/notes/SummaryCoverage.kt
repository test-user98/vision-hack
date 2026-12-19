package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.Turn
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray

/** Check against the complete meeting, including withdrawals outside the model's current window. */
internal class SummaryCoverage(turns: List<Turn>) {
    companion object {
        const val BUDGET = 2_200
        fun weight(section: String) = 14 + section.length / 3 + section.count { it.code > 127 }
    }

    private val timeline = turns.sortedBy { it.startMs }
    private val offsets = timeline.indices.associateBy { timeline[it].id }
    private val ordered = timeline.filter { it.text.isNotBlank() }
    private val positions = ordered.indices.associateBy { ordered[it].id }
    private val withdrawals = ordered.indices.filter { Grounding.withdrawn(ordered[it].text) }
    private val points = mutableListOf<Fact>()
    private val windows = mutableListOf<List<Turn>>()
    private var hasGap = false

    private val token = Regex("[a-z]+|[0-9]+")
    private val filler = TopicEvidence.hanging + setOf("team", "discussion", "discussed", "covered", "meeting", "we")
    private val revision = Regex("""^\s*(?:actually|correction|instead|no|sorry|i meant|make (?:it|that)|नहीं|नही|nahin?)\b""",
        RegexOption.IGNORE_CASE)
    private val corrections = ordered.indices.filter { revision.containsMatchIn(ordered[it].text) }
    private val rise = Regex("""\b(?:rose|rise[sn]?|rising|grew|went up|higher|increas(?:e[sd]?|ing)|rais(?:e[sd]?|ing))\b""")
    private val fall = Regex("""\b(?:fell|falls?|falling|dropped|went down|lower|decreas(?:e[sd]?|ing)|reduc(?:e[sd]?|ing))\b""")
    private val amount = Regex("""\d+(?:[.,]\d+)*%?""")
    private val numberReply = Regex(
        """(?:by |to |at )?[₹£$€]?\d+(?:[.,:]\d+)*(?:%| percent|\s*[ap]\.?m\.?)?(?: instead)?[.!।]*""",
        RegexOption.IGNORE_CASE)
    private val qualifier = Regex(
        """^(?:if|unless|provided|subject to|only if|not|never|agar|nahin?|नहीं|अगर)\b""", RegexOption.IGNORE_CASE)
    private val pronoun = Regex("""^(?:it|they|that|this|these|those)\b""")
    private val denial = Regex("""\b(?:never|not|no longer|nahin?|nhi|नहीं|नही)\b|n['’]t\b""")
    private val dispute = Regex(
        """(?:(?:but|actually|no)[, ]+){0,2}(?:it|this|that)(?: is|['’]s) (?:incorrect|wrong|false|not correct|not true)[.!।]*""",
        RegexOption.IGNORE_CASE)

    private fun terms(text: String) =
        token.findAll(text.lowercase()).map { it.value }.filterNot { it in filler }.toSet()

    // A real quotation can still be obsolete. Do not repeat a superseded claim or invent
    // its replacement. The corrected row needs independent evidence before it can be cited.
    private fun corrected(text: String, reply: String, adjacent: Boolean): Boolean {
        val claim = text.lowercase()
        val later = reply.lowercase()
        val opposite = (rise.containsMatchIn(claim) && fall.containsMatchIn(later)) ||
            (fall.containsMatchIn(claim) && rise.containsMatchIn(later))
        val revised = adjacent && revision.containsMatchIn(later)
        val refersBack = revised && pronoun.containsMatchIn(later.replaceFirst(revision, "").trimStart(' ', ','))
        if (refersBack && denial.containsMatchIn(claim) != denial.containsMatchIn(later)) return true
        val before = amount.findAll(claim).map { it.value }.toList()
        val after = amount.findAll(later).map { it.value }.toList()
        if (!opposite && (before.isEmpty() || after.isEmpty() || before == after)) return false
        val shared = terms(claim).intersect(terms(later)).filter { it.first().isLetter() }
        return shared.size >= 2 || refersBack || (revised && shared.isNotEmpty())
    }

    // Unlike editable actions, points have no "replaces" handle in later prompts. Check the
    // complete timeline on both passes, even when the boundary splits a correction from its source.
    fun supported(point: Fact, cited: List<Turn>): Boolean {
        val source = cited.filter { it.id in point.evidence }
        if (source.isEmpty() || source.any { it.id !in positions }) return false
        val start = positions.getValue(source.first().id)
        val prior = ordered.getOrNull(start - 1)
        if (prior != null && source.first().startMs - prior.endMs in 0L..1_200L &&
            Grounding.qualifiesNext(prior.text)) return false
        // Adjacent prompt rows can be separated by an audio-only overlap or a skipped passage.
        val offset = offsets.getValue(source.first().id)
        if (source.indices.any { offsets[source[it].id] != offset + it }) return false
        val end = start + source.lastIndex
        if (withdrawals.any { i ->
                i >= start && Grounding.withdrawsClaim(ordered[i].text, point.text, immediate = i == end + 1)
            }) return false
        val next = ordered.getOrNull(end + 1)
        val replies = mutableListOf<Turn>()
        if (next != null) replies += next
        if (next != null && next.startMs - ordered[end].endMs in 0L..8_000L) {
            val line = next.text.trim()
            if (dispute.matches(line)) return false
            if (ordered[end].text.trimEnd().lastOrNull() !in setOf('.', '?', '!', '।') &&
                qualifier.containsMatchIn(line)) return false
            if (revision.containsMatchIn(line)) {
                val rest = line.replaceFirst(revision, "").trim(' ', ',', '.', '!', '।')
                val replacement = if (rest.isNotEmpty()) rest else ordered.getOrNull(end + 2)
                    ?.takeIf { it.startMs - next.endMs in 0L..1_200L }
                    ?.text?.trim()
                if (replacement != null) {
                    if (amount.containsMatchIn(point.text) && numberReply.matches(replacement)) return false
                    if (rest.isEmpty()) replies += next.copy(text = "Correction $replacement")
                }
            }
        }
        if (replies.any { corrected(point.text, it.text, adjacent = true) } ||
            corrections.any { i -> i > end + 1 && corrected(point.text, ordered[i].text, adjacent = false) })
            return false
        return Grounding.consistentPoint(point.text, source, replies)
    }

    private fun third(point: Fact) = positions.getValue(point.evidence.first()) * 3 / ordered.size

    fun accept(point: Fact, facts: MutableList<Fact>): Boolean {
        val words = terms(point.text)
        val duplicate = points.firstOrNull {
            val prior = terms(it.text)
            prior == words || (prior.intersect(words).size * 5 >= maxOf(prior.size, words.size) * 4 &&
                prior.filter { it.first().isDigit() }.toSet() == words.filter { it.first().isDigit() }.toSet())
        }
        // Prefer confirmed evidence. Three early topics must not crowd out the middle and end.
        if (duplicate != null || points.size >= 3) {
            if (point.review || duplicate?.review == false) return false
            val replace = duplicate ?: points.lastOrNull { it.review } ?: run {
                val counts = points.groupingBy(::third).eachCount()
                if (third(point) in counts) return false
                points.last { counts.getValue(third(it)) > 1 }
            }
            points.remove(replace)
            facts.remove(replace)
        }
        points += point
        return true
    }

    fun consider(batch: List<Turn>, facts: List<Fact>, fragment: Boolean) {
        if (points.size >= 3) return
        windows += batch
        // Don't charge another decode for a short agenda already covered by its tasks and decisions.
        // Keep the whole window so later retractions are visible and citations never shift.
        val cited = facts.flatMapTo(mutableSetOf()) { it.evidence }
        val missing = batch.filter { it.id !in cited && it.text.length >= 20 && !Grounding.withdrawn(it.text) }
        val size = missing.sumOf { it.text.length }
        if (fragment || size >= 300 || (size >= 120 && missing.size >= 2)) hasGap = true
    }

    fun retryBatch(): List<Turn>? {
        if (points.size >= 3 || windows.isEmpty() || (points.isNotEmpty() && !hasGap)) return null
        if (windows.size == 1) return windows.single()
        // Every row has already had a first pass. Keep stop latency bounded to one extra call.
        // Allocate it across windows instead of retrying only the longest part of a long meeting.
        val cited = points.flatMapTo(mutableSetOf()) { it.evidence }
        val choices = windows.map { batch ->
            batch.sortedBy { it.id in cited || it.overlap || it.text.length < 15 }
        }
        var remaining = BUDGET
        val selected = mutableListOf<Turn>()
        for (i in 0 until choices.maxOf { it.size }) for (batch in choices) {
            val turn = batch.getOrNull(i) ?: continue
            val cost = weight(turn.text)
            if (cost <= remaining) {
                selected += turn
                remaining -= cost
            }
        }
        return selected.sortedBy { it.startMs }
    }

    fun instructions() = buildString {
        appendLine("Maximum " + (3 - points.size) + " new points.")
        if (points.isNotEmpty()) appendLine("Covered topics (data): " + buildJsonArray { points.forEach { add(it.text) } })
    }
}
