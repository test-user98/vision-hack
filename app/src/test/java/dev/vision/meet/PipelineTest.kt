package dev.vision.meet

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PipelineTest {
    @get:Rule val temporary = TemporaryFolder()

    private val raw = Turn(1, 0, 100, "I will send the proposal.")
    private val labelled = raw.copy(id = 9, speaker = "B")
    private val action = Fact(1, FactType.ACTION, "Send the proposal", listOf(9L), "Speaker B")

    private inner class Fixture {
        val file = temporary.newFile().apply { writeBytes(ByteArray(3200)) }
        val samples = mutableListOf<Short>()
        val stages = mutableListOf<String>()
        val updates = mutableListOf<Update>()
        val labels get() = updates.filter { it.kind == Update.Kind.LABEL }.map { it.turn }
        val facts get() = updates.mapNotNull { it.fact }
        var speechReady = true
        var notesReady = true
        var failDecoder = false
        var draft = "I will"
        var clockMs = 0L
        var classify: () -> List<Turn> = { listOf(labelled) }
        var extract: (List<Turn>) -> List<Fact> = { listOf(action) }

        val pipeline = Pipeline(
            speech = object : SpeechEngine {
                override fun available() = speechReady
                override fun start(onPartial: (String) -> Unit, onTurn: (Turn) -> Unit): StreamingSpeech {
                    stages.add("start")
                    clockMs += 37L
                    return object : StreamingSpeech {
                        override fun accept(samples: ShortArray) {
                            if (failDecoder) error("private audio detail")
                            this@Fixture.samples.addAll(samples.asList())
                            onPartial(draft)
                        }
                        override fun finish() {
                            stages.add("finish")
                            onTurn(raw)
                        }
                        override fun close() { stages.add("close") }
                    }
                }
            },
            speakers = object : SpeakerEngine {
                override fun available() = true
                override fun label(pcm: File, turns: List<Turn>): List<Turn> {
                    stages.add("label")
                    assertEquals(file, pcm)
                    assertEquals(listOf(raw), turns)
                    return classify()
                }
            },
            notes = object : NotesEngine {
                override fun available() = notesReady
                override suspend fun generate(turns: List<Turn>, startedAt: Long): List<Fact> {
                    stages.add("notes")
                    assertEquals(123L, startedAt)
                    return extract(turns)
                }
            },
            now = { clockMs },
            emit = { updates.add(it) },
        )

        suspend fun replay() = pipeline.run(file, 123L) { true }

        fun timing(code: String) = updates.filter { it.kind == Update.Kind.TRACE && it.text == code }
            .map { it.value }

        fun assertWarned(event: String) {
            assertTrue(updates.any { it.kind == Update.Kind.TRACE && it.text == event })
            assertTrue(updates.any { it.kind == Update.Kind.WARNING })
        }
    }

    @Test fun warmDecoderCanStartBeforeMicFileAndReadTheFirstTwentyMillisecondFrame() = runTest {
        for (fileExists in listOf(true, false)) {
            val f = Fixture()
            if (fileExists) f.file.writeBytes(ByteArray(0)) else assertTrue(f.file.delete())
            var stopped = false
            launch(start = CoroutineStart.UNDISPATCHED) {
                delay(20)
                f.file.writeBytes(ByteArray(640))
            }
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                f.pipeline.run(f.file, 123L) { stopped }
            }
            delay(21)
            assertEquals(320, f.samples.size)
            assertEquals(listOf(37L), f.timing("STT_LOAD_MS"))
            assertEquals(listOf(0L), f.timing("STT_START_LAG_MS"))
            assertEquals(listOf(20L), f.timing("FIRST_INPUT_MS"))
            // Once the first caption arrives, stop waking up at the faster rate.
            f.file.appendBytes(ByteArray(640))
            delay(30)
            assertEquals(320, f.samples.size)
            stopped = true
            job.join()
            assertEquals(640, f.samples.size)
        }
    }

    @Test fun missingLiveFileTimesOutAndReleasesTheDecoderWithoutCreatingAudio() = runTest {
        val f = Fixture()
        assertTrue(f.file.delete())
        f.pipeline.run(f.file, 123L) { false }
        f.assertWarned("STT_FAILED")
        assertFalse(f.file.exists())
        assertTrue(f.timing("FIRST_INPUT_MS").isEmpty())
        assertEquals(listOf("start", "close"), f.stages)
    }

    @Test fun firstInputIsSubmittedAudioAtFirstNonblankPartialOrCommitNotEntireBacklog() = runTest {
        for (hasDraft in listOf(true, false)) {
            val f = Fixture()
            f.file.writeBytes(ByteArray(6400))
            if (!hasDraft) f.draft = " "
            var stopped = false
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                f.pipeline.run(f.file, 123L) { stopped }
            }
            assertEquals(listOf(200L), f.timing("STT_START_LAG_MS"))
            stopped = true
            job.join()
            assertEquals(listOf(if (hasDraft) 100L else 200L), f.timing("FIRST_INPUT_MS"))
        }
    }

    @Test fun liveDecoderFollowsWriterThenDrainsTailBeforeLabellingAndNotes() = runTest {
        val f = Fixture()
        val pcm = ShortArray(3323) { (it * 823 - 32768).toShort() }
        val bytes = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asShortBuffer().put(pcm)
        // The writer pauses in the middle of sample 1,601.
        f.file.writeBytes(bytes.array().copyOfRange(0, 3201))
        var stopped = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            f.pipeline.run(f.file, 123L) { stopped }
        }
        assertEquals(1600, f.samples.size)
        assertTrue(f.updates.any { it.kind == Update.Kind.PARTIAL && it.text == "I will" })
        assertEquals(listOf("start"), f.stages)
        f.file.appendBytes(bytes.array().copyOfRange(3201, bytes.capacity()))
        stopped = true
        job.join()
        assertArrayEquals(pcm, f.samples.toShortArray())
        assertEquals(listOf("start", "finish", "close", "label", "notes"), f.stages)
        assertEquals(listOf(labelled), f.labels)
        assertEquals(listOf(action), f.facts)
        val important = setOf(Update.Kind.TURN, Update.Kind.LABEL, Update.Kind.FACT)
        assertEquals(important.toList(), f.updates.map { it.kind }.filter { it in important })
    }

    @Test fun recoveryDropsOnlyTheTornByteAndSuppressesStaleLiveDrafts() = runTest {
        val f = Fixture()
        val original = byteArrayOf(0, -128, -1, 127, 1, 0, 42)
        f.file.writeBytes(original)
        f.replay()
        assertArrayEquals(shortArrayOf(Short.MIN_VALUE, Short.MAX_VALUE, 1), f.samples.toShortArray())
        assertArrayEquals(original, f.file.readBytes())
        assertFalse(f.updates.any { it.kind == Update.Kind.PARTIAL })
        assertEquals(listOf(37L), f.timing("STT_LOAD_MS"))
        assertTrue(f.timing("STT_START_LAG_MS").isEmpty())
        assertTrue(f.timing("FIRST_INPUT_MS").isEmpty())
        assertTrue(f.updates.any { it.kind == Update.Kind.TRACE && it.text == "STT_REPLAY_MS" })
    }

    @Test fun missingSpeechModelNeverOpensDecoderOrPublishesInventedText() = runTest {
        val f = Fixture().apply { speechReady = false }
        f.replay()
        f.assertWarned("STT_SKIPPED")
        assertTrue(f.stages.isEmpty())
        assertTrue(f.updates.none { it.turn != null || it.fact != null })
    }

    @Test fun failedDecoderReleasesResourcesAndKeepsAudioAndErrorDetailsPrivate() = runTest {
        val f = Fixture().apply { failDecoder = true }
        val saved = f.file.readBytes()
        f.replay()
        f.assertWarned("STT_FAILED")
        assertEquals(listOf("start", "close"), f.stages)
        assertArrayEquals(saved, f.file.readBytes())
        assertFalse(f.updates.any { it.text.contains("private audio detail") })
        assertTrue(f.facts.isEmpty())
    }

    @Test fun cancellingAnOpenRecordingClosesWithoutPretendingItWasSealed() = runTest {
        val f = Fixture()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            f.pipeline.run(f.file, 123L) { false }
        }
        job.cancelAndJoin()
        assertEquals(listOf("start", "close"), f.stages)
        assertTrue(f.updates.none { it.kind == Update.Kind.WARNING || it.fact != null })
    }

    @Test fun missingOrFailedNotesRetainSpeakerTranscript() = runTest {
        for (ready in listOf(false, true)) {
            val f = Fixture().apply {
                notesReady = ready
                extract = { error("generation failed") }
            }
            f.replay()
            f.assertWarned(if (ready) "NOTES_FAILED" else "NOTES_SKIPPED")
            assertEquals(listOf(labelled), f.labels)
            val recovered = f.facts.single()
            assertTrue(recovered.review)
            assertEquals(action.text, recovered.text)
            assertEquals(action.evidence, recovered.evidence)
            assertTrue(f.timing("NOTES_MS").isEmpty())
        }
    }

    @Test fun failedSpeakerPassRetainsTranscriptAndRequiresReviewOfUnknownOwner() = runTest {
        val f = Fixture().apply {
            classify = { error("clustering unavailable") }
            extract = { turns -> listOf(action.copy(evidence = listOf(turns.single().id))) }
        }
        f.replay()
        f.assertWarned("SPEAKER_FAILED")
        assertNull(f.labels.single()?.speaker)
        assertEquals(listOf(raw), f.labels)
        assertTrue(f.facts.single().review)
    }

    @Test fun discardOnlyInvalidCitationsAndEveryAmbiguousId() = runTest {
        for (bad in listOf(
            action.copy(id = 2, evidence = emptyList()),
            action.copy(id = 2, evidence = listOf(labelled.id, raw.id)),
            action.copy(id = 2, evidence = listOf(labelled.id, labelled.id)),
            action.copy(id = 2, text = " "),
            action.copy(id = -1),
        )) {
            val f = Fixture().apply { extract = { listOf(action, bad) } }
            f.replay()
            assertEquals(listOf(action), f.facts)
            assertEquals(listOf(1L), f.timing("INVALID_FACT_COUNT"))
            assertEquals(listOf(labelled), f.labels)
        }
        val f = Fixture().apply { extract = { listOf(action, action.copy(text = "Duplicate ID")) } }
        f.replay()
        f.assertWarned("NOTES_FAILED")
        assertTrue(f.facts.isEmpty())
        assertEquals(listOf(2L), f.timing("INVALID_FACT_COUNT"))
    }

    @Test fun completeLabelsAreMarkedBeforeEvenAFailedNotesPass() = runTest {
        val f = Fixture()
        f.extract = {
            assertEquals(listOf(labelled), f.labels)
            val marker = f.updates.single { it.kind == Update.Kind.LABELS_COMPLETE }
            assertEquals(1L, marker.value)
            assertTrue(f.updates.indexOf(marker) > f.updates.indexOfLast { it.kind == Update.Kind.LABEL })
            error("synthetic")
        }
        f.replay()
        f.assertWarned("NOTES_FAILED")
    }

    @Test fun overlapOrUnsupportedOwnershipTriggersReviewEvenWithValidIds() = runTest {
        val uncertain = Turn(10, 105, 180, "Actually Tuesday", overlap = true)
        val f = Fixture().apply {
            classify = { listOf(labelled, uncertain) }
            extract = { turns ->
                assertEquals(listOf(labelled, uncertain), turns)
                listOf(
                    action,
                    action.copy(id = 2, evidence = listOf(9L, 10L)),
                    action.copy(id = 3, owner = "Speaker C"),
                    action.copy(id = 4, review = true),
                )
            }
        }
        f.replay()
        assertEquals(listOf(false, true, true, true), f.facts.map { it.review })
        assertEquals(listOf("REVIEW_OVERLAP", "REVIEW_OWNER", "REVIEW_ACTION"),
            f.updates.filter { it.kind == Update.Kind.TRACE && it.text.startsWith("REVIEW_") }
                .map { it.text })
    }

    @Test fun emptyEvidenceIsACompletedCheckWithAnIntactTranscript() = runTest {
        val f = Fixture().apply { extract = { emptyList() } }
        f.replay()
        assertTrue(f.updates.any { it.kind == Update.Kind.TRACE && it.text == "NO_SUPPORTED_NOTES" })
        assertFalse(f.updates.any { it.kind == Update.Kind.WARNING })
        assertEquals(listOf(labelled), f.labels)
        assertTrue(f.facts.isEmpty())
    }

    @Test fun overlapGapsRemainPlayableWithoutAddingALineToThePromptOrEvidence() = runTest {
        val marker = Turn(12, 100, 500, "", overlap = true, overlapVoices = "B,C")
        for (badCitation in listOf(false, true)) {
            val f = Fixture()
            f.file.writeBytes(ByteArray(16_000))
            f.classify = { listOf(labelled, marker) }
            f.extract = { spoken ->
                assertEquals(listOf(labelled), spoken)
                listOf(if (badCitation) action.copy(evidence = listOf(marker.id)) else action)
            }
            f.replay()
            assertEquals(listOf(labelled, marker), f.labels)
            if (badCitation) {
                f.assertWarned("NOTES_FAILED")
                assertTrue(f.facts.isEmpty())
            } else assertEquals(listOf(action), f.facts)
        }
    }
}
