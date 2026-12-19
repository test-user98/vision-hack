package dev.vision.meet

import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in real inference. Only the input is synthetic. No recording or meeting database is opened. */
@RunWith(AndroidJUnit4::class)
class NotesQualityTest {
    @Test fun threeSpeakers() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("quality") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Non-sequential IDs also exercise the conversion of prompt rows to permanent evidence IDs.
        val turns = listOf(
            Turn(10, 0, 4_000, "We agreed to pilot the new service in two stores.", "A"),
            Turn(20, 4_500, 7_000, "I will send the proposal by Monday.", "B"),
            Turn(30, 7_500, 9_000, "नहीं, Tuesday को।", "B"),
            Turn(40, 10_000, 13_000, "मैं Friday तक budget भेज दूँगा।", "C"),
            Turn(50, 14_000, 17_000, "Maybe we could offer a discount.", "A"),
            Turn(60, 17_500, 20_000, "No, drop the discount.", "B"),
            Turn(70, 20_500, 24_000, "Someone should check inventory.", "C"),
        )
        val metrics = mutableMapOf(
            "ok" to 0L, "facts" to 0L, "points" to 0L, "decisions" to 0L, "tasks" to 0L,
            "review" to 0L, "valid_refs" to 0L, "decision_hit" to 0L, "corrected_hit" to 0L,
            "second_hit" to 0L, "open_hit" to 0L, "stale_hits" to 0L, "dropped_hits" to 0L,
            "validation_failures" to 0L, "gpu_fallbacks" to 0L, "failures" to 0L,
        )
        val start = SystemClock.elapsedRealtime()
        try {
            val notes = Models.create(instrumentation.targetContext, "balanced") { event ->
                when (event) {
                    "VALIDATION_FAILED" -> metrics["validation_failures"] = metrics.getValue("validation_failures") + 1L
                    "GPU_FALLBACK" -> metrics["gpu_fallbacks"] = metrics.getValue("gpu_fallbacks") + 1L
                    else -> Unit
                }
            }.notes
            check(notes.available())
            val facts = runBlocking {
                withTimeout(120_000L) {
                    notes.generate(turns, Instant.parse("2026-12-19T06:30:00Z").toEpochMilli())
                }
            }
            val ids = turns.map { it.id }.toSet()
            val valid = facts.filter { f ->
                f.evidence.isNotEmpty() && f.evidence.all(ids::contains) &&
                    f.evidence.size == f.evidence.distinct().size
            }
            val confirmed = valid.filterNot { it.review }
            val tasks = confirmed.filter { it.type == FactType.ACTION }
            metrics["facts"] = facts.size.toLong()
            metrics["points"] = facts.count { it.type == FactType.POINT }.toLong()
            metrics["decisions"] = facts.count { it.type == FactType.DECISION }.toLong()
            metrics["tasks"] = facts.count { it.type == FactType.ACTION }.toLong()
            metrics["review"] = facts.count { it.review }.toLong()
            metrics["valid_refs"] = valid.size.toLong()
            // These are deliberately narrow, citation-backed coverage indicators, not semantic scores.
            if (confirmed.any {
                    it.type == FactType.DECISION && 10L in it.evidence &&
                        it.mentions("pilot|trial|test|launch|rollout") && it.mentions("stores?|shops?|outlets?")
                }) metrics["decision_hit"] = 1L
            if (tasks.any {
                    it.owner == "Speaker B" && it.due.equals("Tuesday", true) && it.mentions("proposals?|quotes?") &&
                        20L in it.evidence && 30L in it.evidence
                }) metrics["corrected_hit"] = 1L
            if (tasks.any {
                    it.owner == "Speaker C" && it.due.equals("Friday", true) && it.mentions("budgets?|costs?") &&
                        40L in it.evidence
                }) metrics["second_hit"] = 1L
            if (tasks.any {
                    it.owner == null && it.due == null && it.mentions("inventory|stock") && 70L in it.evidence
                }) metrics["open_hit"] = 1L
            metrics["stale_hits"] = facts.count {
                it.type == FactType.ACTION && it.due?.contains("Monday", true) == true
            }.toLong()
            metrics["dropped_hits"] = facts.count {
                it.type != FactType.POINT && it.mentions("discounts?|rebates?|coupons?") &&
                    !it.mentions("no|drop|dropped|reject|rejected|cancelled|withdrawn")
            }.toLong()
            metrics["ok"] = 1L
        } catch (_: Throwable) {
            // Model and parser exceptions can contain prompts. Only export this numeric status.
            metrics["failures"] = 1L
        } finally {
            metrics["elapsed_ms"] = SystemClock.elapsedRealtime() - start
            instrumentation.sendStatus(0, Bundle().apply { putString("quality", JSONObject(metrics).toString()) })
        }
    }

    private fun Fact.mentions(terms: String) = Regex("""\b(?:$terms)\b""", RegexOption.IGNORE_CASE)
        .containsMatchIn(text)
}
