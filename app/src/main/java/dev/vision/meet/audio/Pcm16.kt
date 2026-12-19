package dev.vision.meet.audio

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/** The on-disk format has no mutable header. Each complete sample is playable after a crash. */
internal object Pcm16 {
    const val RATE = 16_000
    const val SAMPLES_PER_FRAME = RATE / 50
    const val BYTES_PER_SECOND = RATE * 2
    private const val BYTES_PER_MS = BYTES_PER_SECOND / 1000

    fun completeBytes(length: Long): Long = length and -2L

    /** Byte offsets are half-open. Clip to complete samples before converting to bytes. */
    fun range(length: Long, startMs: Long, endMs: Long): ByteRange {
        val size = completeBytes(length)
        fun offset(ms: Long) = when {
            ms <= 0L -> 0L
            ms > size / BYTES_PER_MS -> size
            else -> ms * BYTES_PER_MS
        }
        val start = offset(startMs)
        val end = if (endMs <= 0) size else offset(endMs)
        return ByteRange(start, end.coerceAtLeast(start))
    }

    fun level(samples: ShortArray): Float {
        if (samples.isEmpty()) return 0f
        var squares = 0L
        for (sample in samples) squares += sample.toLong() * sample
        return (sqrt(squares.toDouble() / samples.size) / 8192.0).coerceAtMost(1.0).toFloat()
    }
}

internal data class ByteRange(val start: Long, val endExclusive: Long)

/** Opens an existing recording only for append. Never discard a complete sample. */
internal class PcmSink(
    file: File,
    private val reserveBytes: Long = 8L * 1024 * 1024,
) : Closeable {
    private val directory = requireNotNull(file.absoluteFile.parentFile)
    private val output: RandomAccessFile
    private val bytes = ByteBuffer.allocate(Pcm16.SAMPLES_PER_FRAME * 2)
        .order(ByteOrder.LITTLE_ENDIAN)
    private var pending = 0
    var size: Long = 0
        private set

    init {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create audio folder")
        checkSpace()
        val opened = RandomAccessFile(file, "rw")
        try {
            size = Pcm16.completeBytes(opened.length())
            if (size != opened.length()) opened.setLength(size)
            opened.seek(size)
            output = opened
        } catch (error: Exception) {
            opened.close()
            throw error
        }
    }

    fun append(samples: ShortArray) {
        require(samples.size <= Pcm16.SAMPLES_PER_FRAME)
        bytes.clear()
        for (sample in samples) bytes.putShort(sample)
        val count = bytes.position()
        output.write(bytes.array(), 0, count)
        size += count
        pending += count
        if (pending >= Pcm16.BYTES_PER_SECOND) {
            output.fd.sync()
            pending = 0
            checkSpace()
        }
    }

    private fun checkSpace() {
        if (directory.usableSpace < reserveBytes) throw LowStorage()
    }

    override fun close() = output.use { it.fd.sync() }

    class LowStorage : IOException("Not enough storage to continue recording.")
}

/**
 * Single reader, single writer. A slow disk cannot stall the microphone thread.
 * A full queue ends capture explicitly and preserves the last returned frame.
 */
internal class FrameQueue(capacity: Int = 150) {
    private val frames = ArrayBlockingQueue<ShortArray>(capacity)
    private var finalFrame: ShortArray? = null
    @Volatile private var finished = false

    fun offer(frame: ShortArray): Boolean {
        check(!finished && finalFrame == null)
        if (frames.offer(frame)) return true
        finalFrame = frame
        return false
    }

    fun finish() { finished = true }

    fun drain(consume: (ShortArray) -> Unit) {
        while (!finished || frames.isNotEmpty()) {
            frames.poll(25, TimeUnit.MILLISECONDS)?.let(consume)
        }
        finalFrame?.let(consume)
    }
}
