package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Hinglish
import dev.vision.meet.Turn

/** A short-lived reading for extraction. Never replace a caption, its times or its speaker. */
internal object CaptionContext {
    private val voice = Regex("[A-Z]|[1-9][0-9]*")
    private val cue = Regex("""\b(?:i|we)(?: (?:need to|have to|will|shall)|['’]ll)\b""", RegexOption.IGNORE_CASE)
    private val partialCue = Regex("""\b(?:i|we)(?: need| have)?$""", RegexOption.IGNORE_CASE)
    private val danglingCue = Regex(""" (?:and )?(?:i|we)(?: (?:need|have)(?: to)?| will|['’]ll)?$""", RegexOption.IGNORE_CASE)
    private val lead = Regex("""(?:today|tomorrow|tonight|(?:this|that|the|our) [a-z]+(?: [a-z]+){0,2})""",
        RegexOption.IGNORE_CASE)
    private val deadline = Regex(
        """(?:by |on )?(?:(?:next )?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)|today|tomorrow|tonight|""" +
            """(?:\d{1,2}(?::\d\d)?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)(?:\s*[ap]\.?\s*m\.?)?)""",
        RegexOption.IGNORE_CASE)
    private val unfinished = Regex("""\b(?:a|an|the|our|my|with|for|to|by|on|by next|on next)$""", RegexOption.IGNORE_CASE)
    private val correction = Regex("""(?:(?:no|actually|correction|instead)(?: make (?:that|it))?|make (?:it|that)|change (?:it|that) to)(?: by| on)?$""",
        RegexOption.IGNORE_CASE)
    private val tentative = Regex("""^(?:if|unless|only if|provided|subject to|maybe|suppose|for example|not|never|don't|do not|agar|nahi|नहीं|अगर)\b""",
        RegexOption.IGNORE_CASE)
    private val danglingPremise = Regex(
        """\b(?:said|says|told me|wrote|asked|whether|(?:don['’]t|do not) (?:think|believe|want)|""" +
            """should we|can we|could we|never|not|maybe|or)(?: that)?[, :]*$""", RegexOption.IGNORE_CASE)
    private val trailingCondition = Regex(
        """^(?:(?:by|on|today|tomorrow|tonight)\b.{0,36} )?(?:or|if|unless|provided|only if|agar|ya)\b""",
        RegexOption.IGNORE_CASE)
    private val sentence = setOf('.', '!', '?', '।')

    private fun adjacent(a: Turn, b: Turn): Boolean =
        a.speaker == b.speaker && voice.matches(a.speaker.orEmpty()) &&
            !a.overlap && !b.overlap && a.text.isNotBlank() && b.text.isNotBlank() &&
            b.startMs - a.endMs in 0L..1_200L

    private fun continuation(a: Turn, b: Turn): Turn? {
        if (!adjacent(a, b) || a.text.length + b.text.length > 479) return null
        val left = a.text.trimEnd().trimEnd(',').trimEnd()
        val right = b.text.trimStart()
        if (left.lastOrNull() in sentence || left.isEmpty()) return null
        val tail = right.trimEnd().trimEnd('.', '!', '।')
        val marker = cue.findAll(left).lastOrNull()
        val rest = marker?.let { left.substring(it.range.last + 1).trim() }
        val verb = rest?.trimEnd('-', '‐')
        // Only fuse fragments into a known verb in its grammatical position. Never complete
        // arbitrary names, numbers, objects or calendar words by guessing the missing letters.
        val fuse = verb != null && verb.isNotEmpty() && !ExplicitCommitments.taskVerb(verb) &&
            ExplicitCommitments.taskVerb(verb + right.takeWhile(Char::isLetter))
        val allowed = when {
            correction.matches(left) -> SpokenObligations.correction("$left $right") != null
            lead.matches(left) -> cue.containsMatchIn(right) || partialCue.containsMatchIn(right)
            partialCue.containsMatchIn(left) -> right.startsWith("to ", true) ||
                right.startsWith("need", true) || right.startsWith("have", true) || right.startsWith("will ", true)
            // The joined text must still pass the full timed instruction parser.
            rest == null -> SpokenObligations.startsOrder(left) &&
                (left.endsWith(" by", true) || left.contains(" by ", true) ||
                    right.startsWith("by ", true) || tail.equals("by", true))
            cue.find(right)?.range?.first == 0 -> false
            fuse || rest.isEmpty() || ExplicitCommitments.taskVerb(rest) -> true
            unfinished.containsMatchIn(rest) || right.startsWith("with ", true) -> true
            else -> deadline.matches(tail) || tail.equals("by", true) ||
                (rest.contains(" by ", true) && tail.matches(Regex("""(?i)[ap]\.?\s*m""")))
        }
        if (!allowed) return null
        val text = if (fuse) left.trimEnd('-', '‐') + right else "$left $right"
        return a.copy(text = text, endMs = b.endMs, wordTimesMs = emptyList())
    }

