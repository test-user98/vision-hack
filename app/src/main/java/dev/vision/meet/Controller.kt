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
import kotlinx.coroutines.withTimeoutOrNull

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
    // Never interrupt a meeting. A user can dismiss the single suggestion from Home.
    private val offered = mutableSetOf<String>()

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
                val latest = recent.firstOrNull()
                if (latest != null && latest.stage in setOf(Stage.PARTIAL, Stage.READY)) {
                    val detail = store.get(latest.id)
                    if (detail != null) offer(detail)
                }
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
        val selected = saved?.takeIf { it in RunProfile.livePresets && (it != "fast" || fast) } ?: "balanced"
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
        if (screen.busy || screen.current != null || value !in RunProfile.livePresets) return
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
            status = null, diagnostics = emptyList(), partial = "", level = 0f, suggestion = null, reviewTurnId = null, reviewFactId = null) }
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

    internal suspend fun show(id: String, focus: Long? = null, factId: Long? = null) {
        val detail = store.get(id)
        val history = store.recent()
        val diagnostics = store.diagnostics(id)
        change { it.copy(current = detail, recent = history, busy = false, partial = "", level = 0f,
            diagnostics = diagnostics, playingTurn = null, status = null, suggestion = null,
            reviewFactId = factId?.takeIf { target -> detail?.facts?.any { it.id == target && it.review } == true },
            reviewTurnId = focus?.takeIf { target -> detail?.turns?.any { it.id == target } == true }) }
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

    override fun open(id: String) = command { openSaved(id) }

    private suspend fun openSaved(id: String, focus: Long? = null, factId: Long? = null) {
        // Opening a saved meeting must still work if recovery is unavailable.
        val recovered = try {
            store.recoverActions(id)
            true
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            false
        }
        show(id, focus, factId)
        if (!recovered) notice("Could not check for missed tasks. Your saved notes are still here.")
    }

    private fun offer(detail: Detail) {
        if (detail.meeting.id in offered || screen.current != null) return
        val suggestion = ReviewPolicy.suggest(detail) ?: return
        offered.add(suggestion.meetingId)
        change { it.copy(suggestion = suggestion) }
    }

    override fun openSuggestion() = command {
        val suggestion = screen.suggestion ?: return@command
        if (screen.current != null) return@command
        openSaved(suggestion.meetingId, suggestion.turn.id, suggestion.factId)
    }

    override fun dismissSuggestion() = command {
        val suggestion = screen.suggestion ?: return@command
        if (screen.current != null) return@command
        if (suggestion.factId != null) store.skipNoteReview(suggestion.meetingId, suggestion.factId)
        else store.rateTurn(suggestion.meetingId, suggestion.turn, TranscriptFeedback(TranscriptVote.SKIP))
        change { it.copy(suggestion = null) }
    }

    override fun rateTurn(turnId: Long, feedback: TranscriptFeedback) = edit { id ->
        val detail = screen.current ?: return@edit
        if (detail.meeting.stage !in setOf(Stage.READY, Stage.PARTIAL)) return@edit
        val raw = detail.turns.firstOrNull { it.id == turnId } ?: return@edit
        store.rateTurn(id, raw, feedback)
        offered.add(id)
    }

    override fun home() {
        if (screen.busy) return
        stopPlayback()
        val last = screen.current
        change { it.copy(current = null, partial = "", diagnostics = emptyList(), status = null,
            reviewTurnId = null, reviewFactId = null, suggestion = null) }
        if (last != null && last.meeting.id == screen.recent.firstOrNull()?.id) offer(last)
        calendar()
    }

    override fun retry(speakerCount: Int?) = command {
        val current = screen.current ?: return@command
        val run = selectedRun.copy(speakerCount = speakerCount)
        stopPlayback()
        val selected = current.meeting.copy(profile = run.key, stage = Stage.PROCESSING,
            message = "Reading the saved audio…")
        // A replay may use a new language hint. Don't preview old words under that hint.
        // The complete previous detail remains available to the rollback path below.
        change { it.copy(current = Detail(selected, emptyList(), emptyList())) }
        MeetingRun(context, this).process(selected, previous = current)
    }

    override fun summariseTranscript() = command {
        val detail = screen.current ?: return@command
        if (detail.meeting.stage !in setOf(Stage.READY, Stage.PARTIAL) ||
            detail.facts.any { it.type == FactType.POINT }) return@command
        stopPlayback()
        change { it.copy(summarising = true) }
        try {
            val input = withContext(Dispatchers.Default) { SavedTranscript.encode(detail.summaryTurns()) }
            if (input == null) {
                notice("This transcript is too large or has no clear lines to summarise. Your notes are unchanged.")
                return@command
            }
            val client = InferenceClient(context, detail.meeting, sealed = true, summaryInput = input)
            val points = try {
                client.connect()
                withTimeoutOrNull(90_000L) { SavedTranscript.collect(client.updates) }
            } finally {
                client.close()
            }
            val id = detail.meeting.id
            if (points == null) {
                notice("Summary interrupted. Your transcript and tasks are unchanged.")
                store.trace(id, "SUMMARY_INTERRUPTED")
            } else if (points.isEmpty() || !store.appendSummary(detail, points)) {
                notice("No new summary could be verified. Your transcript and tasks are unchanged.")
                store.trace(id, "SUMMARY_UNVERIFIED")
            } else {
                show(id)
            }
        } finally {
            change { it.copy(summarising = false) }
        }
    }

    override fun playAll() = play(0L)
    override fun play(turnId: Long) = startPlayback(turnId, editing = false)
    override fun playForEdit(turnId: Long) = startPlayback(turnId, editing = true)

    private fun startPlayback(turnId: Long, editing: Boolean) {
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
            ((turn?.startMs ?: 0L) - 400).coerceAtLeast(0), playbackEndMs(turn, current.turns, editing)
        ) {
            scope.launch {
                if (stamp == playVersion) change { it.copy(playingTurn = null) }
            }
        }
    }

    override fun stopPlayback() {
        playVersion++
        player.stop()
        change { it.copy(playingTurn = null) }
    }

    override fun rename(speaker: String, name: String) = edit { store.rename(it, speaker, name) }
    override fun correct(fact: Fact) = edit { store.correct(it, fact) }
    override fun addAction(turn: Turn, fact: Fact) = edit { store.addAction(it, turn, fact) }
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
        change { it.copy(recent = recent, current = null, diagnostics = emptyList(), reviewTurnId = null, reviewFactId = null, suggestion = null) }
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
