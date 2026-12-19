package dev.vision.meet.notes

import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Turn

/** Cheap, conservative checks on a candidate. Lexical overlap cannot prove semantic entailment. */
internal object Grounding {
    private val withdrawal = Regex(
        """\b(drop(?:ped|ping)?|reject(?:ed)?|scrap(?:ped)?|cancel(?:led|ed)?|withdrawn?|forget (?:that|it)|ruled out|chh?odo)\b|छोड़ो|रद्द|हटा दो|ड्रॉप""",
        RegexOption.IGNORE_CASE,
    )
    private val refusal = Regex(
        """\b(?:cannot|can['’]t|won['’]t|will (?:not|never)|shall not|declined|refused)\b|nahi+n? (?:kar|bhej)|नहीं (?:कर|भेज|बना)""",
        RegexOption.IGNORE_CASE,
    )
    private val firstPerson = Regex(
        """\bi(?:['’]ll| will| am going to| can take| shall)\b|\bmai[n]?\b|मैं|(?:कर|भेज|बना|ले) (?:दूंगा|दूँगा|दूँगी|दूंगी|लूंगा|लूँगा)""",
        RegexOption.IGNORE_CASE,
    )
    private val tentative = Regex(
        """\b(?:maybe|perhaps|could|might|suggest|propose|what if|consider|should we|can we|let['’]s|shayad)\b|शायद|सुझाव|क्या हम""",
        RegexOption.IGNORE_CASE,
    )
    private val agreed = Regex(
        """\b(?:agreed|approved|decided|confirmed|finali[sz]ed|locked|go ahead|go with|yes|okay|done|the decision is|works for me)\b|तय|पक्का|मंज़ूर|ठीक है""",
        RegexOption.IGNORE_CASE,
    )
    private val actionCue = Regex(
        """\b(?:will|shall|should|must|need(?:s)? to|to do|follow up)\b|चाहिए|करना है""",
        RegexOption.IGNORE_CASE,
    )
    private val dateWords = Regex(
        """\b(?:today|tomorrow|tonight|week|month|eod|noon|jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?|[0-3]?\d(?:st|nd|rd|th)|[0-3]?\d[/-][01]?\d(?:[/-]\d{2,4})?)\b""",
    )
    private val singleId = Regex("""(?:speaker\s*)?([a-z])""", RegexOption.IGNORE_CASE)
    private val number = Regex("""[0-9]+(?:[.][0-9]+)?""")
    private val english = Regex("[a-z]{3,}")
    private val stopWords = setOf(
        "the", "and", "for", "they", "are", "she", "will", "has", "was", "with",
        "this", "that", "should", "agreed", "team", "discussed", "decision", "from",
    )
    private val days = mapOf(
        "monday" to "सोमवार", "tuesday" to "मंगलवार", "wednesday" to "बुधवार",
        "thursday" to "गुरुवार", "friday" to "शुक्रवार", "saturday" to "शनिवार", "sunday" to "रविवार",
    )
    private val weekday = Regex("""\b(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""")
    // Accept only a short correction with no new subject. "Actually the budget meeting is Friday"
    // cannot change an earlier report deadline, even when it came from the same voice.
    private val revision = Regex(
        """(?:(?:actually|correction|change it to|instead|no) (?:by |on )?(${weekday.pattern})|(${weekday.pattern}) instead)(?: instead| को)?""",
    )

    fun withdrawn(text: String): Boolean = withdrawal.containsMatchIn(text)

    fun withdrawsClaim(reply: String, claim: String, immediate: Boolean = false): Boolean {
        if (!withdrawn(reply)) return false
        val words = normalise(reply)
        val sameSubject = english.findAll(normalise(claim)).any {
            it.value !in stopWords && it.value !in setOf("offer", "give", "send", "make", "plan") &&
                it.value in words
        }
        return sameSubject || (immediate && Regex("""\b(?:it|that|this)\b|इसे|इसको|छोड़ो""").containsMatchIn(words))
    }

