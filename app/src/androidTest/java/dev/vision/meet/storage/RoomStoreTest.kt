package dev.vision.meet.storage

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Meeting
import dev.vision.meet.Stage
import dev.vision.meet.Turn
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
        repeat(260) { store.trace(meeting.id, "AUDIO_CHECKPOINT_MS", it.toLong()) }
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
        try {
            RoomStore(MinutesDatabase.open(context, name)).use {
                it.save(meeting)
                it.result(meeting.id, turns, listOf(action))
                it.rename(meeting.id, "A", "Jaya")
            }
            assertTrue(privateDb.isFile)
            assertFalse(context.getDatabasePath(name).exists())
            RoomStore(MinutesDatabase.open(context, name)).use {
                val detail = it.get(meeting.id)!!
                assertEquals(turns, detail.turns)
                assertEquals("Jaya", detail.names["A"])
                assertTrue(it.diagnostics(meeting.id).any { line -> line.contains("corrected") })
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
}
