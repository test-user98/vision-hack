package dev.vision.meet

import java.text.Normalizer
import java.util.Locale
import java.util.PriorityQueue

/** Local fixture scoring only. The returned counts never contain speech, identities or timing data. */
internal object ReferenceScore {
    private const val LIMIT = 12_000
    private const val VOICES = 4
    private const val OTHER = VOICES
    private const val UNKNOWN = VOICES + 1

    private data class WordSpan(
        val start: Long, val end: Long, val row: Int, val first: Int, val count: Int, val overlap: Boolean,
    ) {
        val midpoint = start + (end - start) / 2
    }

    fun score(reference: List<Turn>, recognised: List<Turn>) = compare(ordered(reference), null, recognised)

    fun transcriptOnly(text: String, recognised: List<Turn>): Map<String, Long> {
        require(text.isNotBlank() && text.length <= 524_288)
        return compare(emptyList(), text, recognised)
    }

    private fun compare(ref: List<Turn>, transcript: String?, recognised: List<Turn>): Map<String, Long> {
        val hyp = ordered(recognised)
        val vocabulary = mutableMapOf<String, Int>()
        val expected = mutableListOf<Int>()
        val predicted = mutableListOf<Int>()
        val spans = mutableListOf<WordSpan>()
        // No fabricated timestamps or voice assignments for an untimed reference.
        if (transcript != null) appendWords(transcript, expected, vocabulary)
        for (turn in ref) {
            val row = "ABCD".indexOf(turn.speaker?.singleOrNull() ?: ' ')
            require(row >= 0)
            val before = expected.size
            appendWords(turn.text, expected, vocabulary)
            if (expected.size > before) {
                spans += WordSpan(turn.startMs, turn.endMs, row, before, expected.size - before, turn.overlap)
            }
        }
        val labels = mutableMapOf<String, Int>()
        for (turn in hyp) {
            appendWords(turn.text, predicted, vocabulary)
            val label = turn.speaker
            if (!turn.overlap && !label.isNullOrBlank()) labels.getOrPut(label) { labels.size }
        }
        require(expected.size.toLong() * predicted.size <= 64_000_000L)
        val byTime = spans.sortedBy { it.midpoint }
        val overlap = overlapMask(spans, byTime, expected.size)
        val errors = edits(expected.toIntArray(), predicted.toIntArray(), overlap)
        val matrix = attribution(byTime, hyp, labels)
        val overlapping = overlap.count { it }
        val lostInOverlap = errors.overlapDel[predicted.size]
        return buildMap {
            put("ref_words", expected.size.toLong())
            put("hyp_words", predicted.size.toLong())
            put("substitutions", errors.sub[predicted.size].toLong())
            put("deletions", errors.del[predicted.size].toLong())
            put("insertions", errors.ins[predicted.size].toLong())
            put("overlap_ref_words", overlapping.toLong())
            put("overlap_deletions", lostInOverlap.toLong())
            put("solo_ref_words", if (transcript == null) (expected.size - overlapping).toLong() else 0L)
            put("solo_deletions", if (transcript == null) (errors.del[predicted.size] - lostInOverlap).toLong() else 0L)
            put("ref_speakers", spans.map { it.row }.distinct().size.toLong())
            put("hyp_speakers", labels.size.toLong())
            for (row in matrix.indices) for (col in matrix[row].indices) {
                put("speaker_$row$col", matrix[row][col].toLong())
            }
        }
    }

    // Reference intervals are [start, end). Sweep midpoints in time order, writing the mask
    // in edit order. The latest end per voice handles nested rows without counting self-overlap.
    private fun overlapMask(ref: List<WordSpan>, spans: List<WordSpan>, size: Int): BooleanArray {
        val mask = BooleanArray(size)
        val until = LongArray(VOICES)
        var next = 0
        for (word in spans) {
            while (next < ref.size && ref[next].start <= word.midpoint) {
                val turn = ref[next++]
                until[turn.row] = maxOf(until[turn.row], turn.end)
            }
            if (until.indices.any { it != word.row && until[it] > word.midpoint }) {
                mask.fill(true, word.first, word.first + word.count)
            }
        }
        return mask
    }

    private fun ordered(turns: List<Turn>): List<Turn> {
        require(turns.size <= LIMIT && turns.sumOf { it.text.length.toLong() } <= 524_288L)
        require(turns.all { it.startMs >= 0 && it.endMs >= it.startMs && (it.speaker?.length ?: 0) <= 64 })
        return turns.sortedBy { it.startMs }
    }

