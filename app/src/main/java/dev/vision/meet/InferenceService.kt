package dev.vision.meet

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import dev.vision.meet.notes.LocalNotes
import dev.vision.meet.speech.ParakeetSpeech
import dev.vision.meet.speech.SherpaSpeakers
import dev.vision.meet.speech.SherpaSpeech
import dev.vision.meet.speech.WhisperSpeech
import java.io.Closeable
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal fun Context.recording(id: String): File {
    require(UUID.fromString(id).toString() == id)
    return File(noBackupFilesDir, "audio/$id.pcm")
}

private const val EXECUTE = 1
private const val SEAL = 2
private const val UPDATE = 3
private const val SUMMARISE = 4

/** Profile selection is pinned per run. The coordinator only sees the three domain interfaces. */
internal class Models(
    val speech: SpeechEngine,
    val speakers: SpeakerEngine,
    val notes: NotesEngine
) {
    fun readiness() = linkedMapOf(
        "Live transcription" to speech.available(),
        "Speaker labels" to speakers.available(),
        "Meeting notes" to notes.available()
    )

    companion object {
        /** One recogniser per run. Experimental weights never load alongside live speech. */
        internal fun speechFor(
            root: File, run: RunProfile, onEmpty: (() -> Unit)? = null,
        ): SpeechEngine = when (run.preset) {
            "whisper", "turbo", "trelis" -> WhisperSpeech(
                root, run.hint, WhisperSpeech.Pack.entries.single { it.folder == run.preset }, onEmpty,
            )
            "parakeet" -> ParakeetSpeech(root, onEmpty = onEmpty)
            else -> SherpaSpeech(root, fast = run.preset == "fast", hint = run.hint,
                blankPenalty = run.blankPenalty, beam = run.preset == "beam")
        }

        fun create(context: Context, profile: String, log: (String) -> Unit = {}): Models {
            val root = File(context.noBackupFilesDir, "models")
            val run = RunProfile.parse(profile)
            return Models(
                speechFor(root, run),
                SherpaSpeakers(root, speakerCount = run.speakerCount),
                LocalNotes(context, root, preferGpu = run.preset != "cpu", onEvent = log)
            )
        }
    }
}

/**
 * Private bound service in :inference. An abort in an ONNX or GPU library cannot bring down
 * the recorder process. The recorder outlives this service and can replay the PCM on demand.
 */
class InferenceService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var sealed = AtomicBoolean()
    private var job: Job? = null
    private val incoming by lazy {
        Messenger(Handler(Looper.getMainLooper()) { request ->
            when (request.what) {
                EXECUTE, SUMMARISE -> execute(request)
                SEAL -> sealed.set(true)
            }
            true
        })
    }

    override fun onBind(intent: Intent): IBinder = incoming.binder

    private fun execute(request: Message) {
        val reply = request.replyTo ?: return
        val data = request.data
        val id = data.getString("id") ?: return
        val start = data.getLong("time")
        val profile = data.getString("profile") ?: "balanced"
        val summaryOnly = request.what == SUMMARISE
        val transcript = data.getByteArray("transcript")
        val seal = AtomicBoolean(data.getBoolean("sealed"))
        sealed = seal
        val previous = job
        previous?.cancel()
        job = scope.launch {
            fun send(update: Update) {
                val payload = Json.encodeToString(update)
                val msg = Message.obtain(null, UPDATE)
                msg.data = Bundle().apply { putString("payload", payload) }
                reply.send(msg)
            }
            try {
                previous?.join()
                val models = Models.create(this@InferenceService, profile) {
                    send(Update(Update.Kind.TRACE, it))
                }
                if (summaryOnly) {
                    SavedTranscript.summarise(models.notes, requireNotNull(transcript), start).forEach {
                        send(Update(Update.Kind.FACT, fact = it))
                    }
                } else {
                    val pipeline = Pipeline(models.speech, models.speakers, models.notes,
                        SystemClock::elapsedRealtime, ::send)
                    pipeline.run(recording(id), start, seal::get)
                }
                send(Update(Update.Kind.DONE))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                runCatching { send(Update(Update.Kind.DONE, "Model stopped. Retry from the recording.")) }
            }
        }
    }

    override fun onUnbind(intent: Intent): Boolean {
        job?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/** One connection per run. A stale process cannot deliver callbacks to a later meeting. */
internal class InferenceClient(
    private val context: Context,
    private val meeting: Meeting,
    private var sealed: Boolean,
    private val summaryInput: ByteArray? = null
) : ServiceConnection, Closeable {
    val updates = Channel<Update>(Channel.UNLIMITED)
    private var remote: Messenger? = null
    private var bound = false
    private var ended = false
    private val replies = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what == UPDATE && !ended) {
            val update = runCatching {
                Json.decodeFromString<Update>(requireNotNull(message.data.getString("payload")))
            }.getOrNull()
            if (update == null) failed() else {
                updates.trySend(update)
                if (update.kind == Update.Kind.DONE) {
                    ended = true
                    updates.close()
                }
            }
        }
        true
    })

    fun connect() {
        bound = runCatching {
            context.bindService(Intent(context, InferenceService::class.java), this, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) failed()
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        if (ended || !bound) return
        remote = Messenger(service)
        val msg = Message.obtain(null, if (summaryInput == null) EXECUTE else SUMMARISE)
        msg.replyTo = replies
        msg.data = Bundle().apply {
            putString("id", meeting.id)
            putLong("time", meeting.startedAt)
            putString("profile", meeting.profile)
            putBoolean("sealed", sealed)
            if (summaryInput != null) putByteArray("transcript", summaryInput)
        }
        runCatching { remote!!.send(msg) }.onFailure { failed() }
    }

    fun finishAudio() {
        sealed = true
        runCatching { remote?.send(Message.obtain(null, SEAL)) }.onFailure { failed() }
    }

    override fun onServiceDisconnected(name: ComponentName) = failed()
    override fun onBindingDied(name: ComponentName) = failed()
    override fun onNullBinding(name: ComponentName) = failed()

    private fun failed() {
        if (ended) return
        ended = true
        updates.trySend(Update(Update.Kind.DONE, "AI processing was interrupted. Retry from the recording."))
        updates.close()
    }

    override fun close() {
        ended = true
        updates.close()
        if (bound) context.unbindService(this)
        bound = false
        remote = null
    }
}
