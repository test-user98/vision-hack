package dev.vision.meet.speech

import dev.vision.meet.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TimelineTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun codeSwitchKeepsOriginalTextAndAbsoluteWordOffsets() {
        val text = "मैं proposal Tuesday को भेजूँगा।"
        val turn = checkNotNull(timedTurn(
            2, 5_000, 8_000, " $text ",
            arrayOf(" मैं", " pro", "posal", "▁Tuesday", " ", "को", " भेजूँगा", "।"),
            floatArrayOf(0.2f, 0.4f, 0.5f, 1.0f, 1.2f, 1.25f, 1.6f, 1.7f),
        ))
        assertEquals(text, turn.text)
        assertEquals(listOf(5200L, 5400L, 6000L, 6250L, 6600L), turn.wordTimesMs)
        assertEquals(5020L, turn.startMs)
        assertEquals(7020L, turn.endMs)
    }

    @Test fun paddingIsNeverPresentedAsEvidence() {
        val short = checkNotNull(timedTurn(
            1, -240, 280, "हाँ जी", arrayOf(" हाँ", " जी"), floatArrayOf(0.1f, 0.6f),
        ))
        assertEquals(0L, short.startMs)
        assertEquals(280L, short.endMs)
        assertEquals(listOf(0L, 279L), short.wordTimesMs)
        assertNull(timedTurn(2, 340, 280, "tail", emptyArray(), floatArrayOf()))
        assertNull(timedTurn(2, 0, 280, " ", emptyArray(), floatArrayOf()))
    }

    @Test fun mismatchedTokensPreserveOnlyTheUtteranceRange() {
        val expected = Turn(1, 10, 800, "15")
        assertEquals(expected, timedTurn(1, 10, 800, "15", arrayOf("fifteen"), floatArrayOf(0f)))
        assertEquals(expected, timedTurn(1, 10, 800, "15", arrayOf("15"), floatArrayOf(Float.NaN)))
    }

    @Test fun sequentialSpeakersSplitAtRecognisedWordsAndKeepRecurringIdentity() {
        val turns = listOf(
            Turn(1, 0, 2000, "Good morning हाँ बोलो", wordTimesMs = listOf(0, 400, 1000, 1400)),
            Turn(2, 2100, 2700, "Thanks"),
        )
        val result = alignSpeakers(turns, listOf(
            SpeakerSpan(1000, 2000, 0), SpeakerSpan(0, 1000, 7), SpeakerSpan(2100, 2700, 7),
        ))
        assertEquals(listOf("A", "B", "A"), result.map { it.speaker })
        assertEquals(listOf("Good morning", "हाँ बोलो", "Thanks"), result.map { it.text })
        assertEquals(listOf(1L, 2L, 3L), result.map { it.id })
        assertEquals(1000L, result[0].endMs)
        assertEquals(1000L, result[1].startMs)
        assertTrue(result.none { it.overlap })
    }

    @Test fun overlappingCommitmentHasNoGuessedOwner() {
        val result = alignSpeakers(
            listOf(Turn(1, 0, 1500, "I will do this", wordTimesMs = listOf(0, 500, 500, 1000))),
            listOf(SpeakerSpan(0, 1000, 2), SpeakerSpan(500, 1500, 1)),
        )
        assertEquals(listOf("I", "will do", "this"), result.map { it.text })
        assertEquals(listOf("A", null, "B"), result.map { it.speaker })
        assertEquals(listOf(false, true, false), result.map { it.overlap })
        assertEquals(listOf(null, "A,B", null), result.map { it.overlapVoices })
        assertTrue(result.all { it.endMs > it.startMs })
    }

    @Test fun timedOverlapGroupsKeepWordsTogetherAndSplitOnlyWhenParticipantsChange() {
        val turn = Turn(7, 100, 1_700, "yes हाँ wait please", wordTimesMs = listOf(100, 500, 900, 1300))
        val result = alignSpeakers(listOf(turn), listOf(
            SpeakerSpan(900, 1_700, 2), SpeakerSpan(20, 1_700, 7), SpeakerSpan(0, 900, 42),
        ))
        assertEquals(listOf(
            Turn(1, 100, 900, "yes हाँ", overlap = true, wordTimesMs = listOf(100, 500), overlapVoices = "A,B"),
            Turn(2, 900, 1_700, "wait please", overlap = true, wordTimesMs = listOf(900, 1300), overlapVoices = "B,C"),
        ), result)
    }

    @Test fun differentPairsOnOneUntimedLineDoNotCreateAnInventedThreeWayConversation() {
        val turn = Turn(1, 0, 1_000, "yes wait please")
        val spans = listOf(SpeakerSpan(0, 500, 8), SpeakerSpan(50, 950, 2), SpeakerSpan(500, 1_000, 6))
        assertEquals(listOf(turn.copy(overlap = true)), alignSpeakers(listOf(turn), spans))
    }

    @Test fun sustainedGroupLabelsExcludeSequentialAndRepeatedParticipants() {
        val turn = Turn(1, 0, 1_200, "yes wait please")
        val spans = listOf(
            SpeakerSpan(0, 200, 9), // One nearby solo, then three simultaneous voices.
            SpeakerSpan(200, 1_000, 6), SpeakerSpan(300, 800, 1), SpeakerSpan(400, 600, 3),
            SpeakerSpan(500, 700, 6), SpeakerSpan(1_000, 1_200, 2),
        )
        assertEquals(listOf(turn.copy(overlap = true, overlapVoices = "B,C,D")),
            alignSpeakers(listOf(turn), spans.reversed()))
    }

    @Test fun overlapLabelsRequireTheExistingJitterThresholdWithinTheSource() {
        fun label(duration: Long, concurrent: Long) = alignSpeakers(
            listOf(Turn(1, 0, duration, "हाँ")),
            listOf(SpeakerSpan(0, duration + 500, 7), SpeakerSpan(duration - concurrent, duration + 500, 2)),
        ).single()
        for ((duration, threshold) in listOf(1_000L to 80L, 119L to 60L)) {
            val jitter = label(duration, threshold - 1)
            assertTrue(!jitter.overlap)
            assertNull(jitter.overlapVoices)
            val pair = label(duration, threshold)
            assertTrue(pair.overlap)
            assertNull(pair.speaker)
            assertEquals("A,B", pair.overlapVoices)
        }
    }

    @Test fun uncertainSequentialVoicesDoNotImplyOverlap() {
        val turn = Turn(1, 0, 1000, "Monday No")
        assertEquals(listOf(turn), alignSpeakers(listOf(turn), listOf(
            SpeakerSpan(0, 500, 1), SpeakerSpan(500, 1000, 2),
        )))
        assertEquals(listOf(turn), alignSpeakers(listOf(turn), emptyList()))
    }

    @Test fun existingOverlapCannotBecomeAnAttributedPromise() {
        val clip = Turn(9, 0, 900, "I will", speaker = "A", overlap = true, wordTimesMs = listOf(0, 400))
        for (spans in listOf(
            emptyList(),
            listOf(SpeakerSpan(0, 900, -1), SpeakerSpan(0, 900, 0)),
            listOf(SpeakerSpan(0, 900, 0)),
            listOf(SpeakerSpan(0, 400, 0), SpeakerSpan(400, 900, 1)),
        )) {
            assertEquals(listOf(clip.copy(id = 1, speaker = null)),
                alignSpeakers(listOf(clip.copy(overlapVoices = "X,Y")), spans))
        }
        assertEquals(listOf(clip.copy(id = 1, speaker = null, overlapVoices = "A,B")),
            alignSpeakers(listOf(clip), listOf(SpeakerSpan(0, 900, 0), SpeakerSpan(0, 900, 1))))
    }

    @Test fun denserSegmentationIsLimitedToConfirmedGroupRetries() {
        val auto = SherpaSpeakers(temporary.root).config()
        assertEquals(-1, auto.clustering.numClusters)
        assertEquals(0.71f, auto.clustering.threshold, 0f)
        assertEquals(0.4f, auto.segmentation.pyannote.windowShiftRatio, 0f)
        for (count in 2..6) {
            val retry = SherpaSpeakers(temporary.root, count).config()
            assertEquals(count, retry.clustering.numClusters)
            assertEquals(if (count == 2) 0.4f else 0.2f, retry.segmentation.pyannote.windowShiftRatio, 0f)
        }
        assertEquals(auto, SherpaSpeakers(temporary.root).config())
    }

    @Test fun longInvitationCannotAbsorbShortPromiseWithoutTimingEvidence() {
        val turn = Turn(1, 0, 10_000, "Can you share it by Friday? I will.")
        val tagged = alignSpeakers(listOf(turn), listOf(
            SpeakerSpan(0, 9000, 0), SpeakerSpan(9000, 10_000, 1),
        )).single()
        assertNull(tagged.speaker)
        assertTrue(!tagged.overlap)
    }

    @Test fun incidentalCoverageCannotAssignAnEntireTurn() {
        val turn = Turn(1, 0, 10_000, "I will.")
        val output = alignSpeakers(listOf(turn), listOf(SpeakerSpan(9990, 11_000, 3)))
        assertNull(output.single().speaker)
    }

    @Test fun duplicateOrOverlappingDetectionsCannotInflateOneSpeakersCoverage() {
        val turn = Turn(1, 0, 1_000, "I will.")
        val first = SpeakerSpan(0, 200, 5)
        for (next in listOf(first, SpeakerSpan(100, 300, 5))) {
            assertEquals(turn, alignSpeakers(listOf(turn), listOf(next, first)).single())
        }
        val disjoint = listOf(first, SpeakerSpan(600, 800, 5))
        assertEquals(turn.copy(speaker = "A"), alignSpeakers(listOf(turn), disjoint).single())
    }

    @Test fun missingOverlapBeforeBetweenAndAfterWordsKeepsRealIdsAndPcmBounds() {
        val words = listOf(Turn(1, 400, 900, "yes"), Turn(2, 1300, 1600, "हाँ"))
        val spans = listOf(
            SpeakerSpan(-300, 3000, 7), SpeakerSpan(-50, 400, 2),
            SpeakerSpan(900, 1300, 2), SpeakerSpan(1600, 3000, 2),
        )
        val result = alignSpeakers(words, spans, durationMs = 2000)
        assertEquals(listOf(
            Turn(3, 0, 400, "", overlap = true, overlapVoices = "A,B"),
            words[0].copy(speaker = "A"),
            Turn(4, 900, 1300, "", overlap = true, overlapVoices = "A,B"),
            words[1].copy(speaker = "A"),
            Turn(5, 1600, 2000, "", overlap = true, overlapVoices = "A,B"),
        ), result)
        assertEquals(result, alignSpeakers(result, spans, durationMs = 2000))
        val stale = Turn(3, 500, 1300, " ", overlap = true, overlapVoices = "X,Y")
        assertEquals(result, alignSpeakers(words + stale, spans, durationMs = 2000))
    }

    @Test fun gapsSubtractTheUnionOfRecognisedCoverageEvenWithDuplicatedSpeakerDetections() {
        val words = listOf(Turn(1, 200, 700, "yes"), Turn(2, 500, 900, "no"))
        val first = SpeakerSpan(0, 1200, 4)
        val spans = listOf(first, first, SpeakerSpan(0, 500, 8), SpeakerSpan(500, 1200, 8),
            SpeakerSpan(10, 100, 8), SpeakerSpan(0, 1200, -1))
        val result = alignSpeakers(words, spans, durationMs = 1099)
        assertEquals(listOf(
            Turn(3, 0, 200, "", overlap = true, overlapVoices = "A,B"),
            words[0].copy(overlap = true, overlapVoices = "A,B"),
            words[1].copy(overlap = true, overlapVoices = "A,B"),
        ), result)
        assertEquals(result, alignSpeakers(words, spans.reversed(), durationMs = 1099))
    }

    @Test fun simultaneousGroupAndChangingPairsNeverInventAnOwnerOrThreeWayExchange() {
        val spans = listOf(
            SpeakerSpan(0, 400, 9), SpeakerSpan(0, 400, 3), SpeakerSpan(0, 400, 5),
            SpeakerSpan(500, 900, 9), SpeakerSpan(500, 700, 3), SpeakerSpan(700, 900, 5),
        )
        assertEquals(listOf(
            Turn(1, 0, 400, "", overlap = true, overlapVoices = "A,B,C"),
            Turn(2, 500, 900, "", overlap = true),
        ), alignSpeakers(emptyList(), spans, durationMs = 1000))
    }

    @Test fun adjacentSoloVoicesAndSeparateBriefOverlapsAreNotMissingSpeechMarkers() {
        val spans = listOf(
            SpeakerSpan(0, 500, 2), SpeakerSpan(50, 450, 2), SpeakerSpan(500, 1200, 3),
            SpeakerSpan(700, 899, 2), SpeakerSpan(900, 1099, 2), SpeakerSpan(0, 1200, -1),
            SpeakerSpan(1300, 1800, 5), SpeakerSpan(1300, 1800, 3),
        )
        assertTrue(alignSpeakers(emptyList(), spans, durationMs = 1200).isEmpty())
    }

    @Test fun markerInsertionLeavesEveryWordSplitAndEvidenceIdIntact() {
        val turn = Turn(1, 400, 1200, "yes हाँ", wordTimesMs = listOf(400, 800))
        val spans = listOf(SpeakerSpan(0, 800, 2), SpeakerSpan(800, 1200, 7))
        val split = alignSpeakers(listOf(turn), spans)
        val marked = alignSpeakers(listOf(turn), spans + SpeakerSpan(50, 350, 7))
        assertEquals(listOf(1L, 2L), split.map { it.id })
        assertEquals(listOf(Turn(3, 50, 350, "", overlap = true, overlapVoices = "A,B")) + split, marked)
    }

    @Test fun pcmUsesLittleEndianAcrossBlockBoundariesAndDropsOnlyAnIncompleteSample() {
        val file = temporary.newFile()
        val data = ByteBuffer.allocate(32773).order(ByteOrder.LITTLE_ENDIAN)
        data.putShort(0, Short.MIN_VALUE)
        data.putShort(32766, Short.MAX_VALUE)
        data.putShort(32768, 16384)
        data.putShort(32770, -16384)
        file.writeBytes(data.array())
        val audio = readPcm(file)
        assertEquals(16386, audio.size)
        assertEquals(-1f, audio[0], 0f)
        assertEquals(32767f / 32768, audio[16383], 0f)
        assertEquals(0.5f, audio[16384], 0f)
        assertEquals(-0.5f, audio[16385], 0f)
    }
}
