package dev.vision.meet.storage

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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SavedSummaryStoreTest {
    private val meeting = Meeting("saved", "Fictional review", 1, 3_000, Stage.READY)
    private val id = meeting.id
    private val first = Turn(8, 0, 900, "Freight costs rose.", "A", wordTimesMs = listOf(0, 280, 550))
    private val second = Turn(2, 1_000, 2_000, "Customs checks increased.", "B")
    private val third = Turn(3, 2_100, 3_000, "I'll send the report.", "B")
    private val point = Fact(1, FactType.POINT, first.text, listOf(first.id))
    private val other = Fact(2, FactType.POINT, second.text, listOf(second.id))
    private val task = Fact(1, FactType.ACTION, "Send the report", listOf(third.id), "Speaker B")
    private lateinit var db: MinutesDatabase
    private lateinit var store: RoomStore

    @Before fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, MinutesDatabase::class.java).build()
        store = RoomStore(db)
        runBlocking {
            store.save(meeting)
            store.result(id, listOf(first, second, third), listOf(task))
        }
    }

    @After fun close() = store.close()
    private suspend fun saved() = checkNotNull(store.get(id))

    @Test fun preservesExistingRowsAndUsesCorrectedTextOnReopen() = runBlocking {
        store.save(meeting.copy(stage = Stage.PARTIAL))
        store.rename(id, "B", "Person two")
        store.correct(id, task.copy(text = "Send final report"))
        store.addAction(id, third, task.copy(text = "Send report to team"))
        val revised = point.copy(text = "Freight costs fell.")
        store.rateTurn(id, first, TranscriptFeedback(TranscriptVote.CORRECTED, revised.text))
        val prior = saved()
        assertFalse(store.appendSummary(prior, listOf(point)))
        assertTrue(store.appendSummary(prior, listOf(revised, other)))
        val expected = prior.copy(facts = prior.facts + listOf(revised.copy(id = 2), other.copy(id = 3)))
        assertEquals(expected, saved())
        assertFalse(store.appendSummary(prior, listOf(revised)))
        assertFalse(store.appendSummary(saved(), listOf(revised)))
        assertEquals(expected, saved())
        assertFalse(store.diagnostics(id).any { it.contains("Freight") || it.contains("Person two") })
    }

    @Test fun exactRejectionSuppressesOnlyThatPoint() = runBlocking {
        assertTrue(store.appendSummary(saved(), listOf(point)))
        store.reject(id, saved().facts.last())
        val prior = saved()
        assertFalse(store.appendSummary(prior, listOf(point.copy(id = 999))))
        assertEquals(prior, saved())
        assertTrue(store.appendSummary(prior, listOf(point, other)))
        assertEquals(listOf(task, other), saved().facts)
    }

    @Test fun staleUnavailableAndDisputedInputsDoNotMutateNotes() = runBlocking {
        val stale = saved()
        store.rateTurn(id, first, TranscriptFeedback(TranscriptVote.DOWN))
        val prior = saved()
        assertFalse(store.appendSummary(stale, listOf(other)))
        for (invalid in listOf(emptyList(), listOf(point), listOf(task),
            listOf(other, point.copy(evidence = listOf(90)))))
            assertFalse(store.appendSummary(prior, invalid))
        assertEquals(prior, saved())
        for (stage in listOf(Stage.RECORDING, Stage.PROCESSING, Stage.INTERRUPTED)) {
            store.save(meeting.copy(stage = stage))
            assertFalse(store.appendSummary(saved(), listOf(other)))
        }
        store.delete(id)
        assertFalse(store.appendSummary(prior, listOf(other)))
        assertNull(store.get(id))
    }

    @Test fun failedLinkInsertRollsBackNewPointsAndLeavesPriorNotesIntact() = runBlocking {
        val prior = saved()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_summary BEFORE INSERT ON evidence BEGIN SELECT RAISE(ABORT, 'test'); END"
        )
        assertTrue(runCatching { store.appendSummary(prior, listOf(point)) }.isFailure)
        assertEquals(prior, saved())
        assertTrue(db.queries().traces(id).none { it.event == "SAVED_POINT_COUNT" })
    }
}