    private data class Reading(val turn: Turn, val parts: List<Turn>) {
        // A completed first task on the same line as the beginning of a second task
        // still needs only its own source, and vice versa.
        fun evidence(fact: Fact): List<Long> {
            if (parts.size > 1 && fact.type == FactType.ACTION) {
                for (size in 1 until parts.size) window@ for (window in parts.windowed(size)) {
                    var candidate = window.first()
                    for (next in window.drop(1)) candidate = continuation(candidate, next) ?: continue@window
                    // The boundary caption may also contain the start/end of the other task.
                    val text = candidate.text.replace(danglingCue, "")
                    val start = if (window.first() == parts.first()) 0 else cue.find(text)?.range?.first ?: 0
                    if (SpokenObligations.inTurn(candidate.copy(text = text.substring(start))).any {
                            it.text == fact.text && it.due == fact.due && it.owner == fact.owner
                        }) return window.map(Turn::id)
                }
            }
            return parts.map(Turn::id)
        }
    }

    // An encoder may break a caption in the middle of an object or clock. Look
    // beyond the regular syntax-based join only for a fully verified timed statement.
    private fun timedContinuation(turns: List<Turn>, start: Int, prior: Reading): Reading {
        val first = turns[start]
        if (first.speaker == null || first.overlap || first.text.isBlank()) return prior
        var joined = first
        for (i in start + 1 until minOf(start + 4, turns.size)) {
            val next = turns[i]
            if (!adjacent(joined, next) || joined.text.length + next.text.length > 479 ||
                joined.text.trimEnd().lastOrNull() in sentence) break
            joined = continuation(joined, next) ?: joined.copy(
                text = joined.text + " " + next.text.trim(), endMs = next.endMs, wordTimesMs = emptyList())
            if (i - start + 1 <= prior.parts.size) continue
            val rendered = Hinglish.forNotes(joined)
            val parsed = SpokenObligations.inTurn(rendered).ifEmpty {
                if (rendered.text.substringBefore(' ').lowercase() in setOf("main", "mai", "मैं"))
                    ExplicitCommitments.supplement(listOf(rendered), emptyList())
                else emptyList()
            }
            if (parsed.isEmpty() || parsed.any { it.due == null }) continue
            val left = SpokenObligations.inTurn(prior.turn)
            if (left.size >= parsed.size && left.all { it.due != null }) break
            if (left.isEmpty() && SpokenObligations.inTurn(next).any { it.due != null } &&
                parsed.all { it.owner == null }) break
            return Reading(rendered, turns.subList(start, i + 1))
        }
        return prior
    }

    private fun reading(turns: List<Turn>, start: Int): Reading {
        var joined = turns[start]
        var best = Reading(joined, listOf(joined))
        for (i in start + 1 until minOf(start + 3, turns.size)) {
            joined = continuation(joined, turns[i]) ?: break
            // A syntactically plausible join alone cannot authorise an action.
            if (SpokenObligations.correction(joined.text) != null ||
                ExplicitCommitments.supplement(listOf(joined), emptyList()).any { it.type == FactType.ACTION }) {
                best = Reading(joined, turns.subList(start, i + 1))
            }
        }
        return timedContinuation(turns, start, best)
    }

