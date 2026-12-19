package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Hinglish
import dev.vision.meet.Turn

/** Explicit personal or collective obligations in lightly punctuated captions. */
internal object SpokenObligations {
    private const val DAY = """(?:today|tomorrow|tonight|(?:next )?(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday))"""
    private const val TIME = """(?:1[0-2]|[1-9])(?::[0-5][0-9])? [AP]M"""
    private const val CUE = """(?:i|we)(?: (?:need to|have to|will)|['’]ll)"""
    private val spaces = Regex("""\s+""")
    private val filler = Regex("""\b(?:you know|i mean|uh+|um+|basically|like)\b""", RegexOption.IGNORE_CASE)
    private val lead = Regex("""^(?:(?:so|yeah|yes|well|okay|ok|like|also|then|and|right|now) )+""", RegexOption.IGNORE_CASE)
    private val tail = Regex(
        """(?: and all| right| okay| ok| yeah| and| also| then| thank you(?: so much)?| thanks| that(?: is|['’]s) (?:it|all))+$""",
        RegexOption.IGNORE_CASE)
    private val preamble = Regex(
        """^(?:(?:(?:hi|hello|welcome)(?: everyone| team| all| back)?|(?:a |one )?(?:quick |brief )?(?:recap|update|reminder)(?: for (?:everyone|today))?|""" +
            """(?:the |our )?(?:next |first |second )?(?:action item|task)(?: is)?(?: to)?)[ :]+)+""",
        RegexOption.IGNORE_CASE)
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
    private const val DELIVERY = """(?:post|publish|upload|send|share|email|deliver|print)"""
    private val joinedOrder = Regex(
        """(?:$TIME|$DAY)\.?((?: and| then| also)+ )(?=(?:please )?$DELIVERY )""", RegexOption.IGNORE_CASE)
    private val orderStart = Regex("""^(?:please )?$DELIVERY """, RegexOption.IGNORE_CASE)
    private val unclearCount = Regex("""\b$DELIVERY\s+(?:to|टू|टु)(?:\s|$)""", RegexOption.IGNORE_CASE)
    private val order = Regex("""(?:please )?($DELIVERY) (.+?)(?: as well)? by ($TIME)""", RegexOption.IGNORE_CASE)
    private val quantity = Regex("""to|टू|टु|one|two|three|four|five|six|seven|eight|nine|ten|[1-9]\d?""", RegexOption.IGNORE_CASE)
    private val narrative = Regex(
        """\b(?:is|was|were|are|be|being|been|have|has|had|did|do|what|why|where|how|who|whether|""" +
            """discuss\w*|talked|quot\w*|mentioned|suggested|proposed|idea|meant|means|proposals?|them)\b""",
        RegexOption.IGNORE_CASE)
    private val retractOrder = Regex(
        """(?:(?:actually|no|please) )?(?:don['’]t|do not|let['’]s not|no need to) ($DELIVERY)(?: (.+))?""",
        RegexOption.IGNORE_CASE)
    private val reference = Regex("""it|them|these|those|that|this|anything""", RegexOption.IGNORE_CASE)
    private val reviseOrder = Regex(
        """(?:actually|no|instead|correction) ($DELIVERY) (.+?) by ($TIME)(?:\.? instead)?""", RegexOption.IGNORE_CASE)
    private val quoted = Regex(
        """["“”‘?]|\b(?:no need to|not|never|said|asked|says|suggested|mentioned|discuss\w*|hypothetically|""" +
            """for example|examples include|should we|could we|can we|would you|quote\w*|talked about)\b|n['’]t\b""",
        RegexOption.IGNORE_CASE)
    private val rejectedTime = Regex(
        """(?:(?:no|actually|correction) )?(?:not|never) (?:by )?($TIME)""", RegexOption.IGNORE_CASE)
    private val change = Regex("""(?:(?:actually|no|instead|correction|नहीं|नही) (?:make (?:it|that) |change (?:it|that) to )?|make (?:it|that) |change (?:it|that) to )(?:by |on )?($TIME|$DAY)(?:\.? instead)?""",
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
        val rendered = Hinglish.formatClock(text)
        return rendered.replace(filler, " ").replace(',', ' ').trim().trimEnd('.', '।', '!')
            .replace(spaces, " ")
    }

    fun startsOrder(text: String) = orderStart.containsMatchIn(text.trimStart())
    fun uncertainQuantity(text: String) = unclearCount.containsMatchIn(Hinglish.display(text))
    fun disclaimsOrder(text: String) = quoted.containsMatchIn(text)

    fun unsupportedOrder(draft: String, source: String): Boolean {
        if (!startsOrder(draft)) return false
        val start = source.indexOf(draft.substringBefore(' '), ignoreCase = true)
        // A correction after the verb ("send the slides, not the report") is checked separately.
        return start >= 0 && (disclaimsOrder(source.take(start)) ||
            (startsOrder(source) && narrative.containsMatchIn(source)))
    }

    fun retractsOrder(fact: Fact, reply: String): Boolean {
        if (fact.type != FactType.ACTION || !startsOrder(fact.text)) return false
        val line = normal(reply)
        if (line.equals("cancel them", true) || line.equals("drop them", true)) return true
        val (verb, item) = retractOrder.matchEntire(line)?.destructured ?: return false
        return verb.equals(fact.text.substringBefore(' '), true) &&
            (item.isEmpty() || reference.matches(item) || task(item).any(task(fact.text).drop(1)::contains))
    }

