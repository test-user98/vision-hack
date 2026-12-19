package dev.vision.meet.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import dev.vision.meet.Player
import java.io.File
import java.io.RandomAccessFile

/** Streams only the selected evidence span. A new request cancels the previous one. */
class PcmPlayer(private val onFailure: (String) -> Unit = {}) : Player {
    @Volatile private var worker: Thread? = null
    private var closed = false

    @Synchronized
    override fun play(file: File, startMs: Long, endMs: Long, onComplete: () -> Unit) {
        check(!closed)
        stop()
        val next = Thread({
            var failed = false
            try {
                RandomAccessFile(file, "r").use { input ->
                    val range = Pcm16.range(input.length(), startMs, endMs)
                    check(range.start < range.endExclusive)
                    input.seek(range.start)
                    stream(input, range.endExclusive - range.start)
                }
            } catch (_: Exception) {
                failed = true
            } finally {
                synchronized(this@PcmPlayer) {
                    if (worker === Thread.currentThread()) {
                        worker = null
                        if (failed) runCatching { onFailure("Cannot play this part of the recording.") }
                        onComplete()
                    }
                }
            }
        }, "minutes-evidence")
        worker = next
        next.start()
    }

    @Synchronized
    override fun stop() {
        val previous = worker
        worker = null
        previous?.interrupt()
    }

    @Synchronized
    override fun close() {
        closed = true
        stop()
    }

    private fun stream(input: RandomAccessFile, bytesToPlay: Long) {
        val minimum = AudioTrack.getMinBufferSize(
            Pcm16.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        check(minimum > 0)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(Pcm16.RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minimum, Pcm16.BYTES_PER_SECOND / 8))
            .build()
        try {
            if (worker !== Thread.currentThread()) return
            track.play()
            val data = ByteArray(3_200)
            var remaining = bytesToPlay
            // Prime clips shorter than the hardware startup threshold with trailing silence.
            var padding = (track.bufferSizeInFrames * 2L - bytesToPlay).coerceAtLeast(0L)
            while (remaining > 0 || padding > 0) {
                if (worker !== Thread.currentThread()) return
                val count: Int
                if (remaining > 0) {
                    count = minOf(remaining, data.size.toLong()).toInt()
                    input.readFully(data, 0, count)
                    remaining -= count
                } else {
                    count = minOf(padding, data.size.toLong()).toInt()
                    data.fill(0)
                    padding -= count
                }
                write(track, data, count)
            }
            // A successful write only means Android queued the frames.
            val deadline = SystemClock.elapsedRealtime() + 3_000
            while (track.playbackHeadPosition.toLong() < bytesToPlay / 2L) {
                if (worker !== Thread.currentThread()) return
                check(SystemClock.elapsedRealtime() < deadline)
                Thread.sleep(5)
            }
        } finally {
            runCatching {
                track.pause()
                track.flush()
            }
            track.release()
        }
    }

    private fun write(track: AudioTrack, samples: ByteArray, length: Int) {
        var offset = 0
        var lastWrite = SystemClock.elapsedRealtime()
        while (offset < length && worker === Thread.currentThread()) {
            val n = track.write(samples, offset, length - offset, AudioTrack.WRITE_NON_BLOCKING)
            check(n >= 0)
            if (n == 0) {
                check(SystemClock.elapsedRealtime() - lastWrite < 2_000)
                Thread.sleep(5)
            } else {
                offset += n
                lastWrite = SystemClock.elapsedRealtime()
            }
        }
    }
}
