package dev.vision.meet.speech

import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import dev.vision.meet.SpeechEngine
import dev.vision.meet.SpeechHint
import dev.vision.meet.StreamingSpeech
import dev.vision.meet.Turn
import java.io.File

private const val RATE = 16_000
private const val LEAD_MS = 240L

// A reset at or beyond the recording's end would leave late tokens with no real audio interval.
internal fun canResetEndpoint(finishing: Boolean, decodedMs: Long, recordedMs: Long) =
    !finishing || decodedMs < recordedMs

class SherpaSpeech(
    root: File, fast: Boolean = false, private val hint: SpeechHint = SpeechHint.MIXED,
    private val blankPenalty: Float = 0f, private val beam: Boolean = false,
) : SpeechEngine {
    // A profile pins the encoder, its byte length and the sample-clock advance
    // together. Both exports share the original decoder, joiner and vocabulary.
    private val stepMs = if (fast) 160L else 560L
    private val encoderBytes = if (fast) 657_601_518L else 657_601_403L
    private val folder = File(root, "speech")
    private val encoder = File(if (fast) File(root, "speech-fast") else folder, "encoder.int8.onnx")
    private val decoder = File(folder, "decoder.int8.onnx")
    private val joiner = File(folder, "joiner.int8.onnx")
    private val tokens = File(folder, "tokens.txt")

    // Deployment checks SHA-256. Reject missing, partial or swapped profiles before JNI.
    override fun available() = encoder.length() == encoderBytes &&
        decoder.length() == 14_978_075L && joiner.length() == 9_504_438L &&
        tokens.length() == 131_440L

    internal fun config() = OnlineRecognizerConfig(
        decodingMethod = if (beam) "modified_beam_search" else "greedy_search",
        maxActivePaths = 4,
        blankPenalty = blankPenalty,
        modelConfig = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(
                encoder = encoder.path, decoder = decoder.path, joiner = joiner.path,
            ),
            tokens = tokens.path, numThreads = 3,
        ),
        endpointConfig = EndpointConfig(
            rule1 = EndpointRule(false, 2.4f, 0f),
            rule2 = EndpointRule(true, 0.9f, 0f),
            rule3 = EndpointRule(false, 0f, 15f),
        ),
    )

    override fun start(onPartial: (String) -> Unit, onTurn: (Turn) -> Unit): StreamingSpeech {
        check(available()) { "Speech model files missing or incomplete" }
        val recognizer = OnlineRecognizer(config = config())
        try {
            val stream = recognizer.createStream()
            try {
                stream.setOption("language", hint.code)
                // Retain acoustic context across boundaries in continuous speech.
                stream.setOption("keep_encoder_states", "1")
                stream.acceptWaveform(FloatArray((LEAD_MS * RATE / 1000).toInt()), RATE)
                return Session(recognizer, stream, stepMs, onPartial, onTurn)
            } catch (failure: Throwable) {
                stream.release()
                throw failure
            }
        } catch (failure: Throwable) {
            recognizer.release()
            throw failure
        }
    }
}

/** Single worker owns the JNI objects. Only a completed utterance is durable. */
private class Session(
    private val recognizer: OnlineRecognizer,
    private val stream: OnlineStream,
    private val stepMs: Long,
    private val partial: (String) -> Unit,
    private val committed: (Turn) -> Unit,
) : StreamingSpeech {
    private var closed = false
    private var finished = false
    private var accepted = 0L
    private var decodedMs = -LEAD_MS
    private var segmentMs = -LEAD_MS
    private var nextId = 1L
    private var draft = ""

    override fun accept(samples: ShortArray) {
        check(!closed && !finished)
        var first = 0
        while (first < samples.size) {
            val size = minOf(samples.size - first, RATE / 10)
            val floats = FloatArray(size) { samples[first + it] / 32768f }
            stream.acceptWaveform(floats, RATE)
            accepted += size
            first += size
            decode()
        }
    }

    private fun decode() {
        while (recognizer.isReady(stream)) {
            recognizer.decode(stream)
            // Never timestamp with callback time. Disk replay can run faster than real time.
            decodedMs += stepMs
            if (recognizer.isEndpoint(stream) && canResetEndpoint(finished, decodedMs, accepted * 1000 / RATE)) {
                commit()
                recognizer.reset(stream)
                segmentMs = decodedMs
            } else if (!finished) {
                show(recognizer.getResult(stream).text.trim())
            }
        }
    }

    private fun show(text: String) {
        if (draft != text) {
            draft = text
            partial(text)
        }
    }

    private fun commit() {
        val result = recognizer.getResult(stream)
        val endMs = minOf(decodedMs, accepted * 1000 / RATE)
        val turn = timedTurn(
            nextId, segmentMs, endMs, result.text, result.tokens, result.timestamps,
        )
        show("")
        if (turn != null) {
            nextId++
            committed(turn)
        }
    }

    override fun finish() {
        if (closed || finished) return
        finished = true
        if (accepted == 0L) return
        // The final audio may be shorter than the encoder window. Padding is decode-only.
        stream.acceptWaveform(FloatArray(RATE * 3 / 2), RATE)
        stream.inputFinished()
        decode()
        commit()
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            stream.release()
        } finally {
            recognizer.release()
        }
    }
}
