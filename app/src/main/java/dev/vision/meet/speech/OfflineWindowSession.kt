package dev.vision.meet.speech

import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult
import com.k2fsa.sherpa.onnx.OfflineStream
import dev.vision.meet.StreamingSpeech
import dev.vision.meet.Turn

private const val RATE = 16_000
private const val FRAME = RATE / 50 // 20 ms
private const val CONTEXT = FRAME * 8
private const val WINDOW = RATE * 16
private const val LOOKAHEAD = RATE

/** Share the recogniser for the replay, but release each independent native window immediately. */
internal fun offlineSession(
    config: OfflineRecognizerConfig,
    onTurn: (Turn) -> Unit,
    onEmpty: (() -> Unit)? = null,
    setup: (OfflineStream) -> Unit = {},
): StreamingSpeech {
    val recognizer = OfflineRecognizer(config = config)
    try {
        return OfflineWindowSession(onTurn, recognizer::release, onEmpty) { audio ->
            val stream = recognizer.createStream()
            try {
                setup(stream)
                stream.acceptWaveform(audio, RATE)
                recognizer.decode(stream)
                recognizer.getResult(stream)
            } finally {
                stream.release()
            }
        }
    } catch (failure: Throwable) {
        recognizer.release()
        throw failure
    }
}

/** Accept arbitrary block sizes from Pipeline, retaining at most one fixed PCM window. */
internal class OfflineWindowSession(
    private val onTurn: (Turn) -> Unit,
    private val release: () -> Unit,
    private val onEmpty: (() -> Unit)? = null,
    private val decode: (FloatArray) -> OfflineRecognizerResult,
) : StreamingSpeech {
    private val pcm = ShortArray(WINDOW + LOOKAHEAD)
    private var origin = 0L // recording sample index of pcm[0]
    private var size = 0
    private var firstVoice = 0
    private var lastVoiceEnd = 0
    private var activeSamples = 0
    private var nextId = 1L
    private var emptyActiveWindow = false
    private var closed = false
    private var finished = false

    override fun accept(samples: ShortArray) {
        check(!closed && !finished)
        var offset = 0
        while (offset < samples.size) {
            val take = minOf(FRAME - size % FRAME, samples.size - offset)
            samples.copyInto(pcm, size, offset, offset + take)
            size += take
            offset += take
            if (size % FRAME != 0) continue
            inspectFrame(FRAME)
            // Prefer a natural pause. Accept shorter pauses as a window grows.
            val pause = if (size - firstVoice >= RATE * 7) FRAME * 14 else FRAME * 32
            if (size - lastVoiceEnd >= pause) flush()
            else if (size == pcm.size) split(WINDOW)
        }
    }

    private fun inspectFrame(count: Int) {
        var sum = 0L
        var squares = 0L
        for (i in size - count until size) {
            val sample = pcm[i].toLong()
            sum += sample
            squares += sample * sample
        }
        // DC-corrected RMS >= 40 PCM units (about -58 dBFS). An energy gate
        // suppresses blank windows, but it cannot distinguish all noise from speech.
        if (squares * count - sum * sum >= 40L * 40 * count * count) {
            if (activeSamples == 0) firstVoice = size - count
            lastVoiceEnd = size
            activeSamples += count
        }
    }

    // Keep at least one second for the next decode instead of cutting a new
    // 20–60 ms tail off a continuous utterance and mistaking it for a click.
    private fun split(at: Int) {
        val remaining = size - at
        emitWindow(at)
        pcm.copyInto(pcm, 0, at, at + remaining)
        while (size < remaining) {
            val count = minOf(FRAME, remaining - size)
            size += count
            inspectFrame(count)
        }
    }

    private fun flush() {
        if (minOf(size, lastVoiceEnd + CONTEXT) > WINDOW) {
            split((lastVoiceEnd - LOOKAHEAD) / FRAME * FRAME)
        }
        emitWindow(size)
    }

    private fun emitWindow(consumed: Int) {
        // Ignore isolated clicks and never ask the decoder to transcribe pure silence.
        if (activeSamples >= 4 * FRAME) {
            val start = maxOf(0, firstVoice - CONTEXT)
            val end = minOf(consumed, lastVoiceEnd + CONTEXT, WINDOW)
            val audio = FloatArray(end - start) { pcm[start + it] / 32768f }
            val fromMs = (origin + start) * 1000 / RATE
            val toMs = (origin + end) * 1000 / RATE
            val turn = offlineTurn(nextId, fromMs, toMs, decode(audio))
            if (turn != null) {
                onTurn(turn)
                nextId++
            } else {
                // Reference tests count omissions while scoring the complete original audio.
                // All other callers fail closed. Pipeline also rejects an entirely empty run.
                onEmpty?.invoke() ?: error("Empty offline result for an active window")
                emptyActiveWindow = true
            }
        }
        origin += consumed
        size = 0
        firstVoice = 0
        lastVoiceEnd = 0
        activeSamples = 0
    }

    override fun finish() {
        if (closed || finished) return
        finished = true
        if (size % FRAME != 0) inspectFrame(size % FRAME)
        flush()
        check(!emptyActiveWindow || nextId > 1L) { "No offline speech recognised" }
    }

    override fun close() {
        if (closed) return
        closed = true
        pcm.fill(0)
        release()
    }
}

internal fun offlineTurn(
    id: Long, startMs: Long, endMs: Long, result: OfflineRecognizerResult,
): Turn? {
    val text = result.text.trim()
    if (startMs >= endMs || text.none { it.isLetterOrDigit() }) return null
    val window = Turn(id, startMs, endMs, text)
    val timestamps = result.timestamps
    if (timestamps.isEmpty() || timestamps.size != result.tokens.size ||
        timestamps.any { !it.isFinite() || it < 0 || it * 1000 >= endMs - startMs }) return window
    // If an adapter supplies real alignment, require exact reconstruction and distinct
    // word starts. Otherwise keep the entire source interval and leave word times empty.
    val words = timedTurn(id, startMs, endMs, text, result.tokens, timestamps)?.wordTimesMs.orEmpty()
    if (words.isEmpty() || words.zipWithNext().any { (a, b) -> b <= a }) return window
    return window.copy(wordTimesMs = words)
}
