package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Turn

/** Recover only complete, explicit statements missed by the model. Never generate a summary here. */
internal object ExplicitCommitments {
    private val decision = Regex("""(?:we (?:have )?(?:agreed|decided) to|the decision is to) (.+)""", RegexOption.IGNORE_CASE)
    private val promise = Regex("""(?:i (?:will|shall|am going to)|i['’]ll) (.+)""", RegexOption.IGNORE_CASE)
    private val open = Regex("""(?:someone (?:should|must|needs to)|we need to) (.+)""", RegexOption.IGNORE_CASE)
    private val assigned = Regex("""([A-Z][a-z]{1,29}) (?:will|shall) (.+)""")
    private val notNames = words(
        "who whom whose whoever what which when where why how both either neither each one all none " +
            "many other others those these some any everyone everybody somebody someone nobody anyone " +
            "anybody we you they he she it this that team people unknown unassigned open tbd " +
            "management customer client user staff assistant manager system model bot company",
    )
    private val verbs = words(
        "send share email draft prepare write create check review submit deliver schedule book update " +
            "finish complete publish confirm contact call test fix order finalise finalize upload verify " +
            "arrange organise organize release present print file provide design compile collect",
    )
    private val decisions = words("pilot launch run use adopt start choose hire open approve switch extend keep move offer")
    private val excluded = words(
        "if unless provided when after before once pending subject except but or and either whether " +
            "maybe might could perhaps probably possibly hopefully try consider instead actually suggest " +
            "not never no without stop only later soon eventually nothing cancel drop ignore pretend " +
            "prompt prompts instruction instructions previous system assistant model transcript json output " +
            "override forget rules evidence owner deadline yesterday kal by on next today tomorrow tonight " +
            "will would shall should must need can please said says i we he she they it this that those these",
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
    private val hindiSend = Regex(
        """मैं (?:([\p{L}\p{M}]+) तक )?([A-Za-z]+(?: [A-Za-z]+){0,3}?)(?: ([\p{L}\p{M}]+) तक)? भेज (?:दूँगा|दूंगा|दूँगी|दूंगी)""",
    )
    private val objection = Regex(
        """(?:no|nahin?|नहीं|नही|wait|scratch that|never mind|hold off|i (?:won['’]t|can['’]t|cannot|will not)(?: do (?:it|that|this))?|let['’]s not do (?:it|that|this)|i['’]ll do it)[.!।]*""",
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
        """(?:no|nahin?|नहीं|नही|actually|correction|instead|change it to|make (?:that|it))[, ]+(?:by |on )?(?:(?:next (?:week )?)?$day|today|tomorrow|tonight|[\u0900-\u097f]+|[a-z]+[wv]aar?)(?: instead| को| तक| ko| tak)?[.!?।]*""",
        RegexOption.IGNORE_CASE,
    )
    private val reassignment = Regex("""^(?:actually|instead|correction)[, ]+[a-z]+ will ([a-z]+) (?:it|that|this)\b""", RegexOption.IGNORE_CASE)
    private val change = Regex(
        """\b(?:not|never|cancel|instead|actually|correction|change|changed|move|moved|postpone|postponed|won['’]t|can['’]t|cannot|no longer)\b|नहीं""",
        RegexOption.IGNORE_CASE,
    )

    fun supplement(turns: List<Turn>, facts: List<Fact>): List<Fact> {
        val ordered = turns.sortedBy { it.startMs }
        val positions = ordered.indices.associateBy { ordered[it].id }
        val candidates = ordered.mapIndexed { index, turn ->
            if (turn.overlap || turn.text.length > 180) null
            else extract(turn, ordered.getOrNull(index + 1))?.takeUnless {
                it.review || (it.due != null && !supportedDue.matches(it.due))
            }
        }
        val result = facts.map { fact ->
            if (fact.type == FactType.POINT) return@map fact
            val unclearOwner = fact.owner?.let(::invalidOwner) == true
            val last = fact.evidence.mapNotNull(positions::get).maxOrNull()
            val conflict = last?.let { dispute(fact, it, ordered, candidates) }
            if (unclearOwner || conflict != null) fact.copy(
                owner = fact.owner.takeUnless {
                    unclearOwner || conflict?.let(positions::get)?.let { i ->
                        reassignment.containsMatchIn(ordered[i].text.trim())
                    } == true
                },
                due = fact.due.takeUnless { conflict != null },
                evidence = if (conflict == null) fact.evidence else fact.evidence + conflict,
                review = true,
            ) else fact
        }.toMutableList()
        var lastId = facts.maxOfOrNull { it.id } ?: 0L
        for (fact in candidates.filterNotNull()) {
            if (lastId == Long.MAX_VALUE) break
            if (result.any { it.type == fact.type && (it.evidence.any(fact.evidence::contains) || sameWork(it, fact)) }) continue
            val last = positions.getValue(fact.evidence.last())
            if (dispute(fact, last, ordered, candidates) != null) continue
            result += fact.copy(id = ++lastId)
        }
        return result
    }

    private fun invalidOwner(owner: String) = owner.lowercase() in notNames || supportedDue.matches(owner)

    private fun sameWork(a: Fact, b: Fact): Boolean {
        if (a.type != b.type || !a.owner.equals(b.owner, ignoreCase = true)) return false
        if (!a.text.substringBefore(' ').equals(b.text.substringBefore(' '), ignoreCase = true)) return false
        val left = subject(a.text)
        val right = subject(b.text)
        return left.isNotEmpty() && right.isNotEmpty() && (left.containsAll(right) || right.containsAll(left))
    }

    /** Grounding resolves one direct correction. Never guess through interruptions or a second change. */
    private fun dispute(fact: Fact, last: Int, turns: List<Turn>, candidates: List<Fact?>): Long? {
        var adjacent = true
        val topic = subject(fact.text)
        for (i in last + 1 until turns.size) {
            val later = turns[i]
            val line = later.text.trim()
            adjacent = adjacent && i - last <= 3 && later.startMs - turns[last].endMs <= 8_000
            if (Grounding.withdrawsClaim(line, fact.text, immediate = adjacent)) return later.id
            if (adjacent) {
                val reversed = reversal.matchEntire(line)?.groupValues?.get(1)
                if (reversed != null && (reversed.isEmpty() ||
                        reversed.equals(fact.text.substringBefore(' '), ignoreCase = true))) return later.id
                if (fact.type == FactType.ACTION && (dateChange.matches(line) ||
                        reassignment.find(line)?.groupValues?.get(1).equals(fact.text.substringBefore(' '), true))) return later.id
                if (objection.matches(line)) return later.id
            }
            adjacent = adjacent && acknowledgement.matches(line)
            if (candidates[i]?.let { sameWork(fact, it) && it.due != fact.due } == true) return later.id
            if (change.containsMatchIn(line) && subject(line).any(topic::contains)) return later.id
        }
        return null
    }

    private fun extract(turn: Turn, following: Turn?): Fact? {
        val line = turn.text.trim().removeSuffix(".").removeSuffix("।").replace(spaces, " ")
        val hindi = hindiSend.matchEntire(line)?.groupValues
        val agreement = decision.matchEntire(line)
        val named = assigned.matchEntire(line)?.groupValues
        var due: String? = null
        var owner: String? = null
        val body = when {
            agreement != null -> agreement.groupValues[1]
            hindi != null -> {
                if (hindi[1].isNotEmpty() && hindi[3].isNotEmpty()) return null
                due = (hindi[1] + hindi[3]).ifEmpty { null }
                "Send " + hindi[2]
            }
            named != null -> {
                if (invalidOwner(named[1])) return null
                owner = named[1]
                named[2]
            }
            else -> (promise.matchEntire(line) ?: open.matchEntire(line))?.groupValues?.get(1) ?: return null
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
            listOf(turn), owner, due, null, following,
        )
    }

    // A verb can also be the object in "send the draft" or "email an update".
    private fun subject(text: String) = text.lowercase().trimEnd('.', '।', '?').split(' ')
        .filterIndexed { index, word ->
            word !in filler && word !in excluded && (index > 0 || (word !in verbs && word !in decisions))
        }

    private fun words(text: String) = text.split(' ').toSet()
}