    fun validate(
        id: Long,
        type: FactType,
        text: String,
        source: List<Turn>,
        proposedOwner: String?,
        proposedDue: String?,
        old: Fact?,
        following: Turn?,
    ): Fact? {
        val latest = source.last().text
        if (type != FactType.POINT &&
            (withdrawn(latest) || refusal.containsMatchIn(latest) || latest.trimEnd().endsWith('?'))) return null
        if (type != FactType.POINT) {
            val proposal = source.indexOfLast { tentative.containsMatchIn(it.text) || '?' in it.text }
            if (proposal >= 0 && source.drop(proposal + 1).none {
                agreed.containsMatchIn(it.text) || (type == FactType.ACTION &&
                    (firstPerson.containsMatchIn(it.text) || actionCue.containsMatchIn(it.text)))
            }) return null
        }

        val transcript = normalise(source.joinToString(" ") { it.text })
        val claim = normalise(text)
        val support = transcript + " " + normalise(old?.text.orEmpty())
        val numbers = number.findAll(support).map { it.value }.toSet()
        if (number.findAll(claim).any { it.value !in numbers }) return null
        val anchors = english.findAll(claim).map { it.value }.filterNot { it in stopWords }.toSet()
        val matched = anchors.count { word ->
            word in support || when (word) {
                "send" -> "भेज" in support || "bhej" in support
                "check" -> "जाँच" in support || "जांच" in support || "चेक" in support
                else -> false
            }
        }
        val linked = matched > 0
        // Pure Hindi may have no shared English words. Keep that translation for human review.
        if (!linked && support.none { it in '\u0900'..'\u097f' }) return null

        var review = !linked || matched * 3 < anchors.size * 2 || source.any { it.overlap } || old?.review == true
        if (type == FactType.DECISION && source.none { agreed.containsMatchIn(it.text) }) review = true
        if (type == FactType.ACTION && old == null &&
            source.none { firstPerson.containsMatchIn(it.text) || actionCue.containsMatchIn(it.text) }) review = true
        var refs = (old?.evidence.orEmpty() + source.map { it.id }).distinct()
        if (type != FactType.ACTION) {
            return Fact(id, type, text, refs, review = review)
        }

        val first = source.filter { firstPerson.containsMatchIn(it.text) && !refusal.containsMatchIn(it.text) }
        val speakers = first.map { it.speaker }.distinct()
        val speaker = speakers.singleOrNull()?.takeIf { first.none { t -> t.overlap } }
        val ownerId = proposedOwner?.let { singleId.matchEntire(it)?.groupValues?.get(1) }
        val owner = when {
            proposedOwner == null && first.isEmpty() -> old?.owner
            proposedOwner == null || ownerId != null -> when {
                speaker != null && (ownerId == null || ownerId.equals(speaker, true)) -> "Speaker $speaker"
                else -> { review = true; null }
            }
            proposedOwner == old?.owner -> proposedOwner
            proposedOwner.length <= 60 && supportedName(proposedOwner, source) -> proposedOwner
            else -> { review = true; null }
        }
        // The generator may only cite the promise, missing a speaker's immediate correction.
        // A date change can never be taken from a bystander, a question or an overlap.
        val correction = following?.takeIf {
            !it.overlap && it.speaker != null && it.speaker == source.last().speaker &&
                it.startMs - source.last().endMs in 0L..8_000L && '?' !in it.text &&
                revision.matches(normalise(it.text))
        }
        val due = when {
            proposedDue == null -> null
            normalise(proposedDue) in days && correction != null &&
                supportedDate(proposedDue, source) -> {
                refs = (refs + correction.id).distinct()
                weekday.find(normalise(correction.text))?.value?.replaceFirstChar { it.uppercase() }
            }
            proposedDue == old?.due && weekday.find(transcript) == null -> proposedDue
            proposedDue.length > 60 || !supportedDate(proposedDue, source) -> { review = true; null }
            else -> days.entries.firstOrNull { it.value == proposedDue }?.key
                ?.replaceFirstChar { it.uppercase() } ?: proposedDue
        }
        if (proposedDue == null && old?.due != null) review = true
        return Fact(id, type, text, refs, owner, due, review)
    }

    private fun supportedName(name: String, source: List<Turn>): Boolean {
        val assignment = Regex(
            """(?<!\p{L})${Regex.escape(name)}\s+(?:will|shall|to|agreed|is responsible|karega|karegi|करेगा|करेगी|भेजेगा|भेजेगी)\b""",
            RegexOption.IGNORE_CASE,
        )
        return source.any {
            !it.overlap && '?' !in it.text && assignment.containsMatchIn(it.text) &&
                !refusal.containsMatchIn(it.text)
        }
    }

    private fun supportedDate(date: String, source: List<Turn>): Boolean {
        val candidate = normalise(date)
        if (candidate == "kal" || candidate == "कल") return false
        val spoken = source.joinToString(" ") { normalise(it.text) }
        val lastDay = weekday.findAll(spoken).lastOrNull()?.value
        if (lastDay != null && weekday.containsMatchIn(candidate) && lastDay !in candidate) return false
        val looksLikeDate = weekday.containsMatchIn(candidate) || dateWords.containsMatchIn(candidate)
        return looksLikeDate && " $candidate " in " $spoken "
    }

    private fun normalise(input: String): String {
        var normal = input.lowercase().map { c -> c.digitToIntOrNull()?.digitToChar() ?: c }.joinToString("")
        for ((en, hi) in days) normal = normal.replace(hi, en)
        return normal.replace(Regex("""(?<!\d)\.|\.(?!\d)|[,;:!?।]"""), " ")
            .replace(Regex("""\s+"""), " ").trim()
    }
}
