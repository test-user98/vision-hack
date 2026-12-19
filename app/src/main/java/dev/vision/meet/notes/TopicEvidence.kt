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
        "is", "are", "was", "were", "be", "been",
        "has", "had", "have", "did", "do", "not", "no", "never", "this", "that",
        "meeting", "discussion", "discussed", "covered", "regarding", "topic",
    )
    private val weak = setOf("cost", "price", "project", "item", "issue", "matter", "thing", "detail",
        "update", "plan", "idea", "and", "or", "discuss", "review", "team",
        "we", "our", "they", "their", "its", "it", "i", "he", "she", "you")
    private val topicLead = Regex(
        """^(?:(?:the )?(?:meeting|conversation|discussion|team|group|participants)|we) """ +
            """(?:focused on|cent(?:re|er)d (?:on|around)|revolved around|talked about|looked at|discussed|covered) +""",
        RegexOption.IGNORE_CASE,
    )
    // Recognition frequently places a hesitation (and a pair of commas) inside a noun phrase.
    // Keep every polarity, speaker and conditional cue. Only the matching view is normalised.
    private val hesitation = Regex(
        """(?:,\s*)?(?<![\p{L}\p{M}])(?:you know|i mean|basically|um+|uh+|matlab|मतलब)(?![\p{L}\p{M}])(?:\s*,)?""",
        RegexOption.IGNORE_CASE,
    )
    private val trend = Regex(
        """\b(costs?|fees?|prices?|sales|revenue|orders?|latency|retention|conversions?|usage|errors?|demand)""" +
            """(\s+(?:(?:never|not|nahi+n?|nhi|नहीं)\s+)?)(went up|rose|went down|fell)\b""")

    private fun reading(text: String) = Hinglish.display(text).replace(hesitation, " ")
    // Only accept these past-tense synonyms directly after a metric. Preserve names and dates.
    private fun normal(line: String) = trend.replace(line.lowercase()) { match ->
        val (metric, qualifier, movement) = match.destructured
        metric + qualifier + if (movement == "rose" || movement == "went up") "increased" else "decreased"
    }

    private val solo = Regex("[A-Z]|[1-9][0-9]*")
    // Removing one of these qualifiers can turn a setback or delay into a positive outcome.
    private val qualification = Regex(
        """\b(?:fail(?:ed|s|ing)? to|unable to|yet to|refused to|declined to|did not manage to|""" +
            """postpon(?:e[ds]?|ing)|delay(?:ed|s|ing)?|defer(?:red|s|ring)?|hold off|put off|on hold)\b""",
        RegexOption.IGNORE_CASE)

    private fun terms(line: String) = token.findAll(normal(line)).map { it.value }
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
        val claim = terms(text.replaceFirst(topicLead, ""))
        if (claim.distinct().size < 2 || claim.none { it !in weak && it.any(Char::isLetter) }) return false
        // A short passive can put the object before the verb. Keep the remaining predicate intact.
        val active = if (claim.size >= 3 && claim[1].endsWith("ed"))
            listOf(claim[1], claim[0]) + claim.drop(2) else null
        val amounts = quantity.findAll(text.lowercase()).map { it.value }.toList()
        if (source.size > 1) {
            // One unfinished sentence can span several recognition turns. Require one contiguous
            // phrase crossing every cited boundary, never a union of matching words or figures.
            val speaker = source.first().speaker
            if (source.size > 3 || !solo.matches(speaker.orEmpty()) || amounts.isNotEmpty() ||
                source.any { it.speaker != speaker || it.overlap || it.text.isBlank() } ||
                source.zipWithNext().any { (a, b) -> b.startMs - a.endMs !in 0L..1_200L }) return false
            val pieces = source.mapIndexed { i, turn ->
                val parts = clause.split(reading(turn.text.trim()))
                when (i) {
                    0 -> parts.last()
                    source.lastIndex -> parts.first()
                    else -> parts.singleOrNull() ?: return false
                }
            }
            val passage = pieces.joinToString(" ")
            if (pieces.any { it.isBlank() } || !samePolarity(passage) ||
                qualification.containsMatchIn(passage) != qualification.containsMatchIn(text)) return false
            val tokens = pieces.map(::terms)
            if (tokens.any { it.isEmpty() }) return false
            // Keep the metric and its direction together when the recogniser splits them.
            // A final two-word movement can become one token. Measure the boundary on
            // the same normalised prefix and require a match across it.
            val heard = terms(passage)
            val last = terms(pieces.dropLast(1).joinToString(" ")).size
            return tokens.first().indices.any { start ->
                val end = start + claim.size
                end > last && end <= heard.size && heard.subList(start, end) == claim
            }
        }
        var supported = false
        for (turn in source) {
            for (passage in clause.splitToSequence(reading(turn.text))) {
                val heard = terms(passage)
                if (!contains(heard, claim) && (active == null || !contains(heard, active))) continue
                if (!samePolarity(passage) || qualification.containsMatchIn(passage) != qualification.containsMatchIn(text)) return false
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
