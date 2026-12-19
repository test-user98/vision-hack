package dev.vision.meet

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.vision.meet.audio.Pcm16
import dev.vision.meet.audio.PcmSink
import dev.vision.meet.storage.MinutesDatabase
import dev.vision.meet.storage.RoomStore
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opt in only with meetingPath=true and a fresh synthetic rehearsal UUID. The fixture
 * replaces microphone samples. All three adapters run in this process; no live service,
 * personal history, calendar, audio output, UI or transcript export is involved.
 */
@RunWith(AndroidJUnit4::class)
class MeetingPathTest {
    private fun now() = SystemClock.elapsedRealtime()
    private val metrics = """
        ok paced duration_ms elapsed_ms after_stop_ms first_partial_ms turns words speakers overlaps facts
        decisions tasks review missing_evidence pss_kb pss_peak_kb pss_mean_kb max_writer_lag_ms asr_ms
        diarization_ms notes_ms validation_failures failures parse_errors invalid_rows rejected_claims
        reviewed_claims format_fallbacks summary_retries native_errors gpu_fallbacks partial_lag_p95_ms
        partial_samples recall english stt_load_ms startup_backlog_ms first_input_ms points path_ok
        quality_ok pace_ok audio_ok refs_ok reopen_ok seek_ok decisions_hit dropped_hits topic_hits
        report_hit videos_hit time_hit open_hit stale_hits slots_matched slots_total voices_matched
        late_join_hit turns_saved facts_saved tasks_saved turns_reopened facts_reopened tasks_reopened
    """.trim().split(Regex("""\s+""")).associateWith { 0L }.toMutableMap()
    private val delivered = DeliveredNotes()
    private val timing = CaptionTiming()
    private var started = 0L
    private var totalPss = 0L
    private var pssSamples = 0L
    private var peakPss = 0L
    private var writerLag = 0L
    private val paced get() = metrics["paced"] == 1L
    private fun bit(b: Boolean) = if (b) 1L else 0L
    private fun count(key: String) { metrics[key] = metrics.getValue(key) + 1L }

