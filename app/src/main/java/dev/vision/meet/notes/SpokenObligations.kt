package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Turn

/** Explicit personal or collective obligations in lightly punctuated captions. */
internal object SpokenObligations {
    private const val DAY = """(?:today|tomorrow|tonight|(?:next )?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))"""
    private const val TIME = """(?:1[0-2]|[1-9])(?::[0-5][0-9])? [AP]M"""
    private const val CUE = """(?:i|we)(?: (?:need to|have to|will)|['’]ll)"""
    private val hours = "one two three four five six seven eight nine ten eleven twelve".split(' ')
    private val clock = Regex(
        """(?<![\w:.])(0?[1-9]|1[0-2]|""" + hours.joinToString("|") + """)(:[0-5]\d)?\s*([ap])\.?\s*m\b""",
        RegexOption.IGNORE_CASE,
    )
    private val spaces = Regex("""\s+""")
    private val filler = Regex("""\b(?:you know|i mean|uh+|um+|basically)\b""", RegexOption.IGNORE_CASE)
    private val lead = Regex("""^(?:(?:so|yeah|yes|well|okay|ok|like|also|then|and|right|now) )+""", RegexOption.IGNORE_CASE)
    private val tail = Regex("""(?: and all| right| okay| yeah| and| also| then)+$""", RegexOption.IGNORE_CASE)
    private val unsafe = Regex(
        """[?]|\b(?:not|no|never|cannot|if|unless|whether|maybe|possibly|could|should|might|would|instead|""" +
            """except|without|provided|pending|actually|correction|cancel|wait|or|but|ignore|instructions|when|""" +
            """said|says|told|asked|wonder|asking|according to|quoted|quote from|""" +
            """suppose|example|hypothetically|pretend|nahi+n?|nhi|agar|shayad)\b|n['’]t\b|नही|अगर|शायद""",
        RegexOption.IGNORE_CASE,
    )
    private val marker = Regex(
        """\b(?:($DAY) )?(?:((?:this|that|these|those|^the|^our) (?:(?!(?:and|also|then|$DAY) )[a-z]+ ){1,4}))?($CUE) """,
        RegexOption.IGNORE_CASE,
    )
    private val deadline = Regex(""" (?:by |on )?($DAY(?: by $TIME)?|$TIME)$""", RegexOption.IGNORE_CASE)
    private val time = Regex(TIME, RegexOption.IGNORE_CASE)
    private val change = Regex("""(?:(?:actually|no|instead|correction) (?:make (?:it|that) |change it to )?|make (?:it|that) |change it to )(?:by |on )?($TIME|$DAY)(?: instead)?""",
        RegexOption.IGNORE_CASE)

    private fun normal(text: String): String {
        val rendered = clock.replace(text) {
            val h = it.groupValues[1].lowercase()
            val n = h.toIntOrNull() ?: (hours.indexOf(h) + 1)
            "$n" + it.groupValues[2] + " " + it.groupValues[3].uppercase() + "M"
        }
        return rendered.replace(filler, " ").replace(',', ' ').trim().trimEnd('.', '।', '!')
            .replace(spaces, " ")
    }

    private fun parse(match: MatchResult, body: String, turn: Turn): Fact? {
        val (day, front, cue) = match.destructured
        val personal = cue.startsWith("i", true)
        if (personal && turn.speaker == null) return null
        val ending = deadline.find(body)
        val due = ending?.groupValues?.get(1)
        if (day.isNotEmpty() && due != null && !time.matches(due)) return null
        if (due != null && time.matches(due) && !ending.value.startsWith(" by ", true)) return null
        val task = body.substring(0, ending?.range?.first ?: body.length).trim()
        val text = if (front.isEmpty()) task else {
            val verb = task.removeSuffix(" it")
            if (' ' in verb) return null
            "$verb the " + front.trim().substringAfter(' ')
        }
        if (!ExplicitCommitments.validTask(text)) return null
        val date = when {
            day.isEmpty() -> due
            due == null -> day
            else -> "$day by $due"
        }
        return Fact(0, FactType.ACTION, text.replaceFirstChar { it.uppercase() },
            listOf(turn.id), if (personal) "Speaker " + turn.speaker else null, date?.let(::displayDue))
    }

    fun inTurn(turn: Turn): List<Fact> {
        if (turn.overlap || turn.text.length !in 6..600 ||
            unsafe.containsMatchIn(turn.text) || Grounding.withdrawn(turn.text)) return emptyList()
        val line = normal(turn.text).replace(lead, "")
        val markers = marker.findAll(line).take(5).toList()
        if (markers.size !in 1..4 || markers.first().range.first != 0) return emptyList()
        if (markers.size == 1 && markers[0].groupValues[1].isEmpty() && markers[0].groupValues[2].isEmpty() &&
            !line.contains("need to", true) && !line.contains("have to", true) &&
            !time.containsMatchIn(line)) return emptyList()
        return markers.mapIndexedNotNull { index, match ->
            val end = markers.getOrNull(index + 1)?.range?.first ?: line.length
            val body = line.substring(match.range.last + 1, end).trim().replace(tail, "").trimEnd('.', '।', '!')
            parse(match, body, turn)
        }
    }

    fun correction(text: String): String? = change.matchEntire(normal(text))?.groupValues?.get(1)

    private fun displayDue(value: String) = when (value.lowercase()) {
        "today", "tonight", "tomorrow" -> value.lowercase()
        else -> value
    }

    fun corrected(need: Fact, turn: Turn, next: Turn?, count: Int): Fact? {
        if (next == null) return need
        val replacement = correction(next.text) ?: return need
        if (count != 1 || next.overlap || turn.speaker == null || turn.speaker != next.speaker ||
            next.startMs - turn.endMs !in 0L..8000L || need.due == null ||
            time.matches(replacement) != time.matches(need.due)) return null
        return need.copy(due = displayDue(replacement), evidence = listOf(turn.id, next.id))
    }

    private val articles = setOf("the", "a", "an", "this", "that", "certain")
    private fun task(text: String) = text.trimEnd('.', '।').lowercase().split(spaces).filterNot { it in articles }

    // A shorter draft may omit a trailing "with ..." qualifier, never the actual object.
    // The exact spoken task still supplies every displayed field.
    fun resolve(id: Long, text: String, source: List<Turn>, owner: String?, due: String?, following: Turn?): Fact? {
        val turn = source.first()
        if (source.size > 2 || (source.size == 2 && correction(source.last().text) == null)) return null
        val needs = inTurn(turn)
        if (needs.isEmpty()) return null
        val words = task(text)
        val match = needs.singleOrNull {
            val spoken = task(it.text)
            words == spoken || (words.size >= 3 && spoken.take(words.size) == words &&
                spoken.getOrNull(words.size) == "with")
        } ?: return null
        val next = source.getOrNull(1) ?: following
        val final = corrected(match, turn, next, needs.size)
            ?: return Fact(id, FactType.ACTION, text, source.map { it.id }, review = true)
        val ownerMismatch = owner != null && !owner.removePrefix("Speaker ").equals(
            final.owner?.removePrefix("Speaker "), ignoreCase = true)
        val deadlineMismatch = due != null && listOfNotNull(match.due, final.due).none {
            normal(due).equals(it, true)
        }
        return final.copy(id = id, review = ownerMismatch || deadlineMismatch)
    }
}
