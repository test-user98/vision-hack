package dev.vision.meet

import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.vision.meet.notes.CaptionContext
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit local opt-in. Never open Room, create a controller, load audio or persist results.
 * Reruns raw caption processing, before user edits or rejections. Counts cannot score correctness. */
@RunWith(AndroidJUnit4::class)
class SavedMeetingAuditTest {
    @Test fun compareCounts() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("readOnlyLatestTwo") == "true")
        val slot = args.getString("slot")?.toIntOrNull()
        assumeTrue(slot == 1 || slot == 2)
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val counts = """
            ok present finished turns speakers unknown overlaps formatted cues timed
            prior_partial prior_tasks prior_points prior_decisions prior_review prior_rejected prior_interrupted
            explicit_tasks new_tasks new_points new_decisions new_review new_supported_points
            new_open new_dated rejected invalid retries selection selected errors
        """.trim().split(Regex("""\s+""")).associateWith { 0 }.toMutableMap()
        try {
            val file = File(context.noBackupFilesDir, "minutes.db")
            check(file.isFile)
            val turns = mutableListOf<Turn>()
            var startedAt = 0L
            var profile = ""
            SQLiteDatabase.openDatabase(file.path, null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                { _ -> error("Audit database unavailable") }).use { db ->
                check(db.isReadOnly && db.version == 2)
                val query = "SELECT id,startedAt,profile,stage FROM meetings ORDER BY startedAt DESC,id LIMIT 1 OFFSET ?"
                db.rawQuery(query, arrayOf(if (slot == 1) "0" else "1")).use session@ { row ->
                    if (!row.moveToFirst()) return@session
                    counts["present"] = 1
                    if (row.getString(3) !in setOf("READY", "PARTIAL")) return@session
                    counts["finished"] = 1
                    if (row.getString(3) == "PARTIAL") counts["prior_partial"] = 1
                    val key = arrayOf(row.getString(0))
                    startedAt = row.getLong(1)
                    profile = row.getString(2)
                    db.rawQuery("SELECT id,startMs,endMs,text,speaker,overlap FROM turns " +
                        "WHERE meetingId=? ORDER BY startMs,id", key).use { rows ->
                        while (rows.moveToNext()) {
                            turns += Turn(rows.getLong(0), rows.getLong(1), rows.getLong(2), rows.getString(3),
                                rows.getString(4), rows.getInt(5) != 0)
                        }
                    }
                    db.rawQuery("SELECT type,review FROM facts WHERE meetingId=?", key).use { rows ->
                        while (rows.moveToNext()) {
                            val name = when (rows.getString(0)) {
                                "POINT" -> "prior_points"
                                "ACTION" -> "prior_tasks"
                                "DECISION" -> "prior_decisions"
                                else -> error("Unknown category")
                            }
                            counts[name] = counts.getValue(name) + 1
                            if (rows.getInt(1) != 0) counts["prior_review"] = counts.getValue("prior_review") + 1
                        }
                    }
                    db.rawQuery("SELECT event FROM traces WHERE meetingId=?", key).use { rows ->
                        while (rows.moveToNext()) when (rows.getString(0)) {
                            "CLAIM_REJECTED", "CITATION_INVALID", "DRAFT_INVALID" ->
                                counts["prior_rejected"] = counts.getValue("prior_rejected") + 1
                            "NOTES_FAILED", "NOTES_SKIPPED", "RECOVERED" -> counts["prior_interrupted"] = 1
                        }
                    }
                }
            }
            if (turns.isEmpty()) return
            counts["turns"] = turns.size
            counts["speakers"] = turns.mapNotNull(Turn::speaker).distinct().size
            counts["unknown"] = turns.count { it.speaker == null && !it.overlap }
            counts["overlaps"] = turns.count(Turn::overlap)
            val cue = Regex("""\b(?:will|need to|have to|should|must|by|tomorrow|today)\b|['’]ll\b|करना|भेज|चाहिए|आज|कल""",
                RegexOption.IGNORE_CASE)
            val clock = Regex("""\b(?:[1-9]|1[0-2])(?::[0-5][0-9])? [AP]M\b""")
            val readings = turns.map { Hinglish.display(it.text) }
            counts["formatted"] = turns.indices.count { turns[it].text != readings[it] }
            counts["cues"] = readings.count(cue::containsMatchIn)
            counts["timed"] = readings.count(clock::containsMatchIn)
            counts["explicit_tasks"] = CaptionContext.supplement(turns, emptyList()).count { it.type == FactType.ACTION }
            val notes = Models.create(context, profile) { event ->
                val name = when (event) {
                    "CLAIM_REJECTED" -> "rejected"
                    "CITATION_INVALID", "DRAFT_INVALID" -> "invalid"
                    "SUMMARY_RETRY" -> "retries"
                    "TOPIC_SELECTION" -> "selection"
                    "TOPIC_SELECTED" -> "selected"
                    else -> null
                }
                if (name != null) counts[name] = counts.getValue(name) + 1
            }.notes
            check(notes.available())
            val facts = runBlocking { notes.generateWithContext(turns, startedAt) }
            val evidence = SummaryEvidence(turns, emptyMap())
            counts["new_tasks"] = facts.count { it.type == FactType.ACTION }
            counts["new_points"] = facts.count { it.type == FactType.POINT }
            counts["new_decisions"] = facts.count { it.type == FactType.DECISION }
            counts["new_review"] = facts.count { it.review }
            counts["new_supported_points"] = facts.count { evidence.supports(it) }
            counts["new_open"] = facts.count { it.type == FactType.ACTION && it.owner == null }
            counts["new_dated"] = facts.count { it.type == FactType.ACTION && it.due != null }
            counts["ok"] = 1
        } catch (_: Throwable) {
            // No exceptions, arbitrary strings, text, dates or identifiers may leave the phone.
            counts["errors"] = 1
        } finally {
            runner.sendStatus(0, Bundle().apply { putString("audit", JSONObject(counts).toString()) })
        }
    }
}
