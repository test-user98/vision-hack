package dev.vision.meet.speech

import dev.vision.meet.Turn
import kotlin.math.roundToLong

private val WORD = Regex("""\S+""")

/** The recognizer resets token times at each endpoint. File offsets remain absolute. */
internal fun timedTurn(
    id: Long, originMs: Long, endMs: Long, rawText: String,
    tokens: Array<String>, timestamps: FloatArray,
): Turn? {
    val text = rawText.trim()
    val floor = originMs.coerceAtLeast(0L)
    if (text.isEmpty() || endMs <= floor) return null
    val fallback = Turn(id, floor, endMs, text)
    if (timestamps.isEmpty() || tokens.size != timestamps.size) return fallback

    // Reconstruct the space-delimited words exactly. If byte fallback or text
    // normalisation changed the boundaries, retain only utterance-level evidence.
    val times = mutableListOf<Long>()
    val rendered = StringBuilder()
    var atSpace = true
    for ((i, token) in tokens.withIndex()) {
        val time = timestamps[i]
        if (!time.isFinite() || time < 0f || (i != 0 && time < timestamps[i - 1])) return fallback
        for (character in token) {
            val space = character == '▁' || character.isWhitespace()
            if (atSpace && !space) {
                times.add((originMs + (time * 1000).roundToLong()).coerceIn(floor, endMs - 1))
            }
            rendered.append(if (space) ' ' else character)
            atSpace = space
        }
    }
    if (times.isEmpty() || rendered.toString().trim() != text) return fallback
    val last = (originMs + (timestamps.last() * 1000).roundToLong()).coerceIn(floor, endMs - 1)
    return fallback.copy(
        startMs = maxOf(floor, times.first() - 180),
        endMs = minOf(endMs, last + 320),
        wordTimesMs = times,
    )
}

internal data class SpeakerSpan(val startMs: Long, val endMs: Long, val speaker: Int)

private data class Attribution(
    val speaker: Int? = null, val overlap: Boolean = false, val participants: Set<Int>? = null,
)

// Spans are sorted by start time. Every member of a group must share the
// same minimum interval, even when the source contains more than two voices.
private fun attribute(from: Long, to: Long, spans: List<SpeakerSpan>): Attribution {
    if (to <= from) return Attribution()
    val minimum = minOf(80L, (to - from + 1) / 2)
    val coverage = mutableMapOf<Int, Long>()
    val coveredUntil = mutableMapOf<Int, Long>()
    val activeUntil = mutableMapOf<Int, Long>()
    val participants = mutableSetOf<Int>()
    var largestGroup = 0
    for (span in spans) {
        if (span.startMs >= to) break
        if (span.endMs <= from) continue
        val start = maxOf(from, span.startMs)
        val end = minOf(to, span.endMs)
        // Overlapping detections of the same voice count once, including nested spans.
        val uncoveredStart = maxOf(start, coveredUntil[span.speaker] ?: start)
        if (end > uncoveredStart) {
            coverage[span.speaker] = (coverage[span.speaker] ?: 0L) + (end - uncoveredStart)
            coveredUntil[span.speaker] = end
        }
        if (end - start < minimum) continue
        activeUntil.entries.removeAll { it.value - start < minimum }
        activeUntil[span.speaker] = maxOf(end, activeUntil[span.speaker] ?: end)
        if (activeUntil.size > 1) {
            participants.addAll(activeUntil.keys)
            largestGroup = maxOf(largestGroup, activeUntil.size)
        }
    }
    if (participants.isNotEmpty()) {
        // A+B followed by B+C is not proof of A+B+C. Without a word
        // boundary that separates them, only the overlap itself is certain.
        return Attribution(overlap = true, participants = participants.takeIf { it.size == largestGroup })
    }
    val best = coverage.maxByOrNull { it.value } ?: return Attribution()
    // A brief interjection may carry the entire promise. Never assign it to the
    // longer speaker when a reliable word boundary for splitting is unavailable.
    val other = coverage.values.sum() - best.value
    val ambiguous = best.value * 3 < to - from || other >= 100 || other * 2 > best.value
    return Attribution(if (ambiguous) null else best.key, false)
}

/** Run before facts are generated. IDs are assigned once after all splits. */
internal fun alignSpeakers(turns: List<Turn>, rawSpans: List<SpeakerSpan>): List<Turn> {
    val spans = rawSpans.filter { it.endMs > it.startMs && it.speaker >= 0 }
        .sortedBy { it.startMs }
    val names = spans.map { it.speaker }.distinct().mapIndexed { i, voice ->
        voice to if (i < 26) ('A' + i).toString() else (i + 1).toString()
    }.toMap()
    // Use the same first-appearance order as solo lines, independent of cluster IDs.
    fun Attribution.labels() = participants?.let { group ->
        names.filterKeys { it in group }.values.joinToString(",")
    }
    val output = mutableListOf<Turn>()
    for (turn in turns) {
        val local = spans.filter { it.startMs < turn.endMs && it.endMs > turn.startMs }
        val times = turn.wordTimesMs
        val words = WORD.findAll(turn.text).map { it.range.first }.toList()
        val timed = times.isNotEmpty() && times.size == words.size &&
            times.first() >= turn.startMs && times.last() < turn.endMs &&
            times.zipWithNext().all { (a, b) -> a <= b }
        // A pre-existing overlap flag applies to the entire turn. Keep it even
        // if this pass cannot corroborate which voices were speaking together.
        if (turn.overlap || !timed || local.map { it.speaker }.distinct().size <= 1) {
            val tag = attribute(turn.startMs, turn.endMs, local)
            output.add(turn.copy(
                id = output.size + 1L, speaker = if (turn.overlap) null else tag.speaker?.let { names[it] },
                overlap = turn.overlap || tag.overlap, overlapVoices = tag.labels(),
            ))
            continue
        }

        // Several pieces (even whole words) can share the same encoder frame.
        // Attribute them together, then merge adjacent runs with identical tags.
        var i = 0
        var first = 0
        var previous: Attribution? = null
        fun emit(until: Int, tag: Attribution) {
            val end = words.getOrNull(until) ?: turn.text.length
            output.add(turn.copy(
                id = output.size + 1L,
                startMs = if (first == 0) turn.startMs else times[first],
                endMs = times.getOrNull(until) ?: turn.endMs,
                text = turn.text.substring(words[first], end).trimEnd(),
                speaker = tag.speaker?.let { names[it] }, overlap = tag.overlap,
                overlapVoices = tag.labels(),
                wordTimesMs = times.subList(first, until).toList(),
            ))
        }
        while (i < times.size) {
            val groupStart = i
            val start = times[i]
            do { i++ } while (i < times.size && times[i] == start)
            val end = minOf(start + 500, times.getOrNull(i) ?: turn.endMs)
            val current = attribute(start, end, local)
            if (previous != null && previous != current) {
                emit(groupStart, previous)
                first = groupStart
            }
            previous = current
        }
        emit(times.size, checkNotNull(previous))
    }
    return output
}
