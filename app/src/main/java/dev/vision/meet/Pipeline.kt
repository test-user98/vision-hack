package dev.vision.meet

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/** Each callback crosses the binder one utterance or fact at a time. Audio never crosses it. */
@Serializable
internal data class Update(
    val kind: Kind, val text: String = "", val value: Long = 0L,
    val turn: Turn? = null, val fact: Fact? = null
) {
    enum class Kind { PARTIAL, TURN, LABEL, LABELS_COMPLETE, FACT, PROGRESS, WARNING, TRACE, DONE }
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
        val startup = if (replay) null else CaptionStart()
        try {
            speech.start(
                onPartial = { text ->
                    if (startup != null) {
                        emit(Update(Update.Kind.PARTIAL, text))
                        startup.firstText(text)
                    }
                },
                onTurn = { turn ->
                    words.add(turn)
                    emit(Update(Update.Kind.TURN, turn = turn))
                    startup?.firstText(turn.text)
                }
            ).use { decoder ->
                val loadMs = now() - started
                val queuedMs = if (startup != null) file.length() / 32L else null
                emit(Update(Update.Kind.TRACE, "STT_LOAD_MS", loadMs))
                if (queuedMs != null) emit(Update(Update.Kind.TRACE, "STT_START_LAG_MS", queuedMs))
                feed(file, decoder, sealed, startup)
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
        emit(Update(Update.Kind.LABELS_COMPLETE, value = turns.size.toLong()))
        // Only recognised words can be used as generated evidence. Retain all source IDs.
        val spoken = turns.filterNot { it.audioOnlyOverlap }
        emit(Update(Update.Kind.PROGRESS, "Checking decisions, owners and dates…"))
        val notesStart = now()
        try {
            val generated = try {
                if (notes.available()) notes.generateWithContext(turns, startedAt) else {
                    warn("NOTES_SKIPPED", "Notes model missing. Check the tasks against the recording.")
                    null
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                warn("NOTES_FAILED", "Summary model unavailable. Check the tasks against the recording.")
                null
            }
            val proposed = generated ?: dev.vision.meet.notes.CaptionContext.supplement(turns, emptyList())
                .filter { it.type == FactType.ACTION }
                .map { it.copy(review = true) }
                .also { if (it.isNotEmpty()) emit(Update(Update.Kind.TRACE, "EXPLICIT_RECOVERY")) }
            val ids = spoken.associateBy(Turn::id)
            // Only a unique, independently cited item can cross the process boundary. Ambiguous
            // IDs invalidate both colliding rows. A bad sibling cannot erase a good commitment.
            val counts = proposed.groupingBy(Fact::id).eachCount()
            val facts = proposed.filter { fact ->
                counts[fact.id] == 1 && fact.id > 0 && fact.text.isNotBlank() &&
                    fact.evidence.isNotEmpty() && fact.evidence.distinct().size == fact.evidence.size &&
                    fact.evidence.all { ids[it]?.text?.isNotBlank() == true }
            }
            if (facts.size != proposed.size) {
                emit(Update(Update.Kind.TRACE, "INVALID_FACT_COUNT", (proposed.size - facts.size).toLong()))
                if (facts.isEmpty()) warn("NOTES_FAILED", "Could not verify the notes. Review the transcript.")
            }
            if (facts.isEmpty()) emit(Update(Update.Kind.TRACE, "NO_SUPPORTED_NOTES"))
            emit(Update(Update.Kind.TRACE, "SUMMARY_POINT_COUNT", facts.count {
                it.type == FactType.POINT && !it.review && it.evidence.none { id -> ids.getValue(id).overlap }
            }.toLong()))
            facts.forEach { fact ->
                val check = ReviewPolicy.check(fact, fact.evidence.map(ids::getValue))
                if (check != null) emit(Update(Update.Kind.TRACE, "REVIEW_${check.name}"))
                emit(Update(Update.Kind.FACT, fact = fact.copy(review = check != null)))
            }
            if (generated != null) metric("NOTES_MS", notesStart)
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

    // Position supplied to the decoder, including its lookahead. Never a word timestamp.
    private inner class CaptionStart {
        var submittedBytes = 0L
        var waiting = true
            private set

        fun firstText(text: String) {
            if (waiting && text.isNotBlank()) {
                waiting = false
                emit(Update(Update.Kind.TRACE, "FIRST_INPUT_MS", submittedBytes / 32L))
            }
        }
    }

    private suspend fun feed(
        file: File, decoder: StreamingSpeech, sealed: () -> Boolean, startup: CaptionStart?
    ) {
        // A warm service may win the race with the microphone creating the live file.
        // Never create the recording here. A missing sealed file still fails immediately.
        if (startup != null && !file.exists()) {
            withTimeoutOrNull(2_000) {
                while (!sealed() && !file.exists()) delay(20)
            }
        }
        val block = ByteArray(3200)
        val buffer = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val fastUntil = now() + 2_000
        var nextLagCheck = now() + 5_000
        RandomAccessFile(file, "r").use { source ->
            while (true) {
                currentCoroutineContext().ensureActive()
                // Read the seal first: a true value guarantees the writer has flushed the tail.
                val terminal = sealed()
                val pending = (source.length() - source.filePointer) and -2L
                if (pending <= 0) {
                    if (terminal) break
                    // Match the writer's 20 ms cadence only while awaiting the first caption.
                    delay(if (startup?.waiting == true && now() < fastUntil) 20L else 35L)
                    continue
                }
                val bytes = minOf(block.size.toLong(), pending).toInt()
                source.readFully(block, 0, bytes)
                val samples = ShortArray(bytes / 2)
                buffer.position(0)
                buffer.get(samples)
                if (startup != null) startup.submittedBytes += bytes
                decoder.accept(samples)
                if (!terminal && now() >= nextLagCheck) {
                    emit(Update(Update.Kind.TRACE, "STT_LAG_MS", (source.length() - source.filePointer) / 32))
                    nextLagCheck = now() + 5_000
                }
            }
        }
    }
}
