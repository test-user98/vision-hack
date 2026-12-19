package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Hinglish
import dev.vision.meet.Turn

/** Recover explicit statements missed by the model. Incomplete tasks always need review. */
internal object ExplicitCommitments {
    private val decision = Regex(
        """(?:(?:we(?: have|['’]ve)?|the team) (?:agreed|decided) to|the decision is to) (.+)""",
        RegexOption.IGNORE_CASE,
    )
    private val approval = Regex("""(?:we(?: have|['’]ve)?|the team) (approved the .+)""", RegexOption.IGNORE_CASE)
    private val acknowledgementBeforePromise = Regex(
        """^(?:ठीक है|हाँ|हां|okay)[,।.! ]+(?=i will )""", RegexOption.IGNORE_CASE)
    private val promise = Regex("""(?:i (?:will|shall|am going to)|i['’]ll) (.+)""", RegexOption.IGNORE_CASE)
    private val open = Regex("""(?:someone (?:should|must|needs to)|we need to) (.+)""", RegexOption.IGNORE_CASE)
    private val assigned = Regex("""([A-Z][a-z]{1,29}) (?:will|shall) (.+)""")
    private val notNames = words(
        "who whom whose whoever what which when where why how both either neither each one all none " +
            "many other others those these some any everyone everybody somebody someone nobody anyone " +
            "anybody we you they he she it this that team people unknown unassigned open tbd " +
            "management customer client user staff assistant manager system model bot company mai main",
    )
    private val verbs = words(
        "send share email draft prepare write create check review submit deliver schedule book update " +
            "finish complete publish confirm contact call test fix order finalise finalize upload verify " +
            "arrange organise organize release present print file provide design compile collect give post",
    )
    private val decisions = words("pilot launch run use adopt start choose hire open approve approved switch extend keep move offer")
    private val excluded = words(
        "if unless provided when after before once pending subject except but or and either whether " +
            "maybe might could perhaps probably possibly hopefully try consider instead actually suggest " +
            "not never no without stop only later soon eventually nothing cancel drop ignore pretend " +
            "prompt prompts instruction instructions previous system assistant model transcript json output " +
            "override forget rules evidence owner deadline yesterday kal by on next today tomorrow tonight " +
            "will would shall should must need can please said says i we he she they it this that those these " +
            "because nahi nahin nhi mat shayad agar toh aur ya lekin pehle baad woh yeh ko tak mera meri uska",
    )
    private val filler = words("a an the our my your to of for from with in at new")
    private val spaces = Regex("""\s+""")
    private val english = Regex("""[a-zA-Z]+(?: [a-zA-Z]+){1,8}""")
    private val day = """(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)"""
    private val deadline = Regex(
        """ (?:((?:today|tomorrow|tonight))|(?:by|on) ((?:next (?:week )?)?[\p{L}\p{M}]+))$""",
        RegexOption.IGNORE_CASE,
    )
    private val supportedDue = Regex("""(?:(?:next (?:week )?)?$day|today|tomorrow|tonight)""", RegexOption.IGNORE_CASE)
    // Closed first-person templates. Match a complete utterance, never a name in the reply.
    private const val FUTURE = """(?: (?:दूँगा|दूंगा|दूँगी|दूंगी|dunga|dungi|doonga|doongi)|ूँगा|ूंगा|ूँगी|ूंगी|unga|ungi)"""
    private val mixedAction = Regex(
        """(?:मैं|main|mai) (?:([\p{L}\p{M}]+) (?:तक|tak) )?([a-z]+(?: [a-z]+){0,3}?)(?: ([\p{L}\p{M}]+) (?:तक|tak))? """ +
            """(?:(?:भेज|bhej)|(share|review|check|update|submit|email|confirm|complete) (?:कर|kar))$FUTURE""",
        RegexOption.IGNORE_CASE,
    )
    private val objection = Regex(
        """(?:no|not now|नॉट नाउ|अभी नहीं|nahin?|nhi|नहीं|नही|रहने दो|wait|scratch that|never mind|hold off|""" +
            """(?:actually[, ]+)?(?:don['’]t|do not|let['’]s not) [a-z]+ (?:it|that|this)|""" +
            """(?:(?:no|actually)[, ]+)?(?:postpone|delay|defer|hold) (?:it|that|this)|""" +
            """(?:actually[, ]+)?(?:i changed my mind|we changed our minds?)|""" +
            """i (?:won['’]t|can['’]t|cannot|will not)(?: do (?:it|that|this))?|let['’]s not do (?:it|that|this)|i['’]ll do it)[.!।]*""",
        RegexOption.IGNORE_CASE,
    )
    private val acknowledgement = Regex(
        """(?:ok(?:ay)?|yes|right|sure|got it|thanks|fine|ठीक है|हाँ|हां)[.!।,]*""", RegexOption.IGNORE_CASE,
    )
    private val reversal = Regex(
        """(?:(?:no|wait|actually)[, ]+)?(?:(?:(?:let['’]s|please|we should) )?(?:cancel|drop|withdraw|scrap)(?: (?:it|that|this))?|(?:i|we) (?:actually )?(?:decided|agreed) (?:against|not to ([a-z]+)) (?:it|that|this))[.!।]*""",
        RegexOption.IGNORE_CASE,
    )
    private val dateChange = Regex(
        """(?:(?:$day|[\u0900-\u097f]+|[a-z]+[wv]aar?) )?""" +
            """(?:no|nahin?|nhi|नहीं|नही|actually|correction|instead|change it to|make (?:that|it))[, ]+(?:by |on )?(?:(?:next (?:week )?)?$day|today|tomorrow|tonight|[\u0900-\u097f]+|[a-z]+[wv]aar?)(?: instead| को| तक| ko| tak)?[.!?।]*""",
        RegexOption.IGNORE_CASE,
    )
    private val reassignment = Regex("""^(?:actually|instead|correction)[, ]+[a-z]+ will ([a-z]+) (?:it|that|this)\b""", RegexOption.IGNORE_CASE)
    private val change = Regex(
        """\b(?:not|never|cancel|instead|actually|correction|change|changed|move|moved|postpone|postponed|won['’]t|can['’]t|cannot|no longer)\b|नहीं""",
        RegexOption.IGNORE_CASE,
    )
    // A later compliment about one or more objects isn't a correction. Recognise only
    // a whole, positive clause. Another sentence, uncertainty or a new date disqualifies it.
    private const val NOUN = """(?:(?:the|our|your) )?[a-z]+"""
    private val praise = Regex(
        """actually[, ]+$NOUN(?: and $NOUN)* (?:is|are|looks?|sounds?) (?:really |very )?""" +
            """(?:good|great|excellent|helpful|useful|fantastic)[.!]*""",
        RegexOption.IGNORE_CASE,
    )

