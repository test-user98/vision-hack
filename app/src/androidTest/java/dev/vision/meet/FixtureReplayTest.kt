package dev.vision.meet

import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit test fixtures only. No Room, microphone, UI, transcript export or content logs. */
@RunWith(AndroidJUnit4::class)
class FixtureReplayTest {
    private fun now() = SystemClock.elapsedRealtime()

    @Test fun replay() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.containsKey("fixture"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val paced = args.getString("paced", "false") == "true"
        val stats = Stats(paced)
        var disposable: File? = null
        try {
            val id = requireNotNull(args.getString("fixture"))
            require(UUID.fromString(id).toString() == id)
            val directory = File(context.noBackupFilesDir, "rehearsal")
            val pcm = File(directory, "$id.pcm")
            val bytes = pcm.length()
            require(pcm.isFile && pcm.canonicalFile == File(directory.canonicalFile, pcm.name))
            require(bytes in 32L..57_600_000L && bytes % 2L == 0L)
            stats.values["duration_ms"] = bytes / 32L
            val preset = args.getString("preset", "balanced")
            val hint = args.getString("hint", "auto")
            require(preset == "balanced" || preset == "recall")
            require(hint == "auto" || hint == "en")
            val profile = RunProfile(preset, SpeechHint.parse(hint)).key
            // Echo the profile resolved by this build, not the host's requested flags.
            val resolved = RunProfile.parse(profile)
            stats.values["recall"] = if (resolved.blankPenalty == 1f) 1L else 0L
            stats.values["english"] = if (resolved.hint == SpeechHint.ENGLISH) 1L else 0L
            val models = Models.create(context, profile, stats::event)
            check(models.readiness().values.all { it })
            val input = if (paced) {
                File(directory, "$id.paced.pcm").also {
                    check(it.createNewFile())
                    disposable = it // The host can also clean this scoped copy after native aborts.
                }
            } else pcm
            val pipeline = Pipeline(models.speech, models.speakers, models.notes, ::now, stats::observe)
            stats.start = now()
            val stopped = AtomicLong(if (paced) -1L else stats.start)
            runBlocking {
                withTimeout(bytes / 32L + 180_000L) {
                    // Debug.getPss samples this instrumentation process only. Short spikes can be missed.
                    val sampler = launch(Dispatchers.IO) {
                        while (isActive) {
                            stats.samplePss()
                            delay(500)
                        }
                    }
                    val writer = if (paced) launch(Dispatchers.IO) {
                        stats.lag = pace(pcm, input, stats.start, bytes)
                        stopped.set(now()) // Publish the seal only after the last frame was flushed.
                    } else null
                    try {
                        pipeline.run(input, System.currentTimeMillis()) { stopped.get() >= 0L }
                    } finally {
                        writer?.cancel()
                        sampler.cancel()
                    }
                }
            }
            val end = now()
            stats.values["elapsed_ms"] = end - stats.start
            if (stopped.get() >= 0L) stats.values["after_stop_ms"] = end - stopped.get()
        } catch (_: Throwable) {
            // Diagnostics must not contain filenames, native messages or generated text.
            stats.increment("failures")
        } finally {
            if (disposable?.delete() == false) stats.increment("failures")
            val result = Bundle().apply { putString("metrics", stats.finish()) }
            instrumentation.sendStatus(0, result)
        }
    }

    // A frame lateness measurement is not a word-latency measurement.
    private suspend fun pace(pcm: File, target: File, start: Long, size: Long): Long {
        val frame = ByteArray(640) // 20 ms of 16 kHz mono PCM16
        var written = 0L
        var lag = 0L
        pcm.inputStream().buffered().use { source ->
            target.outputStream().use { sink ->
                while (written < size) {
                    val n = source.read(frame, 0, minOf(frame.size.toLong(), size - written).toInt())
                    check(n > 0)
                    written += n
                    val deadline = start + (written + 31L) / 32L
                    delay((deadline - now()).coerceAtLeast(0L))
                    sink.write(frame, 0, n)
                    lag = maxOf(lag, now() - deadline)
                }
            }
        }
        return lag
    }

