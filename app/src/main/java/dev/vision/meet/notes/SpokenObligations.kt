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
    private val filler = Regex("""\b(?:you know|i mean|uh+|um+|basically|like)\b""", RegexOption.IGNORE_CASE)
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
    private val pronoun = Regex(""" (?:it|them|that|this)$""", RegexOption.IGNORE_CASE)
    private val time = Regex(TIME, RegexOption.IGNORE_CASE)
    private val change = Regex("""(?:(?:actually|no|instead|correction) (?:make (?:it|that) |change it to )?|make (?:it|that) |change it to )(?:by |on )?($TIME|$DAY)(?: instead)?""",
        RegexOption.IGNORE_CASE)
    // A bare verb has no object to match against a reply. Keep its explicit corrections
    // separate from generic clock changes, which could apply to a different action.
    private val submitClock = Regex(
        """(?:(?:actually|no|correction) submit(?: it)? by |(?:actually )?move (?:the )?submission to )($TIME)""",
        RegexOption.IGNORE_CASE)
    private val withdrawSubmission = Regex(
        """(?:(?:no|actually) )?(?:(?:drop|cancel) (?:the )?submission|""" +
            """(?:i (?:won['’]t|will not|(?:do not|don['’]t) need to)|do not|don['’]t) submit(?: it)?)""",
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

    private fun parse(match: MatchResult, day: String, body: String, turn: Turn): Fact? {
        val (_, front, cue) = match.destructured
        val personal = cue.startsWith("i", true)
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
        val date = when {
            day.isEmpty() -> due
            due == null -> day
            else -> "$day by $due"
        }
        // An explicit deadline anchors a bare verb, but it cannot supply the missing object.
        val verb = text.replace(pronoun, "")
        val incomplete = date != null && ExplicitCommitments.taskVerb(verb)
        if (!incomplete && !ExplicitCommitments.validTask(text)) return null
        val speaker = turn.speaker?.takeUnless { turn.overlap || it.isBlank() }
        val action = if (incomplete) verb else text
        return Fact(0, FactType.ACTION, action.replaceFirstChar { it.uppercase() },
            listOf(turn.id), if (personal && speaker != null) "Speaker $speaker" else null, date?.let(::displayDue),
            review = incomplete || turn.overlap || (personal && speaker == null))
    }

    fun inTurn(turn: Turn): List<Fact> {
        if (turn.text.length !in 6..600 ||
            unsafe.containsMatchIn(turn.text) || Grounding.withdrawn(turn.text)) return emptyList()
        val line = normal(turn.text).replace(lead, "")
        val markers = marker.findAll(line).take(5).toList()
        if (markers.size !in 1..4 || markers.first().range.first != 0) return emptyList()
        if (markers.size == 1 && markers[0].groupValues[1].isEmpty() && markers[0].groupValues[2].isEmpty() &&
            !line.contains("need to", true) && !line.contains("have to", true) &&
            !time.containsMatchIn(line)) return emptyList()
        // Without punctuation, "give an interview today I need to submit by six PM"
        // has two deadlines. A conjunction or full stop keeps a leading day on the next task.
        val endOfPrevious = markers.mapIndexed { index, match ->
            val start = match.range.first
            val day = match.groupValues[1]
            val previous = markers.getOrNull(index - 1)
            val prefix = if (previous == null) "" else line.substring(previous.range.last + 1, start).trim()
            if (day.isNotEmpty() && prefix.isNotEmpty() && previous?.groupValues?.get(1).isNullOrEmpty() &&
                prefix.last().isLetter() && !tail.containsMatchIn(prefix) && !deadline.containsMatchIn(prefix))
                start + day.length else start
        }
        return markers.mapIndexedNotNull { index, match ->
            val end = endOfPrevious.getOrNull(index + 1) ?: line.length
            val body = line.substring(match.range.last + 1, end).trim().replace(tail, "").trimEnd('.', '।', '!')
            val day = if (endOfPrevious[index] == match.range.first) match.groupValues[1] else ""
            parse(match, day, body, turn)
        }
    }

    fun correction(text: String): String? = change.matchEntire(normal(text))?.groupValues?.get(1)

    fun cancelsSubmission(text: String) = withdrawSubmission.matches(normal(text))

    fun uniqueSubmission(needs: List<Fact>) = needs.singleOrNull {
        it.type == FactType.ACTION && it.text.substringBefore(' ').equals("Submit", true)
    }

    private fun submitTime(text: String) = submitClock.matchEntire(normal(text))?.groupValues?.get(1)

    private fun displayDue(value: String) = when (value.lowercase()) {
        "today", "tonight", "tomorrow" -> value.lowercase()
        else -> value
    }

    fun corrected(need: Fact, turn: Turn, next: Turn?, needs: List<Fact>): Fact? {
        if (next == null) return need
        val specific = submitTime(next.text)
        if (specific != null && !need.text.equals("Submit", true)) return need
        val replacement = specific ?: correction(next.text) ?: return need
        val target = if (specific != null) needs.singleOrNull {
            it.text.substringBefore(' ').equals("Submit", true)
        }?.takeIf { it.due != null && time.matches(it.due) }
        else needs.singleOrNull { it.due != null && time.matches(replacement) == time.matches(it.due) }
        if (target != null && target != need) return need
        if (target == null || turn.overlap || next.overlap || turn.speaker == null || turn.speaker != next.speaker ||
            next.startMs - turn.endMs !in 0L..8000L) return null
        return need.copy(due = displayDue(replacement), evidence = need.evidence + next.id)
    }

    private val articles = setOf("the", "a", "an", "this", "that", "certain")
    private fun task(text: String) = text.trimEnd('.', '।').lowercase().split(spaces).filterNot { it in articles }

    // A shorter draft may omit a trailing "with ..." qualifier, never the actual object.
    // The exact spoken task still supplies every displayed field.
    fun resolve(id: Long, text: String, source: List<Turn>, owner: String?, due: String?, following: Turn?): Fact? {
        val turn = source.first()
        if (source.size > 2 || (source.size == 2 && correction(source.last().text) == null &&
                submitTime(source.last().text) == null)) return null
        val needs = inTurn(turn)
        if (needs.isEmpty()) return null
        val words = task(text)
        val match = needs.singleOrNull {
            val spoken = task(it.text)
            words == spoken || (words.size >= 3 && spoken.take(words.size) == words &&
                spoken.getOrNull(words.size) == "with")
        } ?: return null
        val next = source.getOrNull(1) ?: following
        if (next != null && match == uniqueSubmission(needs) && cancelsSubmission(next.text) &&
            turn.speaker != null && turn.speaker == next.speaker && !turn.overlap && !next.overlap &&
            next.startMs - turn.endMs in 0L..8000L) return null
        val final = corrected(match, turn, next, needs)
            ?: return Fact(id, FactType.ACTION, text, source.map { it.id }, review = true)
        val ownerMismatch = owner != null && !owner.removePrefix("Speaker ").equals(
            final.owner?.removePrefix("Speaker "), ignoreCase = true)
        val deadlineMismatch = due != null && listOfNotNull(match.due, final.due).none {
            normal(due).equals(it, true)
        }
        return final.copy(id = id, review = final.review || ownerMismatch || deadlineMismatch)
    }
}
