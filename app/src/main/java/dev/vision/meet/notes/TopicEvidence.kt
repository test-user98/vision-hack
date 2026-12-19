package dev.vision.meet.notes

import dev.vision.meet.Hinglish
import dev.vision.meet.Turn

/** Require a short, coherent passage for a summary. A pile of matching words across rows
 * cannot tell us who did what, or which noun a cost or other modifier belongs to. */
internal object TopicEvidence {
    private val unfinished = Regex("""(?:…|\.{2,}|[,;:/&–—-])$""")
    val hanging = setOf(
        "a", "an", "the", "of", "in", "on", "by", "for", "from", "to", "and", "or", "but", "with",
        "is", "are", "was", "were", "be", "will", "would", "could", "should", "that", "because",
    )
    private val clause = Regex(
        """(?<!\d)\.|\.(?!\d)|[,;:!?।\n]|\b(?:but|whereas|while|however|instead|although|lekin)\b|लेकिन""",
        RegexOption.IGNORE_CASE,
    )
    private val token = Regex("""[\p{L}\p{M}]+|[0-9]+(?:\.[0-9]+)?""")
    private val quantity = Regex(
        """(?<![\p{L}\p{N}])(?:(?:from|to|at|by|over|under|above|below|roughly|about|at least|at most)\s+)?""" +
            """[₹$€£+-]?\d+(?:[.,]\d+)*%?""", RegexOption.IGNORE_CASE,
    )
    // Ignore grammar and neutral summary framing. Retain predicates, qualifiers, names,
    // dates and numbers. Polarity, conditional speech and assignments are checked separately.
    private val framing = setOf(
        "the", "a", "an", "for", "on", "in", "of", "to", "by", "from", "about", "with",
        "we", "our", "they", "their", "its", "it", "is", "are", "was", "were", "be", "been",
        "has", "had", "have", "did", "do", "not", "no", "never", "this", "that",
        "team", "meeting", "discussion", "discussed", "covered", "regarding", "topic",
    )
    private val weak = setOf("cost", "price", "project", "item", "issue", "matter", "thing", "detail",
        "update", "plan", "idea", "and", "or", "discuss", "review")

    private fun terms(line: String) = token.findAll(line.lowercase()).map { it.value }
        .filterNot { it in framing }
        .map {
            if (it.length >= 5 && it.endsWith('s') && !it.endsWith("ss") &&
                !it.endsWith("us") && !it.endsWith("is")) it.dropLast(1) else it
        }.toList()

    fun complete(text: String?): Boolean {
        if (text == null || text.length !in 5..240 || unfinished.containsMatchIn(text.trimEnd()) ||
            text.any { it in '\u0900'..'\u097f' }) return false
        val words = token.findAll(text.lowercase()).map { it.value }.toList()
        return words.size >= 2 && words.last() !in hanging
    }

    fun matches(text: String, source: List<Turn>, samePolarity: (String) -> Boolean): Boolean {
        if (!complete(text)) return false
        val claim = terms(text)
        if (claim.distinct().size < 2 || claim.none { it !in weak && it.any(Char::isLetter) }) return false
        // A short passive can put the object before the verb. Keep the remaining predicate intact.
        val active = if (claim.size >= 3 && claim[1].endsWith("ed"))
            listOf(claim[1], claim[0]) + claim.drop(2) else null
        val amounts = quantity.findAll(text.lowercase()).map { it.value }.toList()
        var supported = false
        for (turn in source) {
            for (passage in clause.splitToSequence(Hinglish.display(turn.text))) {
                val heard = terms(passage)
                if (!contains(heard, claim) && (active == null || !contains(heard, active))) continue
                if (!samePolarity(passage)) return false
                if (amounts.isNotEmpty() &&
                    quantity.findAll(passage.lowercase()).map { it.value }.toList() != amounts) continue
                supported = true
            }
        }
        return supported
    }

    // A two-word subject has to occur together. Longer summaries can leave out
    // short descriptions, but cannot skip a conjunction or assemble separate claims.
    private fun contains(heard: List<String>, claim: List<String>): Boolean = heard.indices.any { start ->
        if (heard[start] != claim.first()) return@any false
        var i = start
        claim.indices.all { k ->
            val limit = i + if (k > 0 && claim.size > 2) 2 else 0
            while (i < heard.size && i < limit && heard[i] != claim[k] &&
                heard[i] != "and" && heard[i] != "or") i++
            i < heard.size && heard[i++] == claim[k]
        }
    }
}
