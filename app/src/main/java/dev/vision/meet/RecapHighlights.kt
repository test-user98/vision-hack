package dev.vision.meet

import dev.vision.meet.notes.Grounding

private val excerptWord = Regex("""[\p{L}\p{M}\p{N}]+""")
private val smallTalk = (
    "hello hi hey there everyone all morning good afternoon evening thanks thank you for joining " +
        "welcome back how are can hear me we us the a an and is to of it just okay ok yeah yes " +
        "um uh like right so know i this that silence music inaudible ll re much coming " +
        "namaste namaskar aap kaise ho hain sabhi dosto han haan theek hai aur kya baat " +
        "नमस्ते नमस्कार धन्यवाद जी हाँ हां ठीक है हैं सब सभी आप कैसे हो और क्या बात रही दोस्तों"
    ).split(' ').toSet()

/** Display-only readings for review. They never become facts, decisions or assignments. */
internal fun Detail.reviewHighlights(): List<Turn> {
    val sources = turns.associateBy { it.id }
    if (sources.size != turns.size || facts.any { fact ->
            !fact.review && fact.text.isNotBlank() && fact.evidence.isNotEmpty() &&
                fact.evidence.all(sources::containsKey)
        }) return emptyList()

    val proposed = facts.filter { it.review && it.type == FactType.ACTION }
        .flatMapTo(mutableSetOf()) { it.evidence }
    val hint = RunProfile.parse(meeting.profile).hint
    val lines = turns.sortedBy { it.startMs }.mapNotNull { source ->
        val rating = feedback[source.id]
        if (source.text.isBlank() || source.endMs <= source.startMs ||
            rating?.vote == TranscriptVote.DOWN ||
            (rating?.vote == TranscriptVote.CORRECTED && rating.correction.isNullOrBlank())) return@mapNotNull null
        val text = Hinglish.reading(source, hint, rating)
        if (text == source.text) source else source.copy(text = text, wordTimesMs = emptyList())
    }
    val withdrawals = lines.indices.filter { Grounding.withdrawn(lines[it].text) }
    val seen = mutableSetOf<List<String>>()
    // Stable ordering puts source clips for pending tasks ahead of general discussion.
    return lines.indices.sortedBy { lines[it].id !in proposed }.asSequence().mapNotNull { index ->
        val line = lines[index]
        val words = excerptWord.findAll(line.text.lowercase()).map { it.value }
            .filterNot { it in smallTalk }.toList()
        val minimum = if (line.id in proposed) 2 else 3
        if (words.distinct().size < minimum || withdrawals.any { later ->
                later == index || (later > index &&
                    Grounding.withdrawsClaim(lines[later].text, line.text, immediate = later == index + 1))
            } || !seen.add(words)) null else line
    }.take(3).toList()
}
