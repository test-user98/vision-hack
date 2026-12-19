package dev.vision.meet.storage

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Meeting
import dev.vision.meet.Stage
import dev.vision.meet.TranscriptFeedback
import dev.vision.meet.TranscriptVote
import dev.vision.meet.Turn
import dev.vision.meet.outcomeSummary
import dev.vision.meet.ReviewPolicy
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RoomStoreTest {
    private lateinit var db: MinutesDatabase
    private lateinit var store: RoomStore
    private val meeting = Meeting("first", "Store opening", 101L)
    private val turns = listOf(
        Turn(1, 0, 900, "I'll send it Monday", "A", wordTimesMs = listOf(0, 240, 630)),
        Turn(2, 850, 1_420, "Tuesday को", "A", overlap = true)
    )
    private val action = Fact(7, FactType.ACTION, "Send proposal", listOf(2, 1), "Speaker A", review = true)

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, MinutesDatabase::class.java).build()
        store = RoomStore(db)
    }

    @After fun close() = store.close()

    @Test fun checkpointsKeepChildrenAndLateCallbacksCannotUndoResults() = runBlocking {
        store.save(meeting)
        store.append(meeting.id, turns[0])
        store.append(meeting.id, turns[0].copy(text = "late callback"))
        store.save(meeting.copy(durationMs = 900))
        assertEquals(listOf(turns[0]), store.get(meeting.id)!!.turns)

        store.result(meeting.id, turns.reversed(), listOf(action))
        store.save(meeting.copy(stage = Stage.READY, durationMs = 1_420))
        store.append(meeting.id, turns[0].copy(id = 3))
        val detail = store.get(meeting.id)!!
        assertEquals(turns, detail.turns)
        assertEquals(action, detail.facts.single())
        assertEquals(1_420L, detail.meeting.durationMs)

        val pending = action.copy(review = false)
        val confirmed = pending.copy(id = 8, text = "Confirmed action")
        val unrelated = pending.copy(id = 9, text = "Other action", evidence = listOf(2))
        store.result(meeting.id, turns, listOf(pending, confirmed, unrelated))
        store.correct(meeting.id, confirmed)
        val up = TranscriptFeedback(TranscriptVote.UP)
        val down = TranscriptFeedback(TranscriptVote.DOWN)
        val skip = TranscriptFeedback(TranscriptVote.SKIP)
        val fix = TranscriptFeedback(TranscriptVote.CORRECTED, "Private revised words")
        val first = turns.first()
        for (bad in listOf(fix.copy(correction = " "), fix.copy(correction = null),
            fix.copy(correction = "x".repeat(2_001)), up.copy(correction = "Invalid"))) {
            store.rateTurn(meeting.id, first, bad)
        }
        store.rateTurn(meeting.id, first.copy(text = "stale source"), down)
        assertEquals(1, count("feedback")) // Only the confirmed note.
        repeat(2) { store.rateTurn(meeting.id, first, up) }
        assertEquals(2, count("feedback"))
        assertEquals(mapOf(1L to up), store.get(meeting.id)!!.feedback)
        store.rateTurn(meeting.id, first, down)
        store.rateTurn(meeting.id, turns.last(), skip)
        val flagged = store.get(meeting.id)!!
        assertEquals(mapOf(1L to down, 2L to skip), flagged.feedback)
        assertEquals(listOf(pending.copy(review = true), confirmed, unrelated), flagged.facts)
        assertEquals(1L, db.queries().traces(meeting.id).first { it.event == "REVIEW_COUNT" }.value)

        store.rateTurn(meeting.id, first, fix.copy(correction = "x".repeat(2_000)))
        repeat(2) { store.rateTurn(meeting.id, first, fix) }
        for (tap in listOf(up, down, skip)) store.rateTurn(meeting.id, first, tap)
        assertEquals(6, count("feedback"))
        val corrected = store.get(meeting.id)!!
        assertEquals(turns, corrected.turns)
        assertEquals(mapOf(1L to fix, 2L to skip), corrected.feedback)
        assertEquals(flagged.facts, corrected.facts)
        assertFalse(store.diagnostics(meeting.id).any { it.contains("Private") })
        assertEquals(setOf("TRANSCRIPT_UP", "TRANSCRIPT_DOWN", "TRANSCRIPT_SKIP", "TRANSCRIPT_CORRECTED"),
            db.queries().traces(meeting.id).map { it.event }.filter { it.startsWith("TRANSCRIPT_") }.toSet())
    }

    @Test fun invalidCitationsAndFailedReplacementPreservePreviousResult() = runBlocking {
        store.save(meeting)
        store.result(meeting.id, turns, listOf(action))
        val previous = store.get(meeting.id)
        for (invalid in listOf(emptyList(), listOf(41L))) {
            val failure = runCatching {
                store.result(meeting.id, turns, listOf(action.copy(evidence = invalid)))
            }
            assertTrue(failure.isFailure)
        }
        // Duplicate outgoing keys trigger SQLite's constraint inside the transaction.
        val failed = runCatching {
            store.result(meeting.id, turns.map { it.copy(speaker = "B") }, listOf(action, action))
        }
        assertNotNull(failed.exceptionOrNull())
        assertEquals(previous, store.get(meeting.id))
    }

    @Test fun modelProvenanceCommitsOnlyWithItsNewEvidence() = runBlocking {
        store.save(meeting.copy(profile = "cpu", stage = Stage.PROCESSING))
        store.result(meeting.id, turns, listOf(action))
        val before = store.get(meeting.id)!!
        val retry = meeting.copy(profile = "fast/en", stage = Stage.READY)
        val next = turns.map { it.copy(text = "New words") }
        val failure = runCatching {
            store.result(meeting.id, next, listOf(action, action), retry)
        }
        assertTrue(failure.isFailure)
        assertEquals(before, store.get(meeting.id))
        store.result(meeting.id, next, listOf(action), retry)
        assertEquals(retry, store.get(meeting.id)!!.meeting)
        assertEquals(next, store.get(meeting.id)!!.turns)
    }

    @Test fun editsPersistOnRetryWithoutMovingToADifferentSpeaker() = runBlocking {
        store.save(meeting)
        store.result(meeting.id, turns, listOf(action))
        val corrected = action.copy(due = "Tuesday", review = false)
        store.correct(meeting.id, corrected)
        store.correct(meeting.id, corrected)
        store.rename(meeting.id, "A", "Jaya")
        store.result(meeting.id, turns, listOf(action.copy(id = 9)))
        assertEquals(corrected.copy(id = 9), store.get(meeting.id)!!.facts.single())
        assertEquals("Jaya", store.get(meeting.id)!!.names["A"])
        assertEquals(2, count("feedback"))

        store.result(meeting.id, turns.map { it.copy(speaker = "B") }, listOf(action.copy(review = false)))
        val changed = store.get(meeting.id)!!
        assertTrue(changed.facts.single().review)
        assertNull(changed.facts.single().due)
        assertTrue(changed.names.isEmpty())

        // Feedback belongs to the original prediction, even when the edited fields
        // happen to match a later model's changed guess.
        for (prediction in listOf(action.copy(owner = "Jaya"), action.copy(due = "Tuesday"))) {
            store.result(meeting.id, turns, listOf(action))
            store.correct(meeting.id, corrected.copy(owner = "Jaya"))
            val replay = turns.map { it.copy(id = it.id + 10) }
            val conflict = prediction.copy(evidence = listOf(11, 12), review = false)
            val before = store.get(meeting.id)
            val ready = meeting.copy(profile = "recall", stage = Stage.READY)
            assertTrue(runCatching { store.result(meeting.id, replay, listOf(conflict), ready) }.isFailure)
            assertEquals(before, store.get(meeting.id))
            store.result(meeting.id, replay, listOf(conflict))
            assertEquals(conflict.copy(review = true), store.get(meeting.id)!!.facts.single())
            assertEquals(0L, db.queries().traces(meeting.id).first { it.event == "FEEDBACK_REUSED_COUNT" }.value)
        }
    }

    @Test fun diagnosticsAreBoundedAndAllowlisted() = runBlocking {
        store.save(meeting)
        store.trace(meeting.id, "STT_LOAD_MS", 750)
        store.trace(meeting.id, "STT_LOAD_MS", 620)
        store.trace(meeting.id, "FIRST_TEXT_MS", 1400)
        repeat(260) { store.trace(meeting.id, "AUDIO_CHECKPOINT_MS", it.toLong()) }
        val kept = db.queries().traces(meeting.id)
        assertEquals(620L, kept.single { it.event == "STT_LOAD_MS" }.value)
        assertEquals(1400L, kept.single { it.event == "FIRST_TEXT_MS" }.value)
        assertEquals(259L, kept.first().value)
        store.trace(meeting.id, "A sensitive transcript")
        store.trace(meeting.id, "NOTES_MS", 918)
        val diagnostics = store.diagnostics(meeting.id)
        assertEquals(256, count("traces"))
        assertTrue(diagnostics.any { it.contains("918 ms") })
        assertFalse(db.queries().traces(meeting.id).any { it.event.contains("sensitive") })
        assertFalse(diagnostics.any { it.contains("sensitive") })
        val codes = listOf("FIRST_TEXT_MS", "OVERLAP_COUNT", "UNASSIGNED_COUNT",
            "REVIEW_OVERLAP", "REVIEW_OWNER", "REVIEW_DATE", "REVIEW_DECISION",
            "REVIEW_SUMMARY", "REVIEW_ACTION")
        codes.forEach { store.trace(meeting.id, it, 1L) }
        assertEquals(codes.reversed(), db.queries().traces(meeting.id).take(codes.size).map { it.event })
    }

    @Test fun editsFollowOnlyTheUniqueTaskAcrossRegeneratedIdsAndReordering() = runBlocking {
        store.save(meeting)
        val send = action.copy(id = 1, text = "Send proposal", review = false)
        val book = action.copy(id = 2, text = "Book train", review = false)
        store.result(meeting.id, turns, listOf(send, book))
        val corrected = send.copy(text = "Send revised proposal", owner = "Maya", due = "Tuesday")
        store.correct(meeting.id, corrected)
        assertEquals(setOf("OWNER_CORRECTED", "DATE_CORRECTED", "TEXT_CORRECTED", "REVIEW_COUNT"),
            db.queries().traces(meeting.id).map { it.event }.toSet())

        val reordered = listOf(book.copy(id = 1), send.copy(id = 2))
        store.result(meeting.id, turns, reordered)
        assertEquals(listOf(book.copy(id = 1), corrected.copy(id = 2)),
            store.get(meeting.id)!!.facts)

        val replay = turns.map { it.copy(id = it.id + 10) }
        val renumbered = send.copy(id = 8, evidence = listOf(11, 12))
        store.result(meeting.id, replay, listOf(renumbered))
        assertEquals(corrected.copy(id = 8, evidence = listOf(11, 12)), store.get(meeting.id)!!.facts.single())
        assertEquals(1L, db.queries().traces(meeting.id).first { it.event == "FEEDBACK_REUSED_COUNT" }.value)
        store.save(meeting.copy(id = "second"))
        store.result("second", replay, listOf(renumbered))
        assertEquals(renumbered, store.get("second")!!.facts.single())
        assertEquals(listOf("REVIEW_COUNT"), db.queries().traces("second").map { it.event })

        // Even though the previous ID is present, two matching targets are ambiguous.
        val duplicates = listOf(send, send.copy(id = 8, evidence = listOf(1, 2)))
        store.result(meeting.id, turns, duplicates)
        assertEquals(duplicates.map { it.copy(review = true) }, store.get(meeting.id)!!.facts)
        assertEquals(2L, db.queries().traces(meeting.id).first { it.event == "REVIEW_COUNT" }.value)

        // The previous generation is now ambiguous in the opposite direction.
        store.correct(meeting.id, corrected)
        store.result(meeting.id, turns, listOf(send))
        assertEquals(send.copy(review = true), store.get(meeting.id)!!.facts.single())
        assertEquals(0L, db.queries().traces(meeting.id).first { it.event == "FEEDBACK_REUSED_COUNT" }.value)

        store.correct(meeting.id, send)
        assertEquals("FACT_CONFIRMED", db.queries().traces(meeting.id).first().event)
        assertEquals(0L, db.queries().traces(meeting.id).first { it.event == "REVIEW_COUNT" }.value)
        store.result(meeting.id, replay, listOf(renumbered.copy(review = true)))
        assertEquals(renumbered, store.get(meeting.id)!!.facts.single())
        assertEquals(1L, db.queries().traces(meeting.id).first { it.event == "FEEDBACK_REUSED_COUNT" }.value)
    }

    @Test fun deletingOneMeetingRemovesAllItsPrivateChildrenOnly() = runBlocking {
        for (id in listOf("first", "second")) {
            store.save(meeting.copy(id = id))
            store.result(id, turns, listOf(action))
            store.rename(id, "A", "Test alias")
            store.correct(id, action.copy(review = false))
        }
        store.rateTurn("first", turns.first(), TranscriptFeedback(TranscriptVote.DOWN))
        assertTrue(store.get("second")!!.feedback.isEmpty())
        store.delete("first")
        store.trace("first", "TURN_COUNT", 20)
        assertNull(store.get("first"))
        assertEquals(2, store.get("second")!!.turns.size)
        for (table in listOf("turns", "facts", "evidence", "aliases", "feedback", "traces")) {
            assertEquals(table, 0, count(table))
        }
    }

    @Test fun aMergedClusterCannotInheritAnUnrelatedSpeakersAlias() = runBlocking {
        val separate = listOf(turns.first(), turns.last().copy(speaker = "B"))
        store.save(meeting)
        store.result(meeting.id, separate, emptyList())
        store.rename(meeting.id, "A", "Jaya")
        store.result(meeting.id, turns, emptyList())
        assertTrue(store.get(meeting.id)!!.names.isEmpty())
    }

    @Test fun rejectingAnItemDeletesItsLinksAndSuppressesOnlyItsExactReplay() = runBlocking {
        store.save(meeting)
        store.result(meeting.id, turns, listOf(action))
        store.reject(meeting.id, action)
        store.reject(meeting.id, action)
        assertEquals(0L, db.queries().traces(meeting.id).first { it.event == "REVIEW_COUNT" }.value)
        assertEquals(1, count("feedback"))
        assertEquals(0, count("evidence"))
        assertEquals(2, count("turns"))
        store.result(meeting.id, turns, listOf(action.copy(id = 21)))
        assertTrue(store.get(meeting.id)!!.facts.isEmpty())
        val changed = action.copy(due = "Wednesday")
        store.result(meeting.id, turns, listOf(changed))
        assertEquals(changed, store.get(meeting.id)!!.facts.single())
        store.result(meeting.id, turns.map { it.copy(speaker = "B") }, listOf(action))
        assertEquals(action, store.get(meeting.id)!!.facts.single())
    }

    @Test fun privateDatabaseSurvivesReopening() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "room-test-${UUID.randomUUID()}.db"
        val privateDb = context.noBackupFilesDir.resolve(name)
        val correction = TranscriptFeedback(TranscriptVote.CORRECTED, "A corrected line")
        try {
            RoomStore(MinutesDatabase.open(context, name)).use {
                it.save(meeting)
                it.result(meeting.id, turns, listOf(action.copy(review = false)))
                it.rename(meeting.id, "A", "Jaya")
                it.rateTurn(meeting.id, turns.first(), correction)
            }
            assertTrue(privateDb.isFile)
            assertFalse(context.getDatabasePath(name).exists())
            RoomStore(MinutesDatabase.open(context, name)).use {
                val detail = it.get(meeting.id)!!
                assertEquals(turns, detail.turns)
                assertEquals("Jaya", detail.names["A"])
                assertEquals(mapOf(1L to correction), detail.feedback)
                assertTrue(detail.facts.single().review)
                assertTrue(it.diagnostics(meeting.id).any { line -> line.contains("corrected") })
                val replay = turns.map { turn -> turn.copy(id = turn.id + 10) }
                val prediction = action.copy(evidence = listOf(11, 12), review = false)
                it.result(meeting.id, replay, listOf(prediction))
                assertEquals(mapOf(11L to correction), it.get(meeting.id)!!.feedback)
                assertTrue(it.get(meeting.id)!!.facts.single().review)
                val original = replay.first()
                for (changed in listOf(original.copy(speaker = "B"), original.copy(overlap = true),
                    original.copy(text = "Different words"), original.copy(endMs = 901))) {
                    it.result(meeting.id, listOf(changed, replay.last()), listOf(prediction))
                    assertTrue(it.get(meeting.id)!!.feedback.isEmpty())
                    assertFalse(it.get(meeting.id)!!.facts.single().review)
                }
            }
        } finally {
            SQLiteDatabase.deleteDatabase(privateDb)
        }
    }

    @Test fun rejectingAnEditedPredictionBlocksBothExactForms() = runBlocking {
        store.save(meeting)
        store.result(meeting.id, turns, listOf(action))
        val edited = action.copy(due = "Monday", text = "Revised proposal", review = false)
        store.correct(meeting.id, edited)
        store.reject(meeting.id, edited)
        store.result(meeting.id, turns, listOf(action, edited.copy(id = 12)))
        assertTrue(store.get(meeting.id)!!.facts.isEmpty())
        assertEquals(2L, db.queries().traces(meeting.id).first { it.event == "REJECTION_REUSED_COUNT" }.value)
        val changed = action.copy(owner = "Speaker B")
        store.result(meeting.id, turns, listOf(changed))
        assertEquals(changed, store.get(meeting.id)!!.facts.single())
    }

    @Test fun rejectedEvidenceFollowsTheAudioWhenTurnIdsAndCitationOrderChange() = runBlocking {
        store.save(meeting)
        store.result(meeting.id, turns, listOf(action))
        store.reject(meeting.id, action)
        val replayed = turns.map { it.copy(id = it.id + 10) }
        val renumbered = action.copy(id = 9, evidence = listOf(11, 12))
        store.result(meeting.id, replayed, listOf(renumbered))
        assertTrue(store.get(meeting.id)!!.facts.isEmpty())
        assertEquals(1L, db.queries().traces(meeting.id).first { it.event == "REJECTION_REUSED_COUNT" }.value)

        val differentAudio = replayed.map { it.copy(startMs = it.startMs + 50, endMs = it.endMs + 50) }
        store.result(meeting.id, differentAudio, listOf(renumbered))
        assertEquals(renumbered, store.get(meeting.id)!!.facts.single())
        assertEquals(0L, db.queries().traces(meeting.id).first { it.event == "REJECTION_REUSED_COUNT" }.value)

        // Only the previously rejected item comes back. Preserve the corrected note,
        // links, alias and provenance of the last successful generation together.
        store.rename(meeting.id, "A", "Mira")
        store.correct(meeting.id, renumbered.copy(due = "Monday", review = false))
        val before = store.get(meeting.id)!!
        val retry = meeting.copy(profile = "recall", stage = Stage.READY)
        val result = runCatching { store.result(meeting.id, turns, listOf(action), retry) }
        assertTrue(result.isFailure)
        assertEquals(before, store.get(meeting.id))
    }

    private fun count(table: String): Int = db.openHelper.readableDatabase
        .query("SELECT COUNT(*) FROM $table WHERE meetingId = 'first'")
        .use { rows -> rows.moveToFirst(); rows.getInt(0) }

    @Test fun unsupportedLegacyNotesCanBeReviewedWithoutRetrying() = runBlocking {
        val warning = "Some claims could not be verified. Kept the previous transcript and notes."
        val ready = meeting.copy(stage = Stage.READY)
        val topic = Fact(1, FactType.POINT, "The discussion covered recruitment costs.", listOf(1))
        store.save(meeting.copy(stage = Stage.PARTIAL, message = warning))
        store.result(meeting.id, turns, listOf(topic))
        val prior = store.get(meeting.id)!!
        assertEquals(ready, prior.meeting)
        assertEquals(ready, store.recent().single())
        assertEquals(topic.copy(review = true), prior.facts.single())
        repeat(2) { store.skipNoteReview(meeting.id, topic.id) }
        assertEquals(1, count("feedback"))
        assertEquals(setOf(topic.id), store.get(meeting.id)!!.skippedFactIds)
        assertTrue(store.get(meeting.id)!!.feedback.isEmpty())
        store.result(meeting.id, turns, prior.facts, ready)
        assertEquals(setOf(topic.id), store.get(meeting.id)!!.skippedFactIds)
        store.result(meeting.id, turns, listOf(topic))
        store.reject(meeting.id, prior.facts.single())
        store.result(meeting.id, turns, listOf(topic))
        assertTrue(store.get(meeting.id)!!.facts.isEmpty())
        val replacement = topic.copy(text = "The date is Tuesday.", evidence = listOf(2))
        store.result(meeting.id, turns, listOf(replacement))
        store.correct(meeting.id, replacement)
        val saved = store.get(meeting.id)!!
        assertEquals(setOf(topic.id), saved.confirmedFactIds)
        assertEquals(replacement, saved.facts.single())
        assertEquals(turns, saved.turns)
    }

    @Test fun manualActionRetainsItsEvidenceThroughRetriesAndDoesNotDuplicate() = runBlocking {
        val ready = meeting.copy(stage = Stage.READY)
        store.save(ready)
        store.result(meeting.id, turns, emptyList())
        val first = turns.first()
        val task = Fact(0, FactType.ACTION, "Email all attendees", listOf(first.id))
        assertTrue(runCatching { store.addAction(meeting.id, first.copy(text = "stale"), task) }.isFailure)
        assertTrue(runCatching { store.addAction(meeting.id, first, task.copy(evidence = listOf(2))) }.isFailure)
        store.result(meeting.id, turns, listOf(task.copy(id = 3, review = true)))
        repeat(2) { store.addAction(meeting.id, first, task) }
        val added = store.get(meeting.id)!!
        val saved = added.facts.single()
        assertTrue(saved.id < 0)
        assertTrue(saved.id in added.confirmedFactIds)
        assertNull(saved.owner)
        assertNull(saved.due)
        assertEquals(1, count("feedback"))
        val edited = saved.copy(due = "Tuesday", owner = "Priya")
        store.correct(meeting.id, edited)
        val newTurns = turns.map { it.copy(id = it.id + 100) }
        val automatic = task.copy(id = 4, evidence = listOf(101), owner = "Speaker A")
        store.result(meeting.id, newTurns, listOf(automatic), ready)
        val replayed = store.get(meeting.id)!!
        assertEquals(edited.copy(evidence = listOf(101)), replayed.facts.single())
        assertEquals(1, count("evidence"))
        for (ambiguous in listOf(
            listOf(automatic, automatic.copy(id = 5, owner = "Speaker B")),
            listOf(automatic.copy(evidence = listOf(101, 102))),
        )) {
            val retry = runCatching { store.result(meeting.id, newTurns, ambiguous, ready) }
            assertTrue(retry.exceptionOrNull() is dev.vision.meet.RetainPreviousResult)
            assertEquals(replayed, store.get(meeting.id))
        }
        val missing = runCatching { store.result(meeting.id, newTurns.drop(1), emptyList(), ready) }
        assertTrue(missing.exceptionOrNull() is dev.vision.meet.RetainPreviousResult)
        assertEquals(replayed, store.get(meeting.id))
        store.reject(meeting.id, replayed.facts.single())
        assertEquals(0, count("evidence"))
        assertEquals(newTurns, store.get(meeting.id)!!.turns)
    }

    @Test fun silentTranscriptGapIsPlayableSkippableAndSupportsOnlyHumanActions() = runBlocking {
        store.save(meeting.copy(stage = Stage.READY, durationMs = 3_200L))
        val gap = Turn(9, 950, 1350, "", overlap = true, overlapVoices = "A,B")
        val lines = listOf(turns[0], gap, Turn(2, 1650, 3140, "Actually Tuesday", "A"))
        val item = Fact(5, FactType.ACTION, "Send the design", listOf(9))
        store.result(meeting.id, lines.reversed(), emptyList())
        assertTrue(runCatching { store.result(meeting.id, lines, listOf(item)) }.isFailure)
        val saved = store.get(meeting.id)!!
        assertEquals(lines, saved.turns)
        assertEquals(gap, ReviewPolicy.suggest(saved)?.turn)
        store.rateTurn(meeting.id, gap, TranscriptFeedback(TranscriptVote.UP))
        assertTrue(store.get(meeting.id)!!.feedback.isEmpty())
        store.rateTurn(meeting.id, gap, TranscriptFeedback(TranscriptVote.SKIP))
        val skipped = store.get(meeting.id)!!
        assertEquals(TranscriptVote.SKIP, skipped.feedback[9L]?.vote)
        assertNull(ReviewPolicy.suggest(skipped))
        store.addAction(meeting.id, gap, item)
        store.result(meeting.id, lines, emptyList())
        val after = store.get(meeting.id)!!
        assertEquals(item.copy(id = -1), after.facts.single())
        assertEquals(gap, after.turns.single { it.id == after.facts.single().evidence.single() })
    }

    @Test fun olderEmptyMeetingRecoversDatedTasksOnceAndRespectsRejection() = runBlocking {
        val samples = listOf(
            Turn(1, 0, 3000, "Tomorrow I need to prepare for an interview with Acme.", "A"),
            Turn(2, 4000, 6700, "This project we need to submit by 6 PM.", "B")
        )
        store.save(meeting.copy(stage = Stage.READY, durationMs = 6800))
        store.result(meeting.id, samples, emptyList())
        repeat(2) { store.recoverActions(meeting.id) }
        val saved = store.get(meeting.id)!!
        assertEquals(samples, saved.turns)
        assertEquals(2, saved.facts.size)
        val first = saved.facts.single { it.evidence == listOf(1L) }
        val second = saved.facts.single { it.evidence == listOf(2L) }
        assertEquals("Speaker A", first.owner)
        assertTrue(first.due.equals("tomorrow", true))
        assertNull(second.owner)
        assertEquals("6 PM", second.due)
        assertTrue(saved.outcomeSummary()!!.contains("interview"))
        assertEquals(2, count("evidence"))
        saved.facts.forEach { store.reject(meeting.id, it) }
        store.recoverActions(meeting.id)
        assertTrue(store.get(meeting.id)!!.facts.isEmpty())
    }

    @Test fun backfillNeverOverridesDisputedSpeechAndRetriesKeepAcceptedCategories() = runBlocking {
        val ready = meeting.copy(stage = Stage.READY)
        val words = listOf(Turn(1, 0, 3000, "We need to submit the report by 6 PM.", "A"))
        store.save(ready)
        store.result(meeting.id, words, emptyList())
        store.rateTurn(meeting.id, words.single(), TranscriptFeedback(TranscriptVote.DOWN))
        store.recoverActions(meeting.id)
        assertTrue(store.get(meeting.id)!!.facts.isEmpty())
        val lines = listOf(Turn(10, 4000, 7000, "We approved the pilot.", "A"),
            Turn(11, 7500, 9000, "I will send the report.", "B"))
        val keep = Fact(1, FactType.ACTION, "Send the report", listOf(11), "Speaker B")
        val reject = keep.copy(id = 2, text = "Send the slide")
        val decision = Fact(3, FactType.DECISION, "Approved the pilot", listOf(10))
        store.result(meeting.id, lines, listOf(keep, reject, decision))
        store.reject(meeting.id, reject)
        val failed = runCatching { store.result(meeting.id, lines, listOf(reject, decision), ready) }
        assertTrue(failed.exceptionOrNull() is dev.vision.meet.RetainPreviousResult)
        assertEquals(listOf(keep, decision), store.get(meeting.id)!!.facts)
    }

    @Test fun firstDisplayRecoversOnlyReviewTasksAndRespectsRejectionsAndIncompleteSpeech() = runBlocking {
        val words = listOf(Turn(1, 0, 3000, "I will send the report.", "A"))
        val partial = meeting.copy(stage = Stage.PARTIAL, durationMs = 3000)
        store.save(partial.copy(stage = Stage.INTERRUPTED))
        store.result(meeting.id, words, emptyList())
        store.recoverActions(meeting.id, reviewOnly = true)
        assertTrue(store.get(meeting.id)!!.facts.isEmpty())
        store.save(partial)
        store.recoverActions(meeting.id, reviewOnly = true)
        store.recoverActions(meeting.id)
        val saved = store.get(meeting.id)!!
        assertEquals(words, saved.turns)
        val recovered = saved.facts.single()
        assertTrue(recovered.review)
        assertEquals(listOf(1L), recovered.evidence)
        store.reject(meeting.id, recovered)
        store.recoverActions(meeting.id, reviewOnly = true)
        assertTrue(store.get(meeting.id)!!.facts.isEmpty())
    }

    @Test fun newReviewTaskCoexistsWithVerifiedSummaryButCannotEraseAnEdit() = runBlocking {
        val ready = meeting.copy(stage = Stage.READY)
        val words = listOf(Turn(1, 0, 900, "Freight costs rose.", "A"),
            Turn(2, 1000, 2000, "I will send the report.", "B"),
            Turn(3, 2100, 3100, "We need to submit by 6 PM.", "A"))
        val point = Fact(1, FactType.POINT, words.first().text, listOf(1))
        val send = Fact(2, FactType.ACTION, "Send the report", listOf(2), "Speaker B")
        val check = Fact(3, FactType.ACTION, "Submit", listOf(3), due = "6 PM", review = true)
        store.save(ready)
        store.result(meeting.id, words, listOf(point))
        store.result(meeting.id, words, listOf(point, send, check), ready)
        assertEquals(listOf(point, send, check), store.get(meeting.id)!!.facts)
        store.correct(meeting.id, send.copy(text = "Send final report"))
        val prior = store.get(meeting.id)!!
        val changed = send.copy(text = "Send something else")
        val failure = runCatching { store.result(meeting.id, words, listOf(point, changed), ready) }
        assertTrue(failure.exceptionOrNull() is dev.vision.meet.RetainPreviousResult)
        assertEquals(prior, store.get(meeting.id))
    }

    @Test fun anIncompleteTaskSurvivesReopenWithAQuestionAndItsOriginalDeadline() = runBlocking {
        val line = Turn(19, 0, 4700, "I need to give interview today and I need to submit by 6 PM.", "A")
        store.save(meeting.copy(stage = Stage.READY, durationMs = 4800))
        store.result(meeting.id, listOf(line), emptyList())
        repeat(2) { store.recoverActions(meeting.id) }
        val saved = store.get(meeting.id)!!
        assertEquals(2, saved.facts.size)
        val done = saved.facts.single { !it.review }
        assertTrue(done.text.contains("interview", true))
        assertTrue(done.due.equals("today", true))
        val unclear = saved.facts.single { it.review }
        assertEquals("Submit", unclear.text)
        assertEquals("6 PM", unclear.due)
        assertEquals(listOf(19L), unclear.evidence)
        assertEquals(ReviewPolicy.Check.DETAIL, ReviewPolicy.check(unclear, listOf(line)))
        assertTrue(saved.outcomeSummary()!!.contains("interview", true))
        assertFalse(saved.outcomeSummary()!!.contains("Submit", true))
    }
}
