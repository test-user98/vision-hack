package dev.vision.meet

import android.content.Context
import android.os.SystemClock
import dev.vision.meet.audio.MicRecorder
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Authoritative writer for one recording or regeneration. All state transitions run on Main. */
internal class MeetingRun(private val context: Context, private val hub: Controller) {
    private val store = hub.store
    private val warnings = linkedSetOf<String>()
    private val spoken = mutableListOf<Turn>()
    private val delivered = DeliveredNotes()
    private var waitingForTextSince: Long? = null
    private var complete = false
    private var audioProblem = false

    private fun edit(id: String, transform: (Detail) -> Detail) {
        hub.change { state ->
            val detail = state.current
            if (detail?.meeting?.id == id) state.copy(current = transform(detail)) else state
        }
    }

    private suspend fun trace(id: String, code: String, value: Long = 0) {
        try {
            store.trace(id, code, value)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A diagnostic failure is never a reason to stop audio.
        }
    }

    suspend fun process(
        session: Meeting,
        previous: Detail? = null,
        stop: CompletableDeferred<Unit>? = null,
        onSealed: () -> Unit = {}
    ) = supervisorScope {
        val id = session.id
        val file = context.recording(id)
        val live = previous == null
        val recorder: Recorder? = if (live) MicRecorder(context) else null
        val client = InferenceClient(context, session, sealed = !live)
        var stoppedAt = SystemClock.elapsedRealtime()
        var saved = false
        val count = AtomicLong(0)
        try {
            // A restart during replay must still attribute the previous evidence to its own model.
            store.save(if (previous == null) session else session.copy(profile = previous.meeting.profile))
            saved = true
            if (recorder != null) {
                val requestedStop = requireNotNull(stop)
                val requestedAt = SystemClock.elapsedRealtime()
                waitingForTextSince = requestedAt
                val opening = async(Dispatchers.IO) {
                    recorder.start(
                        file,
                        onAudio = { samples ->
                            if (count.getAndAdd(samples.size.toLong()) == 0L) {
                                val elapsed = SystemClock.elapsedRealtime() - requestedAt
                                this@supervisorScope.launch { trace(id, "FIRST_AUDIO_MS", elapsed) }
                            }
                        },
                        onLevel = { level -> hub.change { it.copy(level = level) } },
                        onEvent = { message, fatal ->
                            if (fatal) requestedStop.complete(Unit)
                            this@supervisorScope.launch(Dispatchers.Main.immediate) {
                                audioProblem = true
                                warnings += message
                                hub.notice(message)
                                trace(id, if (fatal) "CAPTURE_FAILED" else "CAPTURE_INTERRUPTED",
                                    count.get() / 16)
                            }
                        }
                    )
                }
                // Start the isolated decoder while Android opens the microphone. Recording
                // never waits for the model and a failed bind still leaves capture running.
                client.connect()
                opening.await()
            } else {
                check(file.length() > 1)
                client.connect()
            }
            val incoming = async {
                try {
                    for (event in client.updates) receive(id, live, event)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    warnings += "Live processing paused. Retry from the recording."
                }
            }
            try {
                if (recorder != null) {
                    trace(id, "RECORDING_STARTED")
                    val request = requireNotNull(stop)
                    val ticker = launch {
                        var checkpoint = 0L
                        var reminded = false
                        while (isActive) {
                            val millis = count.get() / 16
                            edit(id) { it.copy(meeting = it.meeting.copy(durationMs = millis)) }
                            if (millis - checkpoint >= 30_000) {
                                checkpoint = millis
                                trace(id, "AUDIO_CHECKPOINT_MS", millis)
                            }
                            if (!reminded && millis >= 29 * 60_000) {
                                reminded = true
                                hub.notice("Recording will finish at the 30-minute limit.")
                            }
                            if (millis >= 30 * 60_000) request.complete(Unit)
                            delay(200)
                        }
                    }
                    request.await()
                    stoppedAt = SystemClock.elapsedRealtime()
                    ticker.cancel()
                    withContext(Dispatchers.IO) { recorder.stop() }
                    onSealed()
                    client.finishAudio()
                    trace(id, "STOPPED")
                }
                val duration = withContext(Dispatchers.IO) { file.length() / 32L }
                val closing = session.copy(
                    stage = Stage.PROCESSING, durationMs = duration,
                    message = if (live) "Finishing the last words…" else "Replaying the saved recording…"
                )
                edit(id) { it.copy(meeting = closing) }
                // A bounded wait protects the operator if a native worker disconnects or hangs.
                val budget = processingBudgetMs(live, duration)
                if (withTimeoutOrNull(budget) { incoming.await(); true } == null) {
                    incoming.cancel()
                    warnings += "Processing took too long. Retry from the saved audio."
                }
                finish(closing, previous, stoppedAt)
            } finally {
                incoming.cancel()
            }
        } catch (cancel: CancellationException) {
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) { runCatching { recorder?.stop() } }
                val restore = (previous?.meeting ?: session).copy(stage = Stage.INTERRUPTED,
                    durationMs = file.length() / 32L, message = "Interrupted. Check the saved recording.")
                if (saved) runCatching { store.save(restore) }
                hub.change { state ->
                    val detail = previous ?: state.current
                    if (detail?.meeting?.id == id) state.copy(current = detail.copy(meeting = restore),
                        busy = false, partial = "", level = 0f) else state
                }
            }
            throw cancel
        } catch (_: Exception) {
            if (!saved) {
                if (previous == null) hub.startFailed() else {
                    hub.change { it.copy(current = previous, busy = false) }
                    hub.notice("Could not start offline processing. Check available storage.")
                }
            } else {
                val duration = file.length() / 32L
                val explanation = when {
                    duration <= 0 -> "No audio was saved. Check the microphone and free space."
                    previous != null -> "Retry failed. Previously saved results retained."
                    else -> "Processing was interrupted. You can retry from the saved recording."
                }
                val restored = (previous?.meeting ?: session).copy(
                    stage = Stage.INTERRUPTED, durationMs = duration, message = explanation
                )
                val written = runCatching { store.save(restored) }.isSuccess
                hub.change { state ->
                    val detail = previous ?: state.current ?: Detail(restored, emptyList(), emptyList())
                    state.copy(current = detail.copy(meeting = restored), busy = false, partial = "", level = 0f)
                }
                if (written) runCatching { hub.show(id) }
            }
        } finally {
            client.close()
            withContext(NonCancellable + Dispatchers.IO) { runCatching { recorder?.close() } }
        }
    }

    // Start to first UI state update includes initial silence. It is not word latency.
    private suspend fun firstText(id: String) {
        val started = waitingForTextSince ?: return
        waitingForTextSince = null
        trace(id, "FIRST_TEXT_MS", SystemClock.elapsedRealtime() - started)
    }

    private suspend fun receive(id: String, live: Boolean, event: Update) {
        when (event.kind) {
            // A rejected draft is a completed evidence check. Only operational
            // warnings and interrupted runs need the retry affordance.
            Update.Kind.TRACE -> trace(id, event.text, event.value)
            Update.Kind.PARTIAL -> if (live) {
                hub.change { it.copy(partial = event.text) }
                if (event.text.isNotBlank()) firstText(id)
            }
            Update.Kind.TURN -> {
                val turn = requireNotNull(event.turn)
                spoken.add(turn)
                if (live) {
                    edit(id) { it.copy(turns = it.turns + turn) }
                    if (turn.text.isNotBlank()) firstText(id)
                    try {
                        store.append(id, turn)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        warnings += "A transcript checkpoint failed. Verify the final recording."
                    }
                }
            }
            Update.Kind.LABEL -> delivered.label(requireNotNull(event.turn))
            Update.Kind.LABELS_COMPLETE -> delivered.seal(event.value)
            Update.Kind.FACT -> delivered.draft(requireNotNull(event.fact))
            Update.Kind.PROGRESS -> edit(id) { it.copy(meeting = it.meeting.copy(message = event.text)) }
            Update.Kind.WARNING -> {
                warnings += event.text
                hub.notice(event.text)
            }
            Update.Kind.DONE -> {
                complete = event.text.isEmpty()
                if (!complete) {
                    warnings += event.text
                    hub.notice(event.text)
                }
            }
        }
    }

    private suspend fun finish(meeting: Meeting, previous: Detail?, stoppedAt: Long) {
        val id = meeting.id
        val (labelled, confirmed) = delivered.finish(complete)
        val turns = labelled.ifEmpty { spoken.toList() }
        val unfinishedTranscript = previous == null && labelled.isEmpty() && spoken.isNotEmpty()
        if (unfinishedTranscript && warnings.isEmpty()) warnings += "Transcript incomplete. Retry from the saved audio."
        if (turns.isEmpty() && warnings.isEmpty()) warnings += "No clear speech was detected."
        val keepPrior = keepExistingResult(previous, complete, labelled, confirmed, warnings.isNotEmpty())
        if (audioProblem) warnings += "Check the affected part of the recording."
        val result = finishState(meeting, previous, keepPrior, complete, warnings)
        // A raw checkpoint stays playable, but reopening must not infer tasks from half a meeting.
        val saved = if (unfinishedTranscript) result.copy(stage = Stage.INTERRUPTED) else result
        withContext(NonCancellable) {
            var retainedPrior = keepPrior
            var committed = saved
            try {
                if (keepPrior || turns.isEmpty()) store.save(saved)
                else store.result(id, turns, confirmed, finalState = saved)
            } catch (rollback: RetainPreviousResult) {
                if (previous == null) throw rollback
                retainedPrior = true
                committed = finishState(meeting, previous, true, complete, warnings)
                store.save(committed)
            }
            if (retainedPrior) trace(id, "RETRY_RETAINED")
            // Run the same guarded, append-only recovery as Open before the first display.
            // A failed recovery must never undo the already committed transcript or notes.
            val recoveryFailed = !retainedPrior && labelled.isNotEmpty() &&
                confirmed.none { it.type == FactType.ACTION } && runCatching {
                    store.recoverActions(id, reviewOnly = true)
                }.isFailure
            // A retry can preserve corrections or suppress rejected claims. Count the saved outcome.
            val retained = if (retainedPrior) previous?.turns.orEmpty() else turns
            val gaps = retained.count { it.audioOnlyOverlap }
            trace(id, "TURN_COUNT", (retained.size - gaps).toLong())
            trace(id, "OVERLAP_COUNT", (retained.count { it.overlap } - gaps).toLong())
            trace(id, "AUDIO_ONLY_COUNT", gaps.toLong())
            trace(id, "UNASSIGNED_COUNT", retained.count { it.speaker == null && !it.overlap }.toLong())
            trace(id, "FINISH_MS", SystemClock.elapsedRealtime() - stoppedAt)
            // A display refresh failure must not overwrite the successfully committed result.
            try {
                hub.show(id)
                if (recoveryFailed) hub.notice("Could not check for missed tasks. Your saved notes are still here.")
                if (retainedPrior && complete && warnings.isEmpty()) {
                    hub.notice("The new result was less certain. Your earlier notes are still here.")
                }
            } catch (_: Exception) {
                hub.change { state ->
                    val recent = (state.recent.filterNot { it.id == id } + committed)
                        .sortedByDescending { it.startedAt }
                    state.copy(current = null, recent = recent, busy = false, level = 0f,
                        partial = "", diagnostics = emptyList(),
                        status = "Meeting saved. Reopen it to refresh your notes.")
                }
            }
        }
    }
}