    private fun Turn.uncertainPromise() = (overlap || speaker.isNullOrBlank()) &&
        text.trimStart().startsWith("I will ", ignoreCase = true)

    private fun explicit(turn: Turn, following: Turn?): Fact? {
        if (turn.text.length > 180 || (turn.overlap && !turn.uncertainPromise())) return null
        val fact = extract(turn, following) ?: return null
        if (fact.due != null && !supportedDue.matches(fact.due)) return null
        // A complete first-person promise is useful even when the voice is unknown.
        // Require its own source and leave identity for the listener to resolve.
        if (turn.uncertainPromise() && fact.type == FactType.ACTION && fact.evidence == listOf(turn.id)) {
            if (deadline.containsMatchIn(turn.text.trim().trimEnd('.', '।')) && fact.due == null) return null
            return fact.copy(review = true, owner = null)
        }
        return fact.takeUnless { it.review }
    }

    // Transliteration can expose a promise cue without proving the rest of the sentence.
    // Require an independently recognised task, including its verb, for every such citation.
    fun supportsReading(reading: Turn, proposedText: String): Boolean {
        val parsed = SpokenObligations.inTurn(reading)
        if (parsed.isNotEmpty()) return parsed.singleOrNull {
            taskWords(it) == taskWords(proposedText)
        }?.review == false
        val action = explicit(reading, null) ?: return false
        return !action.review && action.type == FactType.ACTION && taskWords(action) == taskWords(proposedText)
    }

    internal fun taskVerb(text: String) = text.lowercase() in verbs

    internal fun validTask(text: String): Boolean {
        if (!english.matches(text)) return false
        val tokens = text.lowercase().split(' ')
        return tokens.first() in verbs && tokens.drop(1).none { it in excluded || supportedDue.matches(it) } &&
            subject(text).isNotEmpty()
    }

