package dev.vision.meet

import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in check of the installed model with fictional input. Only numeric counters leave the device. */
@RunWith(AndroidJUnit4::class)
class TwoSpeakerNotesTest {
    @Test fun datedObligations() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("obligations") == "true")
        val runner = InstrumentationRegistry.getInstrumentation()
        val meeting = Meeting("test", "Test", 1_797_662_000_000L, 7800, Stage.READY)
        val brief = InstrumentationRegistry.getArguments().getString("brief") == "true"
        val words = if (brief) listOf(
            Turn(11, 0, 5000, "I need to give interview today and I need to submit by 6 PM.", "A"),
            Turn(24, 5500, 6600, "Okay.", "B")
        ) else listOf(
            Turn(11, 0, 3700, "Tomorrow I need to prepare for an interview with Acme.", "A"),
            Turn(24, 4000, 7600, "This project we need to submit by 6 PM.", "B")
        )
        val counters = mutableMapOf("ok" to 0L, "tasks" to 0L, "prep" to 0L, "submission" to 0L,
            "checked" to 0L, "points" to 0L, "outcome_summary" to 0L, "review" to 0L, "errors" to 0L)
        val started = SystemClock.elapsedRealtime()
        try {
            val engine = Models.create(runner.targetContext, "recall").notes
            check(engine.available())
            val facts = runBlocking { withTimeout(90_000) { engine.generate(words, meeting.startedAt) } }
            val detail = Detail(meeting, words, facts)
            val checked = facts.filter { fact ->
                val evidence = words.filter { it.id in fact.evidence }
                evidence.isNotEmpty() && evidence.size == fact.evidence.size && !fact.review &&
                    ReviewPolicy.check(fact, evidence) == null
            }
            val tasks = checked.filter { it.type == FactType.ACTION }
            counters["tasks"] = facts.count { it.type == FactType.ACTION }.toLong()
            counters["checked"] = tasks.size.toLong()
            counters["review"] = (facts.size - checked.size).toLong()
            counters["points"] = checked.count { it.type == FactType.POINT }.toLong()
            if (detail.outcomeSummary() != null) counters["outcome_summary"] = 1
            if (brief) {
                counters["prep"] = tasks.count {
                    it.owner == "Speaker A" && it.evidence == listOf(11L) && it.due.equals("today", true) &&
                        it.text.contains("interview", true)
                }.toLong()
                counters["submission"] = facts.count {
                    it.type == FactType.ACTION && it.review && it.evidence == listOf(11L) &&
                        it.text.equals("Submit", true) && it.owner == "Speaker A" && it.due.equals("6 PM", true)
                }.toLong()
            } else {
                counters["prep"] = tasks.count {
                    it.owner == "Speaker A" && it.evidence == listOf(11L) && it.due.equals("tomorrow", true) &&
                        it.text.contains("prepare", true) && it.text.contains("interview", true)
                }.toLong()
                counters["submission"] = tasks.count {
                    it.owner == null && it.evidence == listOf(24L) &&
                        it.due?.replace(" ", "")?.replace(".", "").equals("6pm", true) &&
                        it.text.contains("submit", true) && it.text.contains("project", true)
                }.toLong()
            }
            if (counters["prep"] == 1L && counters["submission"] == 1L && counters["tasks"] == 2L &&
                (counters.getValue("points") > 0 || counters["outcome_summary"] == 1L)) counters["ok"] = 1
        } catch (_: CancellationException) {
            counters["errors"] = 1
        } catch (_: Exception) {
            counters["errors"] = 1
        } finally {
            counters["elapsed_ms"] = SystemClock.elapsedRealtime() - started
            runner.sendStatus(0, Bundle().apply { putString("obligations", JSONObject(counters).toString()) })
        }
    }
}
