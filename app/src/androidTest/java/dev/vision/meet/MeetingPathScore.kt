package dev.vision.meet

/** Fixed synthetic 180 second fixture. Slot identities come from the mix, never the diariser. */
internal object MeetingPathScore {
    private val slots = listOf(1, 11, 22, 33, 45, 55, 70, 82, 94, 106, 117, 128, 143, 151, 165)
    private const val SCRIPT = "ABABABABCACBCCB"
    private fun bit(value: Boolean) = if (value) 1L else 0L
    private fun norm(s: String) = s.lowercase().trim().trimEnd('.', '।').replace(Regex("""\s+"""), " ")
    private fun window(turn: Turn): Int {
        val middleMs = turn.startMs + (turn.endMs - turn.startMs) / 2
        return slots.lastOrNull { middleMs >= it * 1000L - 350 } ?: -1
    }

    fun score(detail: Detail): Map<String, Long> {
        val turns = detail.turns
        val byId = turns.associateBy { it.id }
        val groups = turns.filter { !it.overlap && it.text.isNotBlank() && it.speaker != null }.groupBy(::window)
        // A close vote within a slot is ambiguous. Never force an anonymous label from the text.
        val observed = slots.map { sec ->
            val votes = groups[sec].orEmpty().groupBy { it.speaker!! }
                .mapValues { (_, spans) -> spans.sumOf { it.endMs - it.startMs } }
            votes.entries.singleOrNull { it.value > 0 && it.value > votes.values.sum() / 2 }?.key
        }
        val actors = "ABC".map { voice ->
            val sample = observed.filterIndexed { i, _ -> SCRIPT[i] == voice }
            sample.filterNotNull().groupingBy { it }.eachCount().entries
                .singleOrNull { it.value * 2 > sample.size }?.key
        }
        val mapping = actors.map { key -> key?.takeIf { actors.count { v -> v == key } == 1 } }
        val matched = observed.indices.count { i ->
            observed[i] != null && observed[i] == mapping[SCRIPT[i] - 'A']
        }
        val late = mapping[2] != null && observed[slots.indexOf(94)] == mapping[2] &&
            turns.none { it.speaker == mapping[2] && it.startMs < 93_650 }
        val facts = detail.facts
        val summary = SummaryEvidence(turns, detail.feedback)
        fun source(fact: Fact) = fact.evidence.mapNotNull(byId::get)
        fun onlyAt(fact: Fact, vararg expected: Int): Boolean {
            val refs = source(fact)
            return refs.isNotEmpty() && refs.size == fact.evidence.size &&
                refs.all { it.text.isNotBlank() && !it.overlap } &&
                refs.map(::window).distinct() == expected.toList()
        }
        fun sourceText(fact: Fact) = source(fact).joinToString(" ") { it.text.lowercase() }
        val verified = facts.filterNot { it.review }
        val topics = verified.filter { it.type == FactType.POINT && summary.supports(it) }.count {
            val line = norm(it.text)
            val causes = "video" in line && "file" in line && "slow" in line
            val result = "compress" in line && ("reduc" in line || "improv" in line)
            "upload" in line && (causes || result) &&
                source(it).all { t -> window(t) in setOf(1, 11, 22, 33, 45, 55) }
        }
        val decisions = verified.count {
            it.type == FactType.DECISION && onlyAt(it, 106) &&
                norm(sourceText(it)) == "we agreed to use video compression for uploads" &&
                norm(it.text) in setOf("use video compression for uploads", "we agreed to use video compression for uploads",
                    "adopt video compression for uploads", "enable video compression for uploads")
        }
        val dropped = verified.count { f ->
            f.text.contains("discount", true) || source(f).any { window(it) in setOf(70, 82) }
        }
        val actions = facts.filter { it.type == FactType.ACTION }
        val report = actions.singleOrNull {
            norm(it.text) in setOf("send the report", "send report") && onlyAt(it, 128)
        }
        val hitReport = report != null && !report.review && mapping[1] != null &&
            report.owner == "Speaker ${mapping[1]}" && source(report).all { it.speaker == mapping[1] } &&
            report.due.equals("tomorrow", true) && "report" in sourceText(report) && "tomorrow" in sourceText(report)
        val video = actions.singleOrNull {
            norm(it.text) in setOf("post two demo videos", "post 2 demo videos") &&
                (onlyAt(it, 143) || onlyAt(it, 143, 151)) &&
                Regex("""\b(?:two|2) demo videos\b""").containsMatchIn(sourceText(it))
        }
        val isOpen = video != null && video.owner == null
        fun clock(f: Fact) = f.due.orEmpty().lowercase().replace(Regex("""[.\s]"""), "")
        val deadline = video != null && !video.review && clock(video) in setOf("7pm", "7:00pm", "07:00pm") &&
            onlyAt(video, 143, 151) && source(video).all { it.speaker != null && it.speaker == mapping[2] } &&
            dev.vision.meet.notes.SpokenObligations.correction(Hinglish.display(source(video).last().text))
                ?.replace(":00 ", " ")?.equals("7 PM", true) == true
        val stale = actions.count { clock(it) in setOf("6:30pm", "06:30pm", "630pm") }
        val quality = matched == slots.size && late && turns.mapNotNull { it.speaker }.distinct().size == 3 &&
            topics > 0 && topics == facts.count { it.type == FactType.POINT } &&
            dropped == 0 && decisions == 1 && facts.count { it.type == FactType.DECISION } == 1 &&
            actions.size == 2 && hitReport && isOpen && deadline && stale == 0
        return mapOf(
            "quality_ok" to bit(quality), "slots_total" to slots.size.toLong(), "slots_matched" to matched.toLong(),
            "voices_matched" to mapping.count { it != null }.toLong(), "late_join_hit" to bit(late),
            "decisions_hit" to decisions.toLong(), "dropped_hits" to dropped.toLong(),
            "topic_hits" to topics.toLong(), "report_hit" to bit(hitReport),
            "videos_hit" to bit(video != null), "time_hit" to bit(deadline), "open_hit" to bit(isOpen),
            "stale_hits" to stale.toLong(),
        )
    }
}