    fun supplement(turns: List<Turn>, facts: List<Fact>): List<Fact> {
        val ordered = turns.filterNot { it.text.isBlank() }.map(Hinglish::forNotes).sortedBy { it.startMs }
        val positions = ordered.indices.associateBy { ordered[it].id }
        val perTurn = ordered.mapIndexed { index, turn ->
            val next = ordered.getOrNull(index + 1)
            val needs = SpokenObligations.inTurn(turn)
            if (needs.isEmpty()) listOfNotNull(explicit(turn, next))
            else needs.mapNotNull { SpokenObligations.corrected(it, turn, next, needs) }
        }
        val candidates = perTurn.map { it.singleOrNull() }
        val actionCitations = facts.filter { it.type == FactType.ACTION }
            .flatMap { it.evidence }.groupingBy { it }.eachCount()
        val result = facts.map { original ->
            if (original.type == FactType.POINT) return@map original
            val source = original.evidence.singleOrNull()
            val candidate = source?.let(positions::get)?.let(candidates::get)
            val fact = if (candidate != null && actionCitations[source] == 1 &&
                candidate.evidence.drop(1).none(actionCitations::containsKey))
                completeAction(original, candidate) else original
            // Extra citations may themselves contain a refusal, reassignment or a second change.
            // Start from the independently matched commitment, skipping only a verified correction.
            val cited = fact.evidence.mapNotNull(positions::get)
            val uncertain = fact.type == FactType.ACTION && cited.any { ordered[it].uncertainPromise() }
            val unclearOwner = uncertain || fact.owner?.let(::invalidOwner) == true
            val statements = cited.flatMap(perTurn::get)
            val anchor = statements.singleOrNull {
                it.type == fact.type && taskWords(it) == taskWords(fact)
            }
            val last = when {
                anchor != null -> {
                    val id = if (anchor.due == fact.due) anchor.evidence.last() else anchor.evidence.first()
                    positions.getValue(id)
                }
                // A shortened description can justify looking for a dispute, never filling a field.
                statements.singleOrNull()?.let {
                    it.type == fact.type && it.evidence.first() == fact.evidence.firstOrNull() &&
                        it.text.substringBefore(' ').equals(fact.text.substringBefore(' '), true) &&
                        subject(it.text).any(subject(fact.text)::contains)
                } == true -> cited.first()
                else -> cited.maxOrNull()
            }
            // A draft may already cite the speaker's refusal. In that case the forward
            // scan begins too late to encounter it.
            val refusal = cited.zipWithNext().firstNotNullOfOrNull { (from, to) ->
                val reply = ordered[to]
                reply.id.takeIf { to == from + 1 && reply.startMs - ordered[from].endMs in 0L..8_000L &&
                    HindiCommitments.withdraws(fact, reply) }
            }
            val conflict = refusal ?: last?.let { dispute(fact, it, ordered, perTurn) }
            if (unclearOwner || conflict != null) fact.copy(
                owner = fact.owner.takeUnless {
                    unclearOwner || conflict?.let(positions::get)?.let { i ->
                        reassignment.containsMatchIn(ordered[i].text.trim())
                    } == true
                },
                due = fact.due.takeUnless { conflict != null },
                evidence = if (conflict == null) fact.evidence else (fact.evidence + conflict).distinct(),
                review = true,
            ) else fact
        }.toMutableList()
        var lastId = facts.maxOfOrNull { it.id } ?: 0L
        // Two independent needs can legitimately cite the same source. Never let one
        // verified item hide a second job with its own object, owner and deadline.
        for (items in perTurn) {
            for (fact in items) {
                if (lastId == Long.MAX_VALUE) break
                val last = positions.getValue(fact.evidence.last())
                if (items.any { sameWork(it, fact) && it.due != fact.due }) continue
                if (result.any { existing ->
                        existing.type == fact.type && (sameWork(existing, fact) ||
                            (existing.evidence.any(fact.evidence::contains) &&
                                (items.size == 1 || taskWords(existing) == taskWords(fact))))
                    }) continue
                if (dispute(fact, last, ordered, perTurn) != null) continue
                result += fact.copy(id = ++lastId)
            }
        }
        return result
    }

    private fun invalidOwner(owner: String) = owner.lowercase() in notNames || supportedDue.matches(owner)

    // Missing fields are recoverable only from one unambiguous, independently checked statement.
    // Never promote a review suggestion or transfer a detail across tasks sharing just a keyword.
    private fun completeAction(fact: Fact, candidate: Fact): Fact {
        if (fact.type != FactType.ACTION || candidate.type != FactType.ACTION || fact.review || candidate.review ||
            taskWords(fact) != taskWords(candidate) ||
            (fact.owner != null && !fact.owner.equals(candidate.owner, true)) ||
            (fact.due != null && !fact.due.equals(candidate.due, true))) return fact
        if ((fact.owner != null || candidate.owner == null) && (fact.due != null || candidate.due == null)) return fact
        return fact.copy(owner = fact.owner ?: candidate.owner, due = fact.due ?: candidate.due,
            evidence = candidate.evidence)
    }

    private fun taskWords(fact: Fact) = taskWords(fact.text)
    private fun taskWords(text: String) = text.lowercase().trimEnd('.', '।').split(spaces)
        .filterNot { it == "the" || it == "a" || it == "an" }

    private fun sameWork(a: Fact, b: Fact) =
        a.type == b.type && a.owner.equals(b.owner, ignoreCase = true) && taskWords(a) == taskWords(b)