    @Test fun processAndReopen() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("meetingPath") == "true")
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val disposable = mutableListOf<File>()
        try {
            metrics.keys.filter { it.endsWith("_ms") }.forEach { metrics[it] = -1L }
            val id = requireNotNull(args.getString("fixture"))
            require(UUID.fromString(id).toString() == id)
            val root = context.noBackupFilesDir.canonicalFile
            val directory = File(root, "rehearsal")
            require(directory.isDirectory && directory.canonicalFile == directory)
            val input = File(directory, "$id.pcm")
            require(input.isFile && input.canonicalFile == input)
            val bytes = input.length()
            require(bytes == 180L * Pcm16.BYTES_PER_SECOND)
            metrics["duration_ms"] = bytes / 32
            metrics["paced"] = bit(args.getString("paced", "true").toBooleanStrict())
            val preset = args.getString("preset", "balanced")
            val hint = args.getString("hint", "auto")
            require(preset in setOf("balanced", "recall") && hint in setOf("auto", "en"))
            val profile = RunProfile(preset, SpeechHint.parse(hint)).key
            val resolved = RunProfile.parse(profile)
            metrics["recall"] = bit(resolved.blankPenalty == 1f)
            metrics["english"] = bit(resolved.hint == SpeechHint.ENGLISH)
            val models = Models.create(context, profile, ::event)
            check(models.readiness().values.all { it })
            val saved = File(directory, "$id.paced.pcm")
            val dbFiles = listOf("", "-wal", "-shm", "-journal").map { File(directory, "$id.path.db$it") }
            val existing = requireNotNull(directory.list()).toSet()
            check((dbFiles + saved).none { it.name in existing })
            check(saved.createNewFile())
            disposable += saved
            check(dbFiles.first().createNewFile())
            disposable += dbFiles
            val session = Meeting(id, "Synthetic rehearsal", System.currentTimeMillis(), profile = profile)
            runBlocking {
                withTimeout(bytes / 32 + 180_000L) {
                    execute(context, session, input, saved, dbFiles.first(), models)
                }
            }
        } catch (_: Throwable) {
            count("failures")
        } finally {
            for (scratch in disposable) {
                if (!runCatching { !scratch.exists() || scratch.delete() }.getOrDefault(false)) count("failures")
            }
            metrics["ok"] = bit(metrics["failures"] == 0L && metrics["path_ok"] == 1L &&
                metrics["quality_ok"] == 1L && (!paced || metrics["pace_ok"] == 1L))
            runner.sendStatus(0, Bundle().apply { putString("metrics", JSONObject(metrics).toString()) })
        }
    }

    private suspend fun execute(
        context: Context, meeting: Meeting, input: File, saved: File, db: File, models: Models,
    ) {
        val name = "rehearsal/${db.name}"
        val id = meeting.id
        val before = digest(input)
        val duration = metrics.getValue("duration_ms")
        val snapshot = RoomStore(MinutesDatabase.open(context, name)).use { store ->
            store.save(meeting)
            val stopped = AtomicLong(-1L)
            started = now()
            if (!paced) {
                write(input, saved)
                started = now()
                stopped.set(started)
            }
            val budget = processingBudgetMs(live = true, durationMs = duration)
            val done = stream(models, input, saved, meeting, stopped, store, budget)
            check(stopped.get() >= 0L)
            val processing = meeting.copy(stage = Stage.PROCESSING, durationMs = duration)
            store.save(processing)
            val warnings = when {
                !done -> listOf("Processing timed out.")
                metrics["failures"] != 0L -> listOf("Model warning")
                else -> emptyList()
            }
            // A timeout discards drafts. Only an already sealed speaker pass may support recovery.
            val (sealed, facts) = delivered.finish(done)
            val labels = sealed.ifEmpty { requireNotNull(store.get(id)).turns }
            val result = finishState(processing, null, false, done, warnings)
            val finalState = if (sealed.isEmpty()) result.copy(stage = Stage.INTERRUPTED) else result
            store.result(id, labels, facts, finalState)
            val committed = requireNotNull(store.get(id))
            if (sealed.isNotEmpty() && facts.none { it.type == FactType.ACTION })
                store.recoverActions(id, reviewOnly = true)
            val detail = requireNotNull(store.get(id))
            val end = now()
            metrics["elapsed_ms"] = end - started
            metrics["after_stop_ms"] = end - stopped.get()
            metrics["max_writer_lag_ms"] = writerLag
            metrics["partial_lag_p95_ms"] = timing.p95()
            metrics["partial_samples"] = timing.count.toLong()
            metrics["pace_ok"] = if (!paced) -1L else bit(done && timing.p95() in 0L..3000L &&
                metrics.getValue("first_partial_ms") in 0 until duration && end - stopped.get() in 0L until budget)
            recordCounts(detail, "saved")
            val savedIntact = committed.turns == labels.sortedWith(compareBy(Turn::startMs, Turn::id)) &&
                committed.facts == facts && detail.turns == committed.turns &&
                detail.facts.take(facts.size) == facts &&
                detail.facts.drop(facts.size).all { it.type == FactType.ACTION && it.review }
            score(detail, savedIntact)
            detail
        }
        check(db.isFile && db.length() > 0L)
        val reopened = RoomStore(MinutesDatabase.open(context, name)).use { store ->
            check(store.get(id) == snapshot)
            val testContext = InstrumentationRegistry.getInstrumentation().context
            val isolated = object : ContextWrapper(context) {
                override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                    testContext.getSharedPreferences(name, mode)
            }
            val controller = withContext(Dispatchers.Main) { Controller(isolated, store) }
            val home = controller.state.first { !it.busy }
            check(home.recent.single().id == id)
            withContext(Dispatchers.Main) { controller.open(id) }
            val opened = withTimeout(10_000L) { controller.state.first { !it.busy } }
            check(opened.status == null && opened.current?.meeting?.id == id && opened.current == store.get(id))
            requireNotNull(opened.current)
        }
        recordCounts(reopened, "reopened")
        metrics["reopen_ok"] = bit(snapshot == reopened)
        metrics["audio_ok"] = bit(input.length() == saved.length() && before.contentEquals(digest(saved)))
        metrics["seek_ok"] = bit(clipsReadable(reopened, saved))
        metrics["path_ok"] = bit(metrics["failures"] == 0L && snapshot.meeting.stage == Stage.READY &&
            snapshot.turns.any { it.speaker != null } && snapshot.facts.isNotEmpty() &&
            listOf("audio_ok", "refs_ok", "reopen_ok", "seek_ok").all { metrics[it] == 1L } &&
            listOf("diarization_ms", "asr_ms", "notes_ms").all { metrics.getValue(it) >= 0L })
    }

    private suspend fun stream(
        models: Models, input: File, saved: File, meeting: Meeting, stop: AtomicLong, store: RoomStore,
        budget: Long,
    ): Boolean = coroutineScope {
        val sampler = launch(Dispatchers.IO) {
            while (isActive) {
                val pss = Debug.getPss()
                peakPss = maxOf(pss, peakPss)
                totalPss += pss
                pssSamples++
                delay(500L)
            }
        }
        val checkpoints = Channel<Update>(Channel.UNLIMITED)
        val updates = launch(Dispatchers.IO) {
            for (update in checkpoints) when (update.kind) {
                Update.Kind.TURN -> store.append(meeting.id, requireNotNull(update.turn))
                Update.Kind.TRACE -> store.trace(meeting.id, update.text, update.value)
                else -> Unit
            }
        }
        val writer = if (paced) launch(Dispatchers.IO) {
            write(input, saved)
            stop.set(now())
        } else null
        val pipeline = Pipeline(models.speech, models.speakers, models.notes, ::now) { update ->
            val stopped = stop.get()
            if (paced && stopped >= 0L && now() - stopped >= budget) return@Pipeline
            observe(update)
            if (update.kind == Update.Kind.TURN || update.kind == Update.Kind.TRACE) check(checkpoints.trySend(update).isSuccess)
        }
        val processing = async(Dispatchers.Default) {
            pipeline.run(saved, meeting.startedAt) { stop.get() >= 0L }
            true
        }
        val done = try {
            writer?.join()
            if (!paced) processing.await() else {
                val remaining = budget - (now() - stop.get())
                val finished = withTimeoutOrNull(remaining) { processing.await() } == true
                if (!finished) processing.cancelAndJoin()
                finished && now() - stop.get() < budget
            }
        } finally {
            checkpoints.close()
            sampler.cancel()
        }
        updates.join()
        sampler.join()
        val current = Debug.getPss()
        metrics["pss_kb"] = current
        metrics["pss_peak_kb"] = maxOf(current, peakPss)
        metrics["pss_mean_kb"] = (current + totalPss) / (pssSamples + 1)
        check(requireNotNull(store.get(meeting.id)).turns.isNotEmpty())
        done
    }

    private suspend fun write(input: File, saved: File) {
        val frame = ByteArray(Pcm16.SAMPLES_PER_FRAME * 2)
        val words = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val total = input.length()
        input.inputStream().buffered().use { source ->
            PcmSink(saved).use { sink ->
                while (sink.size < total) {
                    val count = minOf(frame.size.toLong(), total - sink.size).toInt()
                    var n = 0
                    while (n < count) {
                        val read = source.read(frame, n, count - n)
                        check(read > 0)
                        n += read
                    }
                    val deadline = started + (sink.size + count + 31) / 32
                    if (paced) delay((deadline - now()).coerceAtLeast(0L))
                    val samples = ShortArray(count / 2)
                    words.position(0)
                    words.get(samples)
                    sink.append(samples)
                    if (paced) writerLag = maxOf(writerLag, now() - deadline)
                }
            }
        }
    }

    private fun digest(file: File): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        file.inputStream().use { stream ->
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                hash.update(buffer, 0, n)
            }
        }
        return hash.digest()
    }

    // Resolve the same padded ranges as playback. Do not play any audio on the device.
    private fun clipsReadable(detail: Detail, file: File): Boolean {
        val refs = detail.facts.flatMap { it.evidence }.distinct()
        if (refs.isEmpty()) return false
        val byId = detail.turns.associateBy { it.id }
        return RandomAccessFile(file, "r").use { pcm ->
            refs.all { id ->
                val turn = byId[id] ?: return@all false
                val range = Pcm16.range(pcm.length(), (turn.startMs - 400).coerceAtLeast(0),
                    playbackEndMs(turn, detail.turns, false))
                if (range.start >= range.endExclusive || range.start > turn.startMs * 32 ||
                    range.endExclusive < turn.endMs * 32) return@all false
                pcm.seek(range.start)
                val buffer = ByteArray(8192)
                var remaining = range.endExclusive - range.start
                var audible = false
                while (remaining > 0) {
                    val n = minOf(buffer.size.toLong(), remaining).toInt()
                    pcm.readFully(buffer, 0, n)
                    if (!audible) audible = (0 until n).any { buffer[it].toInt() != 0 }
                    remaining -= n
                }
                audible
            }
        }
    }

    private fun recordCounts(detail: Detail, suffix: String) {
        metrics["turns_$suffix"] = detail.turns.size.toLong()
        metrics["facts_$suffix"] = detail.facts.size.toLong()
        metrics["tasks_$suffix"] = detail.facts.count { it.type == FactType.ACTION }.toLong()
    }

    private fun score(detail: Detail, savedIntact: Boolean) {
        val turns = detail.turns.filterNot { it.audioOnlyOverlap }
        metrics["turns"] = turns.size.toLong()
        metrics["speakers"] = turns.mapNotNull { it.speaker }.distinct().size.toLong()
        metrics["overlaps"] = turns.count { it.overlap }.toLong()
        metrics["words"] = turns.sumOf { Regex("""\S+""").findAll(it.text).count().toLong() }
        metrics["facts"] = detail.facts.size.toLong()
        metrics["points"] = detail.facts.count { it.type == FactType.POINT }.toLong()
        metrics["decisions"] = detail.facts.count { it.type == FactType.DECISION }.toLong()
        metrics["tasks"] = detail.facts.count { it.type == FactType.ACTION }.toLong()
        metrics["review"] = detail.facts.count { it.review }.toLong()
        val byId = turns.associateBy { it.id }
        val bad = detail.facts.count { fact ->
            fact.evidence.isEmpty() || fact.evidence.distinct().size != fact.evidence.size || fact.evidence.any {
                val t = byId[it]
                t == null || t.text.isBlank() || t.startMs < 0 || t.endMs <= t.startMs || t.endMs > detail.meeting.durationMs
            }
        }
        metrics["missing_evidence"] = bad.toLong()
        metrics["refs_ok"] = bit(bad == 0 && detail.facts.isNotEmpty() && savedIntact)
        metrics.putAll(MeetingPathScore.score(detail))
    }

    private fun observe(update: Update) {
        val elapsed = now() - started
        when (update.kind) {
            Update.Kind.PARTIAL -> if (paced && update.text.isNotBlank()) {
                if (metrics["first_partial_ms"] == -1L) metrics["first_partial_ms"] = elapsed
                timing.partial(update.text, elapsed)
            }
            Update.Kind.TURN -> if (paced) timing.commit(requireNotNull(update.turn), elapsed)
            Update.Kind.LABEL -> delivered.label(requireNotNull(update.turn))
            Update.Kind.LABELS_COMPLETE -> delivered.seal(update.value)
            Update.Kind.FACT -> delivered.draft(requireNotNull(update.fact))
            Update.Kind.PROGRESS -> if (metrics["asr_ms"] == -1L) metrics["asr_ms"] = elapsed
            Update.Kind.WARNING -> count("failures")
            Update.Kind.TRACE -> when (update.text) {
                "STT_LOAD_MS" -> metrics["stt_load_ms"] = update.value
                "STT_START_LAG_MS" -> metrics["startup_backlog_ms"] = update.value
                "FIRST_INPUT_MS" -> metrics["first_input_ms"] = update.value
                "STT_REPLAY_MS" -> metrics["asr_ms"] = update.value
                "SPEAKER_MS" -> metrics["diarization_ms"] = update.value
                "NOTES_MS" -> metrics["notes_ms"] = update.value
                else -> event(update.text)
            }
            else -> Unit
        }
    }
    private fun event(name: String) {
        when (name) {
            "VALIDATION_FAILED" -> count("validation_failures")
            "DRAFT_INVALID" -> count("parse_errors")
            "CITATION_INVALID" -> count("invalid_rows")
            "CLAIM_REJECTED" -> count("rejected_claims")
            "CLAIM_REVIEW" -> count("reviewed_claims")
            "FORMAT_FALLBACK" -> count("format_fallbacks")
            "SUMMARY_RETRY" -> count("summary_retries")
            "NATIVE_ERROR" -> count("native_errors")
            "GPU_FALLBACK" -> count("gpu_fallbacks")
        }
    }
}

