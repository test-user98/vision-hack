package dev.vision.meet

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

/** Each callback crosses the binder one utterance or fact at a time. Audio never crosses it. */
@Serializable
internal data class Update(
    val kind: Kind, val text: String = "", val value: Long = 0L,
    val turn: Turn? = null, val fact: Fact? = null
) {
    enum class Kind { PARTIAL, TURN, LABEL, FACT, PROGRESS, WARNING, TRACE, DONE }
}

/** The recording is also the queue. A slow model only moves its own file cursor. */
internal class Pipeline(
    private val speech: SpeechEngine,
    private val speakers: SpeakerEngine,
    private val notes: NotesEngine,
    private val now: () -> Long,
    private val emit: (Update) -> Unit
) {
    private fun metric(name: String, start: Long) =
        emit(Update(Update.Kind.TRACE, name, now() - start))

    private fun warn(event: String, message: String) {
        emit(Update(Update.Kind.TRACE, event))
        emit(Update(Update.Kind.WARNING, message))
    }

    suspend fun run(file: File, startedAt: Long, sealed: () -> Boolean) {
        if (!speech.available()) {
            warn("STT_SKIPPED", "Speech files are missing. Install the model pack and retry.")
            return
        }
        val words = mutableListOf<Turn>()
        val started = now()
        val replay = sealed()
        try {
            speech.start(
                onPartial = { if (!replay) emit(Update(Update.Kind.PARTIAL, it)) },
                onTurn = { turn ->
                    words.add(turn)
                    emit(Update(Update.Kind.TURN, turn = turn))
                }
            ).use { decoder ->
                metric("STT_LOAD_MS", started)
                feed(file, decoder, sealed)
                decoder.finish()
            }
            if (replay) metric("STT_REPLAY_MS", started)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            warn("STT_FAILED", "Transcription stopped. You can retry from the saved audio.")
            return
        }
        if (words.isEmpty()) {
            warn("STT_FAILED", "No intelligible speech was detected. Check the recording.")
            return
        }
        emit(Update(Update.Kind.PROGRESS, "Matching voices to the transcript…"))
        val turns = label(file, words)
        turns.forEach { emit(Update(Update.Kind.LABEL, turn = it)) }
        if (!notes.available()) {
            warn("NOTES_SKIPPED", "Notes model missing. The transcript is available.")
            return
        }
        emit(Update(Update.Kind.PROGRESS, "Checking decisions, owners and dates…"))
        val notesStart = now()
        try {
            val facts = notes.generate(turns, startedAt)
            val ids = turns.associateBy(Turn::id)
            require(facts.distinctBy(Fact::id).size == facts.size)
            require(facts.all { it.evidence.isNotEmpty() && it.evidence.all(ids::containsKey) })
            if (facts.isEmpty()) warn("NOTES_FAILED", "No supported notes found. Review the transcript.")
            facts.forEach { fact ->
                val uncertain = fact.evidence.any { ids.getValue(it).overlap }
                val unknown = fact.owner?.startsWith("Speaker ") == true &&
                    fact.evidence.none { ids.getValue(it).speaker == fact.owner.removePrefix("Speaker ") }
                val checked = fact.copy(review = fact.review || uncertain || unknown)
                emit(Update(Update.Kind.FACT, fact = checked))
            }
            metric("NOTES_MS", notesStart)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            warn("NOTES_FAILED", "Could not verify the notes. Review the transcript or try again.")
        }
    }

    private fun label(file: File, turns: List<Turn>): List<Turn> {
        if (speakers.available()) {
            val start = now()
            try {
                val output = speakers.label(file, turns)
                require(output.isNotEmpty() && output.distinctBy(Turn::id).size == output.size)
                metric("SPEAKER_MS", start)
                if (output.none { it.speaker != null }) {
                    warn("SPEAKER_FAILED", "Voices could not be distinguished reliably.")
                }
                return output
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                warn("SPEAKER_FAILED", "Voice matching failed. Check any owner assignments.")
            }
        } else {
            warn("SPEAKER_SKIPPED", "Speaker models unavailable. Check owner assignments.")
        }
        return turns
    }

    private suspend fun feed(file: File, decoder: StreamingSpeech, sealed: () -> Boolean) {
        val block = ByteArray(3200)
        val buffer = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        var nextLagCheck = now() + 5_000
        RandomAccessFile(file, "r").use { source ->
            while (true) {
                currentCoroutineContext().ensureActive()
                // Read the seal first: a true value guarantees the writer has flushed the tail.
                val terminal = sealed()
                val pending = (source.length() - source.filePointer) and -2L
                if (pending <= 0) {
                    if (terminal) break
                    delay(35)
                    continue
                }
                val bytes = minOf(block.size.toLong(), pending).toInt()
                source.readFully(block, 0, bytes)
                val samples = ShortArray(bytes / 2)
                buffer.position(0)
                buffer.get(samples)
                decoder.accept(samples)
                if (!terminal && now() >= nextLagCheck) {
                    emit(Update(Update.Kind.TRACE, "STT_LAG_MS", (source.length() - source.filePointer) / 32))
                    nextLagCheck = now() + 5_000
                }
            }
        }
    }
}