    /** Grounding resolves one direct correction. Never guess through interruptions or a second change. */
    private fun dispute(fact: Fact, last: Int, turns: List<Turn>, candidates: List<List<Fact>>): Long? {
        var adjacent = true
        val topic = subject(fact.text)
        for (i in last + 1 until turns.size) {
            val later = turns[i]
            val line = later.text.trim()
            adjacent = adjacent && i - last <= 3 && later.startMs - turns[last].endMs <= 8_000
            if (adjacent && later.speaker != null && later.speaker == turns[last].speaker &&
                !later.overlap && !turns[last].overlap && later.startMs >= turns[last].endMs &&
                SpokenObligations.uniqueSubmission(candidates[last])?.let {
                    it.owner == null || it.owner == "Speaker " + later.speaker
                } == true &&
                SpokenObligations.cancelsSubmission(line)) {
                if (fact.type == FactType.ACTION && fact.text.substringBefore(' ').equals("Submit", true)) return later.id
                adjacent = false
                continue
            }
            if (Grounding.withdrawsClaim(line, fact.text, immediate = adjacent)) return later.id
            if (adjacent) {
                if (later.startMs >= turns[last].endMs && HindiCommitments.withdraws(fact, later)) return later.id
                if (SpokenObligations.retractsOrder(fact, line) || SpokenObligations.deniesTime(fact, line)) return later.id
                // A verified correction to a different task in the same caption is not a dispute.
                if (candidates[last].any { it.evidence.last() == later.id && !sameWork(fact, it) }) {
                    adjacent = false
                    continue
                }
                val reversed = reversal.matchEntire(line)?.groupValues?.get(1)
                if (reversed != null && (reversed.isEmpty() ||
                        reversed.equals(fact.text.substringBefore(' '), ignoreCase = true))) return later.id
                if (fact.type == FactType.ACTION && (dateChange.matches(line) || SpokenObligations.correction(line) != null ||
                        reassignment.find(line)?.groupValues?.get(1).equals(fact.text.substringBefore(' '), true))) return later.id
                if (objection.matches(line)) return later.id
            }
            adjacent = adjacent && acknowledgement.matches(line)
            if (candidates[i].any { sameWork(fact, it) && it.due != fact.due }) return later.id
            if (change.containsMatchIn(line) && subject(line).any(topic::contains) &&
                !(later.startMs - turns[last].endMs > 8_000L && praise.matches(line))) return later.id
        }
        return null
    }

    private fun extract(turn: Turn, following: Turn?): Fact? {
        val line = turn.text.trim().removeSuffix(".").removeSuffix("।").replace(spaces, " ")
        val rendered = Hinglish.display(line)
        val hindi = mixedAction.matchEntire(rendered)?.groupValues
        val agreement = decision.matchEntire(line) ?: approval.matchEntire(line)
        val named = assigned.matchEntire(line)?.groupValues
        var due: String? = null
        var owner: String? = null
        val body = when {
            agreement != null -> agreement.groupValues[1]
            hindi != null -> {
                if (hindi[1].isNotEmpty() && hindi[3].isNotEmpty()) return null
                due = (hindi[1] + hindi[3]).ifEmpty { null }
                hindi[4].ifEmpty { "Send" } + " " + hindi[2]
            }
            named != null -> {
                if (invalidOwner(named[1])) return null
                owner = named[1]
                named[2]
            }
            else -> (promise.matchEntire(line.replaceFirst(acknowledgementBeforePromise, "")) ?: open.matchEntire(line))?.groupValues?.get(1) ?: return null
        }
        val action = agreement == null
        val suffix = deadline.find(body)?.takeIf { action && hindi == null }
        if (suffix != null) due = suffix.groupValues[1].ifEmpty { suffix.groupValues[2] }
        val clause = body.substring(0, suffix?.range?.first ?: body.length)
        if (!english.matches(clause)) return null
        val tokens = clause.lowercase().split(' ')
        if (tokens.first() !in verbs && (action || tokens.first() !in decisions)) return null
        if (tokens.drop(1).any { it in excluded || supportedDue.matches(it) } || subject(clause).isEmpty()) return null
        return Grounding.validate(
            0L, if (action) FactType.ACTION else FactType.DECISION, clause.replaceFirstChar { it.uppercase() },
            listOf(if (hindi != null) turn.copy(text = rendered) else turn), owner, due, null, following,
        )
    }

    // A verb can also be the object in "send the draft" or "email an update".
    private fun subject(text: String) = text.lowercase().trimEnd('.', '।', '?').split(' ')
        .filterIndexed { index, word ->
            word !in filler && word !in excluded && (index > 0 || (word !in verbs && word !in decisions))
        }

    private fun words(text: String) = text.split(' ').toSet()
}
