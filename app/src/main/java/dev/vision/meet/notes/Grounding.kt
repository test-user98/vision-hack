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
        """\b(?:cannot|can['’]t|won['’]t|will (?:not|never)|shall not|declined|refused)\b|(?:nahi+n?|nhi|नहीं|नही) (?:kar|bhej|कर|भेज|बना)""",
        RegexOption.IGNORE_CASE,
    )
    private val deniedAgreement = Regex(
        """\b(?:not|never|(?:did|do|has|have|had|is|are|was|were)n['’]t)\s+(?:yet\s+)?(?:approv(?:e|ed)|agree(?:d)?|confirm(?:ed)?|decid(?:e|ed)|finali[sz](?:e|ed))\b""",
        RegexOption.IGNORE_CASE,
    )
    private val negativeDecision = Regex(
        """\b(?:decided|agreed|decision is)\s+(?:not to|against|to not)\b""", RegexOption.IGNORE_CASE,
    )
    private val excludedTarget = Regex("""\bnot (?:to )?(?:(?:the|an?|our|your|my) )?([a-z]{3,})\b""")
    private val negativeClaim = Regex("""\b(?:not|against|no|avoid|never)\b""", RegexOption.IGNORE_CASE)
    private val increase = Regex("""\b(?:increas(?:e[sd]?|ing)|rais(?:e[sd]?|ing)|hike[sd]?)\b""")
    private val decrease = Regex("""\b(?:decreas(?:e[sd]?|ing)|reduc(?:e[sd]?|ing)|lower(?:s|ed|ing)?|cut(?:s|ting)?)\b""")
    private val conditional = Regex("""\b(?:if|unless|provided that|subject to|only when|agar)\b|अगर|यदि""",
        RegexOption.IGNORE_CASE)
    private val undertaking = Regex("""\b(?:will|shall|must|should)\b|['’]ll\b""", RegexOption.IGNORE_CASE)
    private val personalNeed = Regex("""\bi (?:need|have) to\b""", RegexOption.IGNORE_CASE)
    private val combinedActors = Regex(
        """\b(?:and|or|ya|aur|या|और)\s+[\p{L}\p{M}]+\s+(?:will|shall|must|should)\b""", RegexOption.IGNORE_CASE,
    )
    private val firstPerson = Regex(
        """\bi(?:['’]ll| will| am going to| can take| shall)\b|मैं|(?:कर|भेज|बना|ले) (?:दूंगा|दूँगा|दूँगी|दूंगी|लूंगा|लूँगा)""" +
            """|^\s*main? .+ (?:bhej|kar)(?: d(?:u|oo)ng[ai]|ung[ai])\b""",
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
    // Resolve whole tokens only. A name like Somwari or a longer compound is not a date.
    private val dayAliases = buildMap {
        for ((day, spellings) in mapOf(
            "monday" to "सोमवार मंडे मन्डे मनडे somvar somvaar somwar somwaar",
            "tuesday" to "मंगलवार ट्यूसडे ट्यूजडे ट्यूस्डे ट्यूज़डे ट्युसडे mangalvar mangalvaar mangalwar mangalwaar",
            "wednesday" to "बुधवार वेडनेसडे वेडनसडे वेन्सडे वेनसडे वेडनस्डे budhvar budhvaar budhwar budhwaar",
            "thursday" to "गुरुवार बृहस्पतिवार थर्सडे थर्स्डे थर्जडे guruvar guruvaar guruwar guruwaar brihaspativar brihaspatiwar",
            "friday" to "शुक्रवार फ्राइडे फ़्राइडे फ्रायडे फ़्रायडे shukravar shukravaar shukrawar shukrawaar shukrvar shukrwar",
            "saturday" to "शनिवार सैटरडे सॅटरडे सैटरडै shanivar shanivaar shaniwar shaniwaar",
            "sunday" to "रविवार संडे सन्डे ravivar ravivaar raviwar raviwaar",
        )) for (alias in spellings.split(' ')) put(alias, day)
    }
    private val weekday = Regex("""\b(?:monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""")
    private val competingDays = Regex(
        """${weekday.pattern}\s+(?:or|ya|या|अथवा)\s+(?:next (?:week )?)?${weekday.pattern}""",
    )
    // Accept only a short correction with no new subject. "Actually the budget meeting is Friday"
    // cannot change an earlier report deadline, even when it came from the same voice.
    private val revision = Regex(
        """(?:(?:actually|correction|change it to|instead|no|नहीं|नही|nahin?) (?:by |on )?(${weekday.pattern})|(${weekday.pattern}) instead)(?: instead| को| ko| तक| tak)?""",
    )

    fun withdrawn(text: String): Boolean = withdrawal.containsMatchIn(text)

    private val summaryDate = Regex("""\b(?:(?:next (?:week )?)?${weekday.pattern}|today|tomorrow|tonight)\b""")

    private val summaryNegation = Regex("""n['’]t\b|\b(?:nahi+n?|nhi)\b|नही""", RegexOption.IGNORE_CASE)
    private val assignment = Regex(
        """^(?:[\p{L}]+(?:\s+[\p{Lu}][\p{L}]*)?\s+(?:is\s+|has\s+)?to\s+[\p{L}])|\b(?:assigned to|responsible for|tasked with)\b""",
    )

    private val hypothetical = Regex(
        """\b(?:may|would|possibly|potentially|likely|probably|unlikely|expect(?:ed)?|forecast|predict(?:ed)?|suppose)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** A legacy topic must still qualify as confirmed under the same checks as a new point. */
    fun supportsTopic(text: String, source: List<Turn>, timeline: List<Turn> = emptyList()): Boolean {
        val fact = validate(0, FactType.POINT, text, source, null, null, null, null) ?: return false
        // Narrowing is only for incoming model drafts. Stored links must already be exact.
        return !fact.review && fact.evidence == source.map(Turn::id) &&
            (timeline.isEmpty() || SummaryCoverage(timeline).supported(fact, source))
    }

    private fun negative(s: String) = negativeClaim.containsMatchIn(s) || refusal.containsMatchIn(s) ||
        deniedAgreement.containsMatchIn(s) || summaryNegation.containsMatchIn(s)

    private fun topicEvidence(text: String, source: List<Turn>): Boolean {
        if (source.isEmpty() || source.any { withdrawn(it.text) }) return false
        val negated = negative(text)
        return TopicEvidence.matches(text, source) { negative(it) == negated } &&
            consistentPoint(text, source, emptyList())
    }

    private val discussed = Regex(
        """^(?:we|the team) (?:discussed|talked about) ([a-z]+(?: [a-z]+){1,4})[.]?$""", RegexOption.IGNORE_CASE)
    private val discussionStart = Regex(
        """^(?:(?:so|okay|yeah|yes|right|well)[, ]+)*(?:we|the team) (?:discussed|talked about) """,
        RegexOption.IGNORE_CASE)
    private val tentativeTail = Regex(
        """^\s+(?:and|aur) (?:if|unless|maybe|perhaps|could|we could|agar|shayad)\b""", RegexOption.IGNORE_CASE)

    // The exact discussion of a subject can precede an unrelated hypothetical in one caption.
    // Only keep the explicitly spoken lead. Never use this exception to confirm an outcome.
    private fun statedTopic(text: String, source: List<Turn>): Boolean {
        val topic = discussed.matchEntire(text.trim())?.groupValues?.get(1) ?: return false
        val line = source.singleOrNull()?.text?.trim() ?: return false
        val lead = discussionStart.find(line) ?: return false
        val rest = line.drop(lead.value.length)
        return rest.startsWith(topic, ignoreCase = true) && tentativeTail.containsMatchIn(rest.drop(topic.length))
    }

    private val qualifier = Regex(
        """^(?:if|unless|provided|subject to|only if|when|but|except|no|not|never|without|agar|nahin?|नहीं|अगर)\b""",
        RegexOption.IGNORE_CASE)
    private val revisionLead = Regex("""^(?:correction|actually|instead)[, ]""", RegexOption.IGNORE_CASE)
    private val framingLead = Regex(
        """^(?:if|unless|provided|subject to|only if|assuming|imagine|suppose|for example|agar|अगर)\b|""" +
            """\b(?:say|said|quote|claim|pretend|imagine|example|if|unless|not|never|nahi+n?|नहीं)[\s,:.!?।]*$""",
        RegexOption.IGNORE_CASE)

    // Recognisers sometimes terminate the premise or quotation with an artificial full stop.
    fun qualifiesNext(text: String) = framingLead.containsMatchIn(text.trim())

    // A model can cite a whole exchange for a statement fully supported by one row.
    // Re-evaluate only the cited rows. Never search the meeting for a convenient match.
    private fun singleSupport(id: Long, text: String, source: List<Turn>): Fact? {
        if (source.size !in 2..3 || source.any { withdrawn(it.text) || it.overlap }) return null
        return source.mapIndexedNotNull { index, turn ->
            val prior = source.getOrNull(index - 1)
            if (source.take(index).any { qualifiesNext(it.text) || conditional.containsMatchIn(it.text) ||
                    negative(it.text) || hypothetical.containsMatchIn(it.text) }) return@mapIndexedNotNull null
            if (prior != null && prior.text.trimEnd().lastOrNull() !in setOf('.', '?', '!', '।') &&
                !revisionLead.containsMatchIn(turn.text.trimStart())) return@mapIndexedNotNull null
            if (source.drop(index + 1).any { qualifier.containsMatchIn(it.text.trimStart()) }) return@mapIndexedNotNull null
            validate(id, FactType.POINT, text, listOf(turn), null, null, null, null)?.takeUnless { it.review }
        }.singleOrNull()
    }

    fun consistentPoint(text: String, source: List<Turn>, replies: List<Turn>): Boolean {
        // The topic channel must not bypass owner or correction checks for commitments.
        if (undertaking.containsMatchIn(text) || assignment.containsMatchIn(text)) return false
        val negated = negative(text)
        // Suppress a superseded topic when an adjacent reply contradicts the same subject.
        fun subject(line: String) = english.findAll(line.lowercase()).map { it.value }
            .filterNot { it in stopWords || it == "not" || it == "did" }.toSet()
        val anchors = subject(text)
        if (replies.any { negative(it.text) != negated && subject(it.text).intersect(anchors).size >= 2 }) return false
        val dates = summaryDate.findAll(normalise(text)).map { it.value }.toList()
        if (dates.isEmpty()) return true
        val day = dates.singleOrNull() ?: return false
        if (!supportedDate(day, source)) return false
        return replies.none {
            val correction = normalise(it.text).removePrefix("$day ")
            revision.matches(correction) && weekday.find(correction)?.value != day
        }
    }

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
        if (type == FactType.POINT && !topicEvidence(text, source)) return singleSupport(id, text, source)
        if (type == FactType.ACTION && old == null &&
            SpokenObligations.unsupportedOrder(text, source.first().text)) return null
        val latest = source.last().text
        if (type == FactType.DECISION && source.any { deniedAgreement.containsMatchIn(it.text) }) return null
        if (source.any { negativeDecision.containsMatchIn(it.text) } && !negativeClaim.containsMatchIn(text)) return null
        if (type != FactType.POINT &&
            (withdrawn(latest) || refusal.containsMatchIn(latest) || latest.trimEnd().endsWith('?'))) return null
        if (type != FactType.POINT) {
            val proposal = source.indexOfLast { tentative.containsMatchIn(it.text) || '?' in it.text }
            if (proposal >= 0 && source.drop(proposal + 1).none {
                agreed.containsMatchIn(it.text) || (type == FactType.ACTION &&
                    (firstPerson.containsMatchIn(it.text) || actionCue.containsMatchIn(it.text)))
            }) return null
        }

        if (type == FactType.ACTION && old == null && source.any { SpokenObligations.inTurn(it).isNotEmpty() }) {
            // Never fall back to a bag of words across independently identified obligations.
            return SpokenObligations.resolve(id, text, source, proposedOwner, proposedDue, following)
        }
        val transcript = normalise(source.joinToString(" ") { it.text })
        val claim = normalise(text)
        // Two matching nouns must never make the opposite instruction look verified.
        if (type != FactType.POINT) {
            val up = increase.containsMatchIn(transcript)
            val down = decrease.containsMatchIn(transcript)
            if ((up && !down && decrease.containsMatchIn(claim)) ||
                (down && !up && increase.containsMatchIn(claim))) return null
        }
        val support = transcript + " " + normalise(old?.text.orEmpty())
        val numbers = number.findAll(support).map { it.value }.toSet()
        if (number.findAll(claim).any { it.value !in numbers }) return null
        val anchors = english.findAll(claim).map { it.value }.filterNot { it in stopWords }.toSet()
        // A transcript can mention both the agreed object and the explicitly excluded one.
        // Keep weekday corrections in the date validator, where the final day is checked.
        if (type != FactType.POINT && !negativeClaim.containsMatchIn(claim) &&
            excludedTarget.findAll(transcript).any {
                val target = it.groupValues[1]
                target in anchors && !weekday.matches(target)
            }) return null
        fun matchesIn(content: String) = anchors.count { word ->
            word in content || when (word) {
                "send" -> "भेज" in content || "bhej" in content
                "check" -> "जाँच" in content || "जांच" in content || "चेक" in content
                else -> false
            }
        }
        val matched = matchesIn(support)
        val linked = matched > 0
        // Pure Hindi may have no shared English words. Keep that translation for human review.
        if (type != FactType.POINT && !linked && support.none { it in '\u0900'..'\u097f' }) return null

        val weak = if (type == FactType.POINT) !linked else !linked || matched * 3 < anchors.size * 2
        var review = weak || source.any { it.overlap } || old?.review == true
        val explicitTopic = type == FactType.POINT && statedTopic(text, source)
        if (type == FactType.POINT && !explicitTopic && source.any {
                tentative.containsMatchIn(it.text) || hypothetical.containsMatchIn(it.text) || refusal.containsMatchIn(it.text) ||
                    deniedAgreement.containsMatchIn(it.text) || '?' in it.text
            }) review = true
        if (type == FactType.DECISION && source.none { agreed.containsMatchIn(it.text) }) review = true
        if (type == FactType.ACTION && old == null &&
            source.none { firstPerson.containsMatchIn(it.text) || actionCue.containsMatchIn(it.text) }) review = true
        val dependsOnCondition = source.any { conditional.containsMatchIn(it.text) }
        if (dependsOnCondition && !explicitTopic) review = true
        var refs = (old?.evidence.orEmpty() + source.map { it.id }).distinct()
        if (type != FactType.ACTION) {
            return Fact(id, type, text, refs, review = review)
        }

        // A date in a condition can refer to the condition itself. Two promises in
        // one recognition turn can have different owners. Let the listener resolve both.
        if (dependsOnCondition || source.any {
                (it.speaker == null && personalNeed.containsMatchIn(it.text)) ||
                undertaking.findAll(it.text).take(2).count() > 1 || combinedActors.containsMatchIn(it.text)
            }) {
            return Fact(id, type, text, refs, review = true)
        }

        // A broad model citation may contain other people's assignments. Infer an owner or
        // a deadline only from the rows which actually describe this action.
        val relevant = if (source.size == 1 && old == null) source else source.filter {
            anchors.isNotEmpty() && matchesIn(normalise(it.text)) * 3 >= anchors.size * 2
        }
        // No voice or adjacency can be verified from an earlier batch's fact alone.
        // Preserve its details for review unless the new rows restate the work.
        if (relevant.isEmpty() && old != null) return old.copy(evidence = refs, review = true)
        if (relevant.isEmpty()) review = true
        // A broad citation may contain two complete promises for the same work. Do not join
        // the first person's name to the second person's deadline, even when both words occur.
        val promises = relevant.filter { firstPerson.containsMatchIn(it.text) || actionCue.containsMatchIn(it.text) }
        if (promises.size > 1) return Fact(id, type, text, refs, review = true)
        val supporting = promises.ifEmpty { relevant }
        val first = supporting.filter { firstPerson.containsMatchIn(it.text) && !refusal.containsMatchIn(it.text) }
        val speakers = first.map { it.speaker }.distinct()
        val speaker = speakers.singleOrNull()?.takeIf { first.none { t -> t.overlap } }
        val ownerId = proposedOwner?.let { singleId.matchEntire(it)?.groupValues?.get(1) }
        val owner = when {
            proposedOwner == null && first.isEmpty() -> old?.owner
            proposedOwner == null || ownerId != null -> when {
                speaker != null && (ownerId == null || ownerId.equals(speaker, true)) -> "Speaker $speaker"
                else -> { review = true; null }
            }
            // A name after an "I will" promise can be the recipient. No verified speaker-name map here.
            first.isNotEmpty() -> { review = true; null }
            proposedOwner == old?.owner -> proposedOwner
            proposedOwner.length <= 60 && supportedName(proposedOwner, supporting) -> proposedOwner
            else -> { review = true; null }
        }
        // The generator may only cite the promise, missing a speaker's immediate correction.
        // A date change can never be taken from a bystander, a question or an overlap.
        fun revises(original: Turn, reply: Turn): Boolean {
            if (reply.overlap || original.overlap || reply.speaker == null || reply.speaker != original.speaker ||
                reply.startMs - original.endMs !in 0L..8_000L || '?' in reply.text) return false
            val words = normalise(reply.text)
            if (revision.matches(words)) return true
            // A speaker may repeat the superseded day in “Monday नहीं, Tuesday”.
            val oldDay = weekday.findAll(normalise(original.text)).lastOrNull()?.value ?: return false
            return words.startsWith("$oldDay ") && revision.matches(words.removePrefix("$oldDay "))
        }
        val dates = source.filterIndexed { i, t ->
            t in supporting || (i > 0 && source[i - 1] in supporting && revises(source[i - 1], t))
        }
        val correction = following?.takeIf { source.last() in supporting && revises(source.last(), it) }
        val date = proposedDue?.let { normalise(it).replace(Regex(""" (?:को|तक|ko|tak)$"""), "") }
        val due = when {
            date == null -> null
            weekday.matches(date) && correction != null && supportedDate(date, dates) -> {
                refs = (refs + correction.id).distinct()
                weekday.findAll(normalise(correction.text)).lastOrNull()?.value?.replaceFirstChar { it.uppercase() }
            }
            proposedDue == old?.due && weekday.find(transcript) == null -> proposedDue
            date.length > 60 || !supportedDate(date, dates) -> { review = true; null }
            else -> if (weekday.containsMatchIn(date)) {
                weekday.replace(date) { match -> match.value.replaceFirstChar { it.uppercase() } }
            } else date
        }
        if (proposedDue == null && old?.due != null) review = true
        return Fact(id, type, text, refs, owner, due, review)
    }

    private fun supportedName(name: String, source: List<Turn>): Boolean {
        if (name.lowercase() in setOf("who", "someone", "somebody", "anyone", "we", "they", "team", "you")) return false
        val assignment = Regex(
            """(?<!\p{L})${Regex.escape(name)}\s+(?:will|shall|to|agreed|is responsible|karega|karegi|करेगा|करेगी|भेजेगा|भेजेगी)\b""",
            RegexOption.IGNORE_CASE,
        )
        return source.any {
            !it.overlap && '?' !in it.text && assignment.containsMatchIn(it.text) &&
                !refusal.containsMatchIn(it.text)
        }
    }

    private fun supportedDate(candidate: String, source: List<Turn>): Boolean {
        if (candidate.split(' ').any { it == "kal" || it == "कल" }) return false
        val spoken = source.joinToString(" ") { normalise(it.text) }
        // The last alternative is not an agreement. A later, independently cited choice can resolve it.
        if (weekday.containsMatchIn(candidate) && competingDays.containsMatchIn(spoken)) return false
        val lastDay = weekday.findAll(spoken).lastOrNull()?.value
        val dates = weekday.findAll(candidate).map { it.value }.toList()
        if (dates.isNotEmpty() && dates.singleOrNull() != lastDay) return false
        if (lastDay != null && dates.isNotEmpty() &&
            Regex("""\bnot (?:on |by )?(?:next )?$lastDay\b|\b$lastDay (?:nahi+n?|नहीं|नही)(?!\S)""")
                .containsMatchIn(spoken)) return false
        if (weekday.matches(candidate) && Regex("""\bnext (?:week )?$candidate\b""").containsMatchIn(spoken)) return false
        val looksLikeDate = weekday.containsMatchIn(candidate) || dateWords.containsMatchIn(candidate)
        return looksLikeDate && " $candidate " in " $spoken "
    }

    private fun normalise(input: String): String {
        val normal = java.text.Normalizer.normalize(input.lowercase(), java.text.Normalizer.Form.NFC)
            .map { c -> c.digitToIntOrNull()?.digitToChar() ?: c }.joinToString("")
        return normal.replace(Regex("""(?<!\d)\.|\.(?!\d)|[,;:!?।]"""), " ")
            .trim().split(Regex("""\s+""")).joinToString(" ") { dayAliases[it] ?: it }
            .replace(Regex("""(?<!\S)(?:नेक्स्ट वीक|अगले हफ्ते|अगले हफ़्ते|अगले सप्ताह|agle hafte)(?!\S)"""), "next week")
            .replace(Regex("""(?<!\S)(?:अगले|अगला|agle|agla|नेक्स्ट)(?= ${weekday.pattern})"""), "next")
    }
}
