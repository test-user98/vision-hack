package dev.vision.meet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ReferenceScoreTest {
    private fun word(i: Int, text: String = "hello", label: String? = "A") =
        Turn(i.toLong(), i * 100L, i * 100L + 100, text, label)

    @Test fun wordErrorsUseTimeOrderAndPreserveHindiMarksAndDecimals() {
        val reference = listOf("I’ll", "क्‍षेत्र", "हिंदी", "१२.५०", "चलो", "ठीक", "now")
            .mapIndexed { i, token -> word(i, token) }
        val predicted = listOf(
            Turn(400, 300, 700, "12.50 चलो। ठीक extra NOW", "C"),
            Turn(700, 0, 300, "Ｉ'll, क्षेत्र हिंदी!", "C"),
        )
        val score = ReferenceScore.score(reference.reversed(), predicted)
        assertEquals(7L, score["ref_words"])
        assertEquals(8L, score["hyp_words"])
        assertEquals(1L, score["insertions"])
        assertEquals(0L, score["deletions"])
        assertEquals(0L, score["substitutions"])
        val untimed = ReferenceScore.transcriptOnly(reference.joinToString(" ") { it.text }, predicted)
        assertEquals(score["ref_words"], untimed["ref_words"])
        assertEquals(score["insertions"], untimed["insertions"])
        assertEquals(0L, untimed["ref_speakers"])
        assertEquals(0L, untimed.filterKeys { it.startsWith("speaker_") }.values.sum())
        val untimedDeletion = ReferenceScore.transcriptOnly("one two", listOf(word(0, "one")))
        assertEquals(1L, untimedDeletion["deletions"])
        for (key in listOf("solo_ref_words", "solo_deletions", "overlap_ref_words", "overlap_deletions")) {
            assertEquals(0L, untimedDeletion[key])
        }
        assertThrows(IllegalArgumentException::class.java) { ReferenceScore.transcriptOnly("", predicted) }
        assertEquals(7L, score["speaker_00"])
        assertEquals(1L, ReferenceScore.score(listOf(word(1, "की")), listOf(word(1, "कि")))["substitutions"])
    }

    @Test fun distinguishesSubstitutionDeletionAndInsertion() {
        val ref = listOf("a", "b", "c", "d", "e", "f", "g").mapIndexed { i, text -> word(i, text) }
        val hyp = listOf(Turn(9, 0, 700, "a x c e f y g", "Y"))
        val result = ReferenceScore.score(ref, hyp)
        for (metric in listOf("substitutions", "deletions", "insertions")) assertEquals(1L, result[metric])
        assertEquals(7L, result["speaker_00"])
        assertEquals(7L, ReferenceScore.score(ref, emptyList())["deletions"])
        assertEquals(7L, ReferenceScore.score(emptyList(), hyp)["insertions"])
        assertEquals(1L, result["solo_deletions"])
        assertEquals(0L, result["overlap_deletions"])

        // A's first x meets B's inclusive start. Its second x falls at C's exclusive end.
        // A's nested z cannot overlap its own voice. The two y tokens inherit one midpoint.
        val crossing = listOf(
            Turn(1, 0, 200, "x", "A"), Turn(2, 100, 140, "y y", "B"),
            Turn(3, 200, 300, "x", "A"), Turn(4, 210, 220, "z", "A"),
            Turn(5, 240, 250, "q", "C"),
        )
        val split = ReferenceScore.score(crossing.reversed(), listOf(word(0, "x z q")))
        assertEquals(2L, split["solo_ref_words"])
        assertEquals(4L, split["overlap_ref_words"])
        assertEquals(3L, split["deletions"])
        // A diagonal-first tie matches the later x, deleting the earlier overlapping one.
        assertEquals(3L, split["overlap_deletions"])
        assertEquals(0L, split["solo_deletions"])
        val middle = ReferenceScore.score(crossing, listOf(word(0, "x x q")))
        assertEquals(2L, middle["overlap_deletions"])
        assertEquals(1L, middle["solo_deletions"])
        val missing = ReferenceScore.score(crossing, emptyList())
        assertEquals(4L, missing["overlap_deletions"])
        assertEquals(2L, missing["solo_deletions"])
    }

    @Test fun optimisesAcrossAllVoicesRatherThanTakingTheLargestPairOrMatchingNames() {
        // Hyp A overlaps five reference A and four B, hyp B overlaps four A. Optimal = 8, greedy = 5.
        val ref = (0..12).map { word(it, label = if (it in 5..8) "B" else "A") }
        val result = ReferenceScore.score(ref, listOf(
            Turn(0, 0, 900, "unrelated", "A"), Turn(1, 900, 1300, "text", "B"),
        ))
        assertEquals(4L, result["speaker_00"])
        assertEquals(5L, result["speaker_01"])
        assertEquals(4L, result["speaker_11"])
        assertEquals(0L, result["speaker_10"])
        assertEquals(2L, result["ref_speakers"])
        assertEquals(2L, result["hyp_speakers"])
        assertEquals(35, result.size)
    }

    @Test fun clippedBoundariesGapsCompetingTurnsAndExplicitOverlapAreHandled() {
        val ref = (0..5).map { word(it, label = "D") }
        val result = ReferenceScore.score(ref, listOf(
            Turn(0, 0, 50, "one", "X"),
            Turn(1, 50, 200, "two", "Y"),
            Turn(2, 100, 200, "three", "X"),
            word(2, label = null),
            word(3).copy(overlap = true),
            word(5, label = "Y"),
        ))
        assertEquals(2L, result["speaker_33"])
        assertEquals(4L, result["speaker_35"])
        assertEquals(6L, result.filterKeys { it.startsWith("speaker_") }.values.sum())
    }

    @Test fun fragmentedPredictionsBeyondTwelveClustersStayInOther() {
        val ref = (0..19).map { word(it, label = "ABCD"[it % 4].toString()) }
        val result = ReferenceScore.score(ref, ref.mapIndexed { i, t -> t.copy(speaker = "cluster-$i") })
        assertEquals(20L, result["hyp_speakers"])
        for (row in 0..3) {
            assertEquals(1L, result["speaker_$row$row"])
            assertEquals(4L, result["speaker_${row}4"])
        }
    }

    @Test fun handlesEmptyAndPunctuationOnlyClipsAndBoundsBadData() {
        val empty = ReferenceScore.score(listOf(word(0, "।")), emptyList())
        assertEquals(0L, empty.values.sum())
        val many = listOf(word(0, "word ".repeat(8_001)))
        assertThrows(IllegalArgumentException::class.java) { ReferenceScore.score(many, many) }
        for (invalid in listOf(listOf(word(1, label = "E")), listOf(word(1).copy(endMs = 0)),
            listOf(word(1, "many ".repeat(12_001))))) {
            assertThrows(IllegalArgumentException::class.java) { ReferenceScore.score(invalid, emptyList()) }
        }
    }
}