    fun supplement(turns: List<Turn>, facts: List<Fact>): List<Fact> {
        val ordered = turns.map(Hinglish::forNotes).sortedBy(Turn::startMs)
        val readings = mutableListOf<Reading>()
        var i = 0
        while (i < ordered.size) {
            val reading = reading(ordered, i)
            readings += reading
            i += reading.parts.size
        }
        val byId = readings.associateBy { it.turn.id }
        val positions = ordered.indices.associateBy { ordered[it].id }
        val canonical = readings.flatMap { r -> r.parts.map { it.id to r.turn.id } }.toMap()
        val drafts = facts.map { fact ->
            if (fact.type != FactType.ACTION) return@map fact
            val draft = fact.copy(evidence = fact.evidence.map { canonical[it] ?: it }.distinct())
            val reading = draft.evidence.singleOrNull()?.let(byId::get) ?: return@map draft
            if (reading.parts.size == 1 && !SpokenObligations.startsOrder(reading.turn.text)) return@map draft
            val needs = SpokenObligations.inTurn(reading.turn)
            if (needs.isEmpty()) return@map draft
            // An isolated quantity or time may not support a draft until its adjacent
            // caption is included. Prefer the independently verified whole instruction.
            if (reading.parts.size > 1 && SpokenObligations.startsOrder(reading.turn.text) &&
                draft.owner == null && draft.due == null && needs.size == 1 &&
                SpokenObligations.sameOrder(draft.text, needs.single().text))
                return@map needs.single().copy(id = draft.id)
            // A draft may have provided only a verb or inferred an object absent from speech.
            val matched = SpokenObligations.resolve(draft.id, draft.text, listOf(reading.turn),
                draft.owner, draft.due, null)
            if (matched != null) return@map matched.copy(review = draft.review || matched.review)
            val sameVerb = needs.singleOrNull {
                it.text.substringBefore(' ').equals(draft.text.substringBefore(' '), true)
            }
            sameVerb?.copy(id = draft.id, review = true) ?: draft.copy(review = true, owner = null, due = null)
        }
        val blocked = mutableMapOf<Long, Long>()
        for ((previous, next) in readings.zipWithNext { a, b -> a.turn to b.turn }) {
            if (!adjacent(previous, next) || previous.text.trimEnd().lastOrNull() in sentence) continue
            val startsOrder = SpokenObligations.startsOrder(next.text)
            if (danglingPremise.containsMatchIn(previous.text.trim()) ||
                (startsOrder && SpokenObligations.disclaimsOrder(previous.text)) ||
                (tentative.containsMatchIn(previous.text.trim()) && (startsOrder || !cue.containsMatchIn(previous.text))))
                blocked[next.id] = previous.id
            if ((tentative.containsMatchIn(next.text.trim()) || trailingCondition.containsMatchIn(next.text.trim())) &&
                SpokenObligations.correction(next.text) == null)
                blocked[previous.id] = next.id
        }
        val result = ExplicitCommitments.supplement(readings.map(Reading::turn), drafts)
        return result.mapIndexedNotNull { index, fact ->
            if (fact.type != FactType.ACTION) return@mapIndexedNotNull fact
            val conflict = fact.evidence.firstNotNullOfOrNull(blocked::get)
            if (conflict != null && index >= facts.size) return@mapIndexedNotNull null
            val ids = (fact.evidence + listOfNotNull(conflict)).flatMap { id ->
                byId[id]?.evidence(fact) ?: listOf(id)
            }
            val sources = (ids + facts.getOrNull(index)?.evidence.orEmpty()).distinct().sortedBy(positions::get)
            fact.copy(evidence = sources, review = fact.review || conflict != null,
                due = fact.due.takeIf { conflict == null })
        }
    }
}
