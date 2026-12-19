package dev.vision.meet.storage

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Meeting
import dev.vision.meet.TranscriptFeedback
import dev.vision.meet.TranscriptVote
import dev.vision.meet.Turn
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OverlapMigrationTest {
    // Use the archived schema rather than recreating v1 from the current entity definitions.
    private fun seedVersionOne(file: File) {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val schema = assets.open("dev.vision.meet.storage.MinutesDatabase/1.json").bufferedReader().use {
            JSONObject(it.readText()).getJSONObject("database")
        }
        assertEquals(1, schema.getInt("version"))
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val tables = schema.getJSONArray("entities")
            repeat(tables.length()) { i ->
                val table = tables.getJSONObject(i)
                val name = table.getString("tableName")
                fun create(definition: JSONObject) {
                    db.execSQL(definition.getString("createSql").replace("\${TABLE_NAME}", name))
                }
                create(table)
                table.optJSONArray("indices")?.let { indices ->
                    repeat(indices.length()) { create(indices.getJSONObject(it)) }
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            repeat(setup.length()) { db.execSQL(setup.getString(it)) }
            db.execSQL("INSERT INTO meetings VALUES ('old','Sample',100,930,'READY',NULL,'balanced')")
            db.execSQL("INSERT INTO turns VALUES ('old',4,120,930,'Yes',NULL,1,'120')")
            db.execSQL("INSERT INTO facts VALUES ('old',7,0,'POINT','Agreed',NULL,NULL,1,0,'Agreed',NULL)")
            db.execSQL("INSERT INTO evidence VALUES ('old',7,0,4)")
            // The v1 SHA-256 key of [120,930,"Yes",null,true] must still resolve after migration.
            db.execSQL("INSERT INTO feedback VALUES ('old','TRANSCRIPT_CORRECTED'," +
                "'8X/5MEzN1n03w6ulxIrWwrqG+bUMVtxOpkw0ifLxwFc=',NULL,'Yes please',1200,NULL,1)")
            db.version = 1
        }
    }

    @Test fun versionOnePreservesTranscriptFeedbackAndEvidenceOnUpgrade() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-test-${UUID.randomUUID()}.db"
        val file = context.noBackupFilesDir.resolve(name)
        check(file.createNewFile())
        try {
            seedVersionOne(file)
            val turn = Turn(4, 120, 930, "Yes", overlap = true, wordTimesMs = listOf(120))
            val fact = Fact(7, FactType.POINT, "Agreed", listOf(4), review = true)
            val labelled = turn.copy(overlapVoices = "A,B")
            val database = MinutesDatabase.open(context, name)
            RoomStore(database).use { store ->
                assertEquals(2, database.openHelper.readableDatabase.version)
                val old = checkNotNull(store.get("old"))
                assertEquals(listOf(turn), old.turns)
                assertEquals(listOf(fact), old.facts)
                assertEquals(TranscriptFeedback(TranscriptVote.CORRECTED, "Yes please"), old.feedback[4L])
                store.save(Meeting("new", "Second sample", 200))
                store.result("new", listOf(labelled), listOf(fact))
            }
            RoomStore(MinutesDatabase.open(context, name)).use { store ->
                val reopened = checkNotNull(store.get("new"))
                assertEquals(listOf(labelled), reopened.turns)
                assertEquals(listOf(fact), reopened.facts)
                assertEquals(listOf(turn), store.get("old")?.turns)
            }
            assertFalse(context.getDatabasePath(name).exists())
        } finally {
            SQLiteDatabase.deleteDatabase(file)
        }
    }
}