    private inner class Stats(private val paced: Boolean) {
        var start = 0L
        private var peak = 0L
        private var totalPss = 0L
        private var samples = 0L
        var lag = 0L
        private val ids = mutableSetOf<Long>()
        private val voices = mutableSetOf<String>()
        private val timings = CaptionTiming()
        private val tokens = Regex("""\S+""")
        val values = mutableMapOf(
            "paced" to (if (paced) 1L else 0L), "duration_ms" to 0L, "elapsed_ms" to -1L,
            "after_stop_ms" to -1L, "first_partial_ms" to -1L, "asr_ms" to -1L,
            "stt_load_ms" to -1L, "startup_backlog_ms" to -1L, "first_input_ms" to -1L,
            "diarization_ms" to -1L, "notes_ms" to -1L, "words" to 0L, "overlaps" to 0L,
            "facts" to 0L, "decisions" to 0L, "tasks" to 0L, "review" to 0L,
            "missing_evidence" to 0L, "validation_failures" to 0L, "failures" to 0L,
            "parse_errors" to 0L, "invalid_rows" to 0L, "rejected_claims" to 0L,
            "reviewed_claims" to 0L, "format_fallbacks" to 0L, "summary_retries" to 0L,
            "native_errors" to 0L, "gpu_fallbacks" to 0L,
            "recall" to 0L, "english" to 0L,
        )

        fun increment(key: String, by: Long = 1L) { values[key] = values.getValue(key) + by }

        fun event(name: String) {
            when (name) {
                "VALIDATION_FAILED" -> increment("validation_failures")
                "DRAFT_INVALID" -> increment("parse_errors")
                "CITATION_INVALID" -> increment("invalid_rows")
                "CLAIM_REJECTED" -> increment("rejected_claims")
                "CLAIM_REVIEW" -> increment("reviewed_claims")
                "FORMAT_FALLBACK" -> increment("format_fallbacks")
                "SUMMARY_RETRY" -> increment("summary_retries")
                "NATIVE_ERROR" -> increment("native_errors")
                "GPU_FALLBACK" -> increment("gpu_fallbacks")
            }
        }

        fun observe(update: Update) {
            when (update.kind) {
                Update.Kind.PARTIAL -> if (paced && update.text.isNotBlank()) {
                    val elapsed = now() - start
                    if (values["first_partial_ms"] == -1L) values["first_partial_ms"] = elapsed
                    timings.partial(update.text, elapsed)
                }
                Update.Kind.TURN -> if (paced) update.turn?.let { timings.commit(it, now() - start) }
                Update.Kind.PROGRESS -> if (values["asr_ms"] == -1L) values["asr_ms"] = now() - start
                Update.Kind.LABEL -> update.turn?.takeUnless { it.audioOnlyOverlap }?.let { turn ->
                    ids += turn.id
                    turn.speaker?.let { voices += it }
                    increment("words", tokens.findAll(turn.text).count().toLong())
                    if (turn.overlap) increment("overlaps")
                }
                Update.Kind.FACT -> update.fact?.let { fact ->
                    increment("facts")
                    if (fact.type == FactType.DECISION) increment("decisions")
                    if (fact.type == FactType.ACTION) increment("tasks")
                    if (fact.review) increment("review")
                    if (fact.evidence.isEmpty() || fact.evidence.any { it !in ids }) increment("missing_evidence")
                }
                Update.Kind.TRACE -> when (update.text) {
                    "STT_LOAD_MS" -> values["stt_load_ms"] = update.value
                    "STT_START_LAG_MS" -> values["startup_backlog_ms"] = update.value
                    "FIRST_INPUT_MS" -> values["first_input_ms"] = update.value
                    "STT_REPLAY_MS" -> values["asr_ms"] = update.value
                    "SPEAKER_MS" -> values["diarization_ms"] = update.value
                    "NOTES_MS" -> values["notes_ms"] = update.value
                    else -> event(update.text)
                }
                Update.Kind.WARNING -> increment("failures")
                else -> Unit
            }
        }

        fun samplePss(): Long = Debug.getPss().also {
            peak = maxOf(peak, it)
            totalPss += it
            samples++
        }

        fun finish(): String {
            values["turns"] = ids.size.toLong()
            values["speakers"] = voices.size.toLong()
            values["pss_kb"] = samplePss()
            values["pss_peak_kb"] = peak
            values["pss_mean_kb"] = (totalPss + samples / 2) / samples // Nearest whole KiB.
            values["max_writer_lag_ms"] = lag
            values["partial_lag_p95_ms"] = timings.p95()
            values["partial_samples"] = timings.count.toLong()
            val success = values["failures"] == 0L && values["missing_evidence"] == 0L &&
                ids.isNotEmpty() && voices.isNotEmpty() && values.getValue("facts") > 0L
            values["ok"] = if (success) 1L else 0L
            return JSONObject(values).toString()
        }
    }
}