    // A standalone instruction needs an explicit object and clock. The speaker is
    // giving an instruction, so the voice does not identify the person taking it on.
    private fun timedOrder(line: String, turn: Turn, personal: Boolean = false): Fact? {
        val (verb, phrase, due) = order.matchEntire(line)?.destructured ?: return null
        val count = phrase.substringBefore(' ').takeIf(quantity::matches)
        val item = if (count == null) phrase else phrase.substringAfter(' ', "")
        if (narrative.containsMatchIn(item) || !ExplicitCommitments.validTask("$verb $item")) return null
        val unclear = uncertainQuantity(line)
        val title = verb.replaceFirstChar { it.uppercase() } + " " + if (unclear) item else phrase
        val owner = turn.speaker?.takeIf { personal && it.isNotBlank() && !turn.overlap }?.let { "Speaker $it" }
        return Fact(0, FactType.ACTION, title, listOf(turn.id), owner, due,
            review = unclear || turn.overlap || (personal && owner == null))
    }

    private fun parse(match: MatchResult, day: String, body: String, turn: Turn): Fact? {
        val (_, front, cue) = match.destructured
        val personal = cue.startsWith("i", true)
        if (day.isEmpty() && front.isEmpty() && startsOrder(body) &&
            order.matchEntire(body)?.let { !reference.matches(it.groupValues[2]) } == true)
            return timedOrder(body, turn, personal)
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
        HindiCommitments.inTurn(turn)?.let { return listOf(it) }
        val line = normal(turn.text).replace(lead, "").replace(preamble, "").replace(lead, "").replace(tail, "")
        // Coordinate only complete timed clauses. A second explicit actor is handled
        // independently by the existing marker parser.
        val separators = joinedOrder.findAll(line).take(4).map { it.groups[1]!!.range }.toList()
        if (separators.isEmpty()) return clauses(line, turn)
        if (separators.size > 3) return emptyList()
        val first = line.take(separators.first().first).trimEnd('.')
        val result = clauses(first, turn).toMutableList()
        if (result.size != 1 || result.single().due == null) return emptyList()
        var personal = marker.find(first)?.groupValues?.get(3)?.startsWith("i", true) == true
        for ((index, separator) in separators.withIndex()) {
            val clause = line.substring(separator.last + 1, separators.getOrNull(index + 1)?.first ?: line.length)
            if (clause.startsWith("please ", true)) personal = false
            val order = timedOrder(clause, turn, personal) ?: return emptyList()
            result += order
        }
        return result
    }

    private fun clauses(line: String, turn: Turn): List<Fact> {
        val markers = marker.findAll(line).take(5).toList()
        if (markers.isEmpty()) return listOfNotNull(timedOrder(line, turn))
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

    fun deniesTime(fact: Fact, text: String): Boolean {
        val due = fact.due ?: return false
        if (!text.contains("not", true) && !text.contains("never", true)) return false
        val rejected = rejectedTime.matchEntire(normal(text))?.groupValues?.get(1) ?: return false
        // Compare whole hours without changing the way the deadline was spoken or displayed.
        val clock = normal(due.substringAfterLast(" by "))
        return time.matches(clock) && clock.replace(":00 ", " ").equals(rejected.replace(":00 ", " "), true)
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

    private fun hasClock(value: String) = time.matches(value.substringAfterLast(" by "))

    fun corrected(need: Fact, turn: Turn, next: Turn?, needs: List<Fact>): Fact? {
        if (next == null) return need
        if (next.startMs - turn.endMs in 0L..8000L && HindiCommitments.withdraws(need, next)) return null
        if (startsOrder(need.text)) {
            val revision = reviseOrder.matchEntire(normal(next.text))
            if (revision != null && revision.groupValues[1].equals(need.text.substringBefore(' '), true)) {
                val (verb, item, due) = revision.destructured
                if (needs.size != 1 || need.due == null || !hasClock(need.due) ||
                    (!reference.matches(item) && !sameOrder("$verb $item", need.text))) return null
                return correctedTime(need, turn, next, due)
            }
        }
        val specific = submitTime(next.text)
        if (specific != null && !need.text.substringBefore(' ').equals("Submit", true)) return need
        val replacement = specific ?: correction(next.text) ?: return need
        val target = if (specific != null) uniqueSubmission(needs)?.takeIf { it.due != null && hasClock(it.due) }
        else needs.singleOrNull { it.due != null && time.matches(replacement) == hasClock(it.due) }
        if (target != null && target != need) return need
        return if (target == null) null else correctedTime(need, turn, next, replacement)
    }

    private fun correctedTime(need: Fact, turn: Turn, next: Turn, replacement: String): Fact? {
        if (turn.overlap || next.overlap || turn.speaker == null || turn.speaker != next.speaker ||
            next.startMs - turn.endMs !in 0L..8000L) return null
        val day = need.due?.substringBefore(" by ", "").orEmpty()
        val due = if (day.isNotEmpty() && time.matches(replacement)) "$day by $replacement" else displayDue(replacement)
        return need.copy(due = due, evidence = need.evidence + next.id)
    }

    private val articles = setOf("the", "a", "an", "this", "that", "certain")
    private fun task(text: String) = text.trimEnd('.', '।').lowercase().split(spaces).filterNot { it in articles }

    fun sameOrder(draft: String, spoken: String): Boolean {
        val words = task(spoken)
        return task(draft) == words || (words.size > 2 && quantity.matches(words[1]) &&
            task(draft) == words.take(1) + words.drop(2))
    }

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
        if (next != null && next.startMs - turn.endMs in 0L..8000L && HindiCommitments.withdraws(match, next)) return null
        if (next != null && (retractsOrder(match, next.text) || deniesTime(match, next.text))) return null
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
