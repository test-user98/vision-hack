package dev.vision.meet

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import dev.vision.meet.audio.PcmPlayer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One owner of navigation and editing state across recreation of the activity. */
internal class Controller(private val context: Context, internal val store: MeetingStore) : Actions {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = context.getSharedPreferences("device", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(Screen(busy = true))
    val state = mutable.asStateFlow()
    private val screen get() = state.value
    private val selectedRun get() = RunProfile(screen.profile, screen.speechHint)
    private val player: Player = PcmPlayer { message -> scope.launch { notice(message) } }
    private var playVersion = 0L
    private var calendarJob: Job? = null

    init {
        scope.launch {
            try {
                refreshModels()
                val recent = withContext(Dispatchers.IO) {
                    for (meeting in store.recent()) {
                        if (meeting.stage == Stage.RECORDING || meeting.stage == Stage.PROCESSING) {
                            val duration = context.recording(meeting.id).length() / 32
                            store.save(meeting.copy(
                                durationMs = duration, stage = Stage.INTERRUPTED,
                                message = if (duration > 0) "Recovered the saved audio. Retry to finish processing."
                                    else "Recording interrupted before any audio was saved."
                            ))
                            store.trace(meeting.id, "RECOVERED")
                        }
                    }
                    store.recent()
                }
                change { it.copy(recent = recent) }
            } catch (_: Exception) {
                notice("Could not load meeting history. Check available storage.")
            } finally {
                change { it.copy(busy = false) }
            }
        }
    }

    internal inline fun change(transform: (Screen) -> Screen) = mutable.update(transform)
    fun notice(message: String) = change { it.copy(status = message) }
    override fun dismiss() = change { it.copy(status = null) }

    private suspend fun refreshModels() {
        val (readiness, fast) = withContext(Dispatchers.IO) {
            Models.create(context, "balanced").readiness() to
                Models.create(context, "fast").speech.available()
        }
        // A removed optional pack must never prevent the default recogniser starting.
        val saved = prefs.getString("profile", "balanced")
        val selected = when {
            saved == "fast" && fast -> "fast"
            saved == "cpu" -> "cpu"
            else -> "balanced"
        }
        if (selected == "fast") readiness["Live transcription"] = true
        val hint = SpeechHint.parse(prefs.getString("speechHint", null))
        change { it.copy(models = readiness, fastInstalled = fast, profile = selected, speechHint = hint) }
    }

    override fun calendar() {
        calendarJob?.cancel()
        calendarJob = scope.launch {
            val granted = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) change { it.copy(calendarAllowed = false, events = emptyList()) }
            if (!granted) return@launch
            try {
                val local = withContext(Dispatchers.IO) { calendarEvents(context) }
                change { it.copy(events = local, calendarAllowed = true) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                change { it.copy(events = emptyList(), calendarAllowed = false,
                    status = "Calendar unavailable. Start a recording manually.") }
            }
        }
    }

    override fun profile(value: String) {
        if (screen.busy || screen.current != null || value !in setOf("cpu", "balanced", "fast")) return
        if (value == "fast" && !screen.fastInstalled) return
        prefs.edit().putString("profile", value).apply()
        change { it.copy(profile = value) }
        scope.launch { refreshModels() }
    }

    override fun hint(value: SpeechHint) {
        if (screen.busy || screen.current != null) return
        prefs.edit().putString("speechHint", value.code).apply()
        change { it.copy(speechHint = value) }
    }

    override fun record(title: String?) {
        if (screen.current != null || screen.busy) return
        val now = System.currentTimeMillis()
        val name = title?.trim()?.take(160)?.takeIf(String::isNotEmpty)
            ?: SimpleDateFormat("'Meeting' · d MMM, h:mm a", Locale.ENGLISH).format(Date(now))
        val meeting = Meeting(UUID.randomUUID().toString(), name, now, profile = selectedRun.key)
        change { it.copy(current = Detail(meeting, emptyList(), emptyList()), busy = true,
            status = null, diagnostics = emptyList(), partial = "", level = 0f) }
        try {
            MeetingService.begin(context, meeting.id)
        } catch (_: Exception) {
            startFailed()
        }
    }

    internal fun startFailed() = change {
        it.copy(current = null, busy = false, status = "Recording could not start. Check microphone access.")
    }

    override fun stop() {
        val active = screen.current?.meeting ?: return
        if (active.stage == Stage.RECORDING) {
            try {
                MeetingService.end(context, active.id)
            } catch (_: Exception) {
                notice("Use the recording notification to stop the microphone.")
            }
        }
    }

    internal suspend fun show(id: String) {
        val detail = store.get(id)
        val history = store.recent()
        val diagnostics = store.diagnostics(id)
        change { it.copy(current = detail, recent = history, busy = false, partial = "", level = 0f,
            diagnostics = diagnostics, playingTurn = null, status = null) }
    }

    private fun command(block: suspend () -> Unit) {
        if (screen.busy) return
        change { it.copy(busy = true, status = null) }
        scope.launch {
            try {
                block()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                notice("Could not finish the operation. Check local storage and retry.")
            } finally {
                change { it.copy(busy = false) }
            }
        }
    }

    override fun open(id: String) = command { show(id) }

    override fun home() {
        if (screen.busy) return
        stopPlayback()
        change { it.copy(current = null, partial = "", diagnostics = emptyList(), status = null) }
        calendar()
    }

    override fun retry(speakerCount: Int?) = command {
        val current = screen.current ?: return@command
        val run = selectedRun.copy(speakerCount = speakerCount)
        stopPlayback()
        val selected = current.meeting.copy(profile = run.key, stage = Stage.PROCESSING,
            message = "Reading the saved audio…")
        change { it.copy(current = current.copy(meeting = selected)) }
        MeetingRun(context, this).process(selected, previous = current)
    }

    override fun playAll() = play(0L)
    override fun play(turnId: Long) {
        val current = screen.current ?: return
        if (screen.busy) return
        val toggleOff = screen.playingTurn == turnId
        stopPlayback()
        if (toggleOff) return
        val turn = current.turns.firstOrNull { it.id == turnId }
        if (turnId != 0L && turn == null) return
        val stamp = playVersion
        change { it.copy(playingTurn = turnId) }
        player.play(context.recording(current.meeting.id),
            ((turn?.startMs ?: 0L) - 400).coerceAtLeast(0), turn?.let { it.endMs + 450 } ?: 0L
        ) {
            scope.launch {
                if (stamp == playVersion) change { it.copy(playingTurn = null) }
            }
        }
    }

    fun stopPlayback() {
        playVersion++
        player.stop()
        change { it.copy(playingTurn = null) }
    }

    override fun rename(speaker: String, name: String) = edit { store.rename(it, speaker, name) }
    override fun correct(fact: Fact) = edit { store.correct(it, fact) }
    override fun reject(fact: Fact) = edit { store.reject(it, fact) }
    private fun edit(write: suspend (String) -> Unit) = command {
        val id = screen.current?.meeting?.id ?: return@command
        stopPlayback()
        write(id)
        show(id)
    }

    override fun delete() = command {
        val id = screen.current?.meeting?.id ?: return@command
        stopPlayback()
        withContext(Dispatchers.IO) {
            val file = context.recording(id)
            check(!file.exists() || file.delete())
            store.delete(id)
        }
        val recent = store.recent()
        change { it.copy(recent = recent, current = null, diagnostics = emptyList()) }
    }
}

private fun calendarEvents(context: Context): List<Event> {
    val now = System.currentTimeMillis()
    val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().apply {
        ContentUris.appendId(this, now - 30L * 60_000)
        ContentUris.appendId(this, now + 60L * 60_000)
    }.build()
    val events = mutableListOf<Event>()
    context.contentResolver.query(uri, arrayOf(
        CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
        CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY,
        CalendarContract.Instances.STATUS
    ), null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { rows ->
        while (rows.moveToNext() && events.size < 4) {
            if (rows.getInt(3) != 0 || rows.getLong(2) < now - 120_000 ||
                rows.getInt(4) == CalendarContract.Events.STATUS_CANCELED) continue
            events.add(Event(rows.getString(0)?.take(160)?.ifBlank { null } ?: "Scheduled meeting",
                rows.getLong(1), rows.getLong(2)))
        }
    }
    return events
}