    // Match tools/score.py's word boundaries. Keep Devanagari vowel marks, apostrophes and decimals.
    private fun appendWords(text: String, output: MutableList<Int>, vocabulary: MutableMap<String, Int>) {
        val points = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .replace('’', '\'').codePoints().toArray()
        val word = StringBuilder()
        fun flush() {
            if (word.isEmpty()) return
            require(output.size < LIMIT)
            output += vocabulary.getOrPut(word.toString()) { vocabulary.size }
            word.setLength(0)
        }
        for ((i, cp) in points.withIndex()) {
            val inside = i > 0 && i < points.lastIndex
            when {
                cp == 0x200c || cp == 0x200d -> continue
                Character.isDigit(cp) -> word.append(Character.digit(cp, 10))
                Character.isLetter(cp) -> word.appendCodePoint(cp)
                cp == '\''.code && inside && Character.isLetter(points[i - 1]) &&
                    Character.isLetter(points[i + 1]) -> word.append('\'')
                cp == '.'.code && inside && Character.isDigit(points[i - 1]) &&
                    Character.isDigit(points[i + 1]) -> word.append('.')
                else -> when (Character.getType(cp).toByte()) {
                    Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK,
                    Character.LETTER_NUMBER, Character.OTHER_NUMBER -> word.appendCodePoint(cp)
                    else -> flush()
                }
            }
        }
        flush()
    }

    private class Row(size: Int) {
        val sub = IntArray(size)
        val del = IntArray(size)
        val ins = IntArray(size)
        val overlapDel = IntArray(size)
        fun cost(j: Int) = sub[j] + del[j] + ins[j]
        fun take(j: Int, from: Row, k: Int) {
            sub[j] = from.sub[k]
            del[j] = from.del[k]
            ins[j] = from.ins[k]
            overlapDel[j] = from.overlapDel[k]
        }
    }

    // Two rows, no per-cell object allocations. Resolve equal edit costs diagonally first.
    private fun edits(ref: IntArray, hyp: IntArray, overlap: BooleanArray): Row {
        var prev = Row(hyp.size + 1)
        var row = Row(hyp.size + 1)
        for (j in 1..hyp.size) prev.ins[j] = j
        for (i in 1..ref.size) {
            row.del[0] = i
            // Count along the same optimal path. Never allocate a quadratic traceback matrix.
            val lost = if (overlap[i - 1]) 1 else 0
            row.overlapDel[0] = prev.overlapDel[0] + lost
            for (j in 1..hyp.size) {
                val difference = if (ref[i - 1] == hyp[j - 1]) 0 else 1
                val diagonal = prev.cost(j - 1) + difference
                val deletion = prev.cost(j) + 1
                val insertion = row.cost(j - 1) + 1
                when {
                    diagonal <= deletion && diagonal <= insertion -> {
                        row.take(j, prev, j - 1)
                        row.sub[j] += difference
                    }
                    deletion <= insertion -> {
                        row.take(j, prev, j)
                        row.del[j]++
                        row.overlapDel[j] += lost
                    }
                    else -> {
                        row.take(j, row, j - 1)
                        row.ins[j]++
                    }
                }
            }
            val tmp = prev
            prev = row
            row = tmp
        }
        return prev
    }

    // Attribution uses time alone, independently of ASR errors. Prediction spans are [start, end).
    private fun attribution(spans: List<WordSpan>, hyp: List<Turn>, labels: Map<String, Int>): Array<IntArray> {
        val matrix = Array(VOICES) { IntArray(UNKNOWN + 1) }
        val counts = Array(labels.size) { IntArray(VOICES) }
        val active = PriorityQueue<Turn>(compareBy { it.endMs })
        var i = 0
        for (word in spans) {
            while (i < hyp.size && hyp[i].startMs <= word.midpoint) active.add(hyp[i++])
            while (active.isNotEmpty() && active.element().endMs <= word.midpoint) active.remove()
            val only = if (active.size == 1 && !word.overlap) active.peek() else null
            val label = only?.takeUnless { it.overlap }?.speaker?.let(labels::get)
            if (label == null) matrix[word.row][UNKNOWN] += word.count
            else counts[label][word.row] += word.count
        }
        val columns = optimalColumns(counts)
        for (k in counts.indices) for (r in 0 until VOICES) matrix[r][columns[k]] += counts[k][r]
        return matrix
    }

    // Each predicted cluster can claim one reference voice, or remain Other. Only 16 masks even
    // with many fragmented clusters. Ties depend on first observation, never the speaker's name.
    private fun optimalColumns(counts: Array<IntArray>): IntArray {
        val states = 1 shl VOICES
        val choice = Array(counts.size) { IntArray(states) { OTHER } }
        var best = IntArray(states) { -1 }.also { it[0] = 0 }
        for (k in counts.indices) {
            val next = best.copyOf()
            for (mask in best.indices) if (best[mask] >= 0) {
                for (r in 0 until VOICES) {
                    val used = mask or (1 shl r)
                    if (used == mask || counts[k][r] == 0) continue
                    val score = best[mask] + counts[k][r]
                    if (score > next[used]) {
                        next[used] = score
                        choice[k][used] = r
                    }
                }
            }
            best = next
        }
        var mask = best.indices.maxBy { best[it] }
        val columns = IntArray(counts.size)
        for (k in counts.indices.reversed()) {
            val r = choice[k][mask]
            columns[k] = r
            if (r != OTHER) mask = mask xor (1 shl r)
        }
        return columns
    }
}
