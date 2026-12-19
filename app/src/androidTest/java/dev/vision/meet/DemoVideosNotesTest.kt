package dev.vision.meet

import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt in with videos=true. The summaryOnly flag exercises re-summary without action generation. */
@RunWith(AndroidJUnit4::class)
class DemoVideosNotesTest {
    @Test fun discussionAndDatedTask() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("videos") == "true")
        val ambiguous = args.getString("ambiguous")?.toBooleanStrictOrNull() ?: false
        val summaryOnly = args.getString("summaryOnly")?.toBooleanStrictOrNull() ?: false
        val runner = InstrumentationRegistry.getInstrumentation()
        val counts = mutableMapOf(
            "ok" to 0L, "ambiguous" to if (ambiguous) 1L else 0L, "facts" to 0L,
            "summary_only" to if (summaryOnly) 1L else 0L,
            "valid_refs" to 0L, "points" to 0L, "topic_hits" to 0L, "summary_hits" to 0L,
            "decision_hit" to 0L, "dropped_hits" to 0L, "tasks" to 0L, "task_hit" to 0L,
            "open" to 0L, "time_hit" to 0L, "review" to 0L, "quantity_errors" to 0L,
            "summary_retries" to 0L, "fallbacks" to 0L, "errors" to 0L,
        )
        val started = SystemClock.elapsedRealtime()
        try {
            val notes = Models.create(runner.targetContext, "recall") { event ->
                when (event) {
                    "SUMMARY_RETRY" -> counts["summary_retries"] = counts.getValue("summary_retries") + 1L
                    "EXPLICIT_RECOVERY" -> counts["fallbacks"] = counts.getValue("fallbacks") + 1L
                }
            }.notes
            check(notes.available())
            val turns = DemoVideosControl.turns(ambiguous)
            val facts = runBlocking {
                withTimeout(90_000L) {
                    if (summaryOnly) notes.summarise(turns, 1_797_662_000_000L)
                    else notes.generateWithContext(turns, 1_797_662_000_000L)
                }
            }
            counts.putAll(DemoVideosControl.score(ambiguous, turns, facts, summaryOnly))
        } catch (_: Throwable) {
            // Native and parser exceptions may contain prompt text.
            counts["errors"] = 1L
        } finally {
            counts["elapsed_ms"] = SystemClock.elapsedRealtime() - started
            runner.sendStatus(0, Bundle().apply { putString("videos", JSONObject(counts).toString()) })
        }
    }
}

/** A task recap, a full copied turn and a transcript excerpt earn no summary credit. */
internal object DemoVideosControl {
    fun turns(ambiguous: Boolean) = listOf(
        Turn(11, 0, 6400, "We reviewed the field trial this morning. Large video files noticeably slowed uploads on mobile networks.", "A"),
        Turn(25, 6600, 13200, "We tested the same clips on the same phones. Video compression significantly reduced upload times in the trial.", "B"),
        Turn(38, 13500, 16300, "Maybe we could offer a discount.", "C"),
        Turn(44, 16700, 18700, "No, drop the discount.", "B"),
        Turn(56, 19100, 22900, "We agreed to use video compression for uploads.", "A"),
        Turn(72, 23200, 27100, if (ambiguous) "Post to demo videos as well by 6:30 p.m."
            else "Post two demo videos as well by 6:30 p.m.", "B"),
    )

    private fun normalized(s: String) = s.lowercase().replace(Regex("""[^a-z0-9]+"""), " ").trim()
    private fun bit(b: Boolean) = if (b) 1L else 0L

    fun score(ambiguous: Boolean, turns: List<Turn>, facts: List<Fact>, summaryOnly: Boolean = false): Map<String, Long> {
        val byId = turns.associateBy { it.id }
        val valid = facts.filter { fact ->
            fact.evidence.isNotEmpty() && fact.evidence.distinct().size == fact.evidence.size &&
                fact.evidence.all { id -> byId[id]?.let { it.startMs < it.endMs && it.text.isNotBlank() } == true }
        }
        val checked = valid.filter {
            !it.review && ReviewPolicy.check(it, it.evidence.map(byId::getValue)) == null
        }
        val evidence = SummaryEvidence(turns, emptyMap())
        val allPoints = facts.filter { it.type == FactType.POINT }
        val points = allPoints.filter { it in checked && evidence.supports(it) }
        val topics = points.filter { point ->
            val text = normalized(point.text)
            val refs = point.evidence
            val problem = 11L in refs && "file" in text && "slow" in text && "upload" in text
            val result = 25L in refs && "compression" in text && "reduc" in text && "upload" in text
            refs.all { it == 11L || it == 25L } && (problem || result)
        }
        // Require condensation of an actual discussion claim. Count extractions separately.
        val summaries = topics.count { point ->
            val text = normalized(point.text)
            val sources = point.evidence.map { normalized(byId.getValue(it).text) }
            text.split(' ').size in 3..15 && sources.none { it.contains(text) } &&
                text.length < sources.joinToString(" ").length
        }
        val decision = facts.singleOrNull { it.type == FactType.DECISION }
        val decisionHit = decision != null && decision in checked && decision.evidence == listOf(56L) &&
            decision.owner == null && decision.due == null &&
            decision.text.trim().trimEnd('.').lowercase() in setOf(
                "use video compression for uploads", "we agreed to use video compression for uploads",
                "adopt video compression for uploads", "enable video compression for uploads",
                "apply video compression to uploads",
            )
        val dropped = checked.count { it.text.contains("discount", true) || it.evidence.any { id -> id == 38L || id == 44L } }
        val tasks = facts.filter { it.type == FactType.ACTION }
        val task = tasks.singleOrNull()
        val text = task?.text.orEmpty().trim().trimEnd('.').lowercase().replace(Regex("""\s+"""), " ")
        val clock = task?.due?.lowercase()?.replace(Regex("""[.\s]"""), "")
        val timeHit = clock == "6:30pm"
        val open = task != null && task.owner == null
        val quantityErrors = if (summaryOnly) 0 else if (ambiguous) facts.count {
            72L in it.evidence && (it.text.any(Char::isDigit) ||
                Regex("""\b(?:one|two|three|four|five|six|seven|eight|nine|ten)\b""")
                    .containsMatchIn(normalized(it.text)))
        } else if (Regex("""\b(two|2)\b""").containsMatchIn(text)) 0 else 1
        val wording = if (ambiguous) text in setOf("post demo videos", "post to demo videos")
            else text in setOf("post two demo videos", "post 2 demo videos")
        val taskHit = task != null && task in valid && task.evidence == listOf(72L) && wording &&
            open && timeHit && task.review == ambiguous && (ambiguous || task in checked)
        val ok = valid.size == facts.size && facts.distinctBy { it.id }.size == facts.size &&
            quantityErrors == 0 && summaries > 0 && topics.size == allPoints.size && dropped == 0 &&
            (if (summaryOnly) facts.all { it.type == FactType.POINT } else taskHit && decisionHit)
        return mapOf(
            "ok" to bit(ok), "facts" to facts.size.toLong(), "valid_refs" to valid.size.toLong(),
            "points" to points.size.toLong(), "topic_hits" to topics.size.toLong(),
            "summary_hits" to summaries.toLong(), "decision_hit" to bit(decisionHit),
            "dropped_hits" to dropped.toLong(), "tasks" to tasks.size.toLong(), "task_hit" to bit(taskHit),
            "open" to bit(open), "time_hit" to bit(timeHit), "review" to bit(task?.review == true),
            "quantity_errors" to quantityErrors.toLong(),
        )
    }
}
