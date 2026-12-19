package dev.vision.meet.audio

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Pcm16Test {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun storesLittleEndianAndKeepsShortFinalFrame() {
        val recording = temp.newFile()
        PcmSink(recording).use { sink ->
            sink.append(shortArrayOf(0x1234, -1, Short.MIN_VALUE))
            sink.append(shortArrayOf(Short.MAX_VALUE))
            assertEquals(8L, sink.size)
        }
        assertArrayEquals(
            byteArrayOf(0x34, 0x12, -1, -1, 0, -128, -1, 0x7f),
            recording.readBytes(),
        )
    }

    @Test
    fun reopeningAfterTornWritePreservesEveryCompleteSample() {
        val recording = temp.newFile()
        recording.writeBytes(byteArrayOf(1, 0, 2, 0, 3))
        PcmSink(recording).use { sink ->
            assertEquals(4L, sink.size)
            sink.append(shortArrayOf(4))
        }
        assertArrayEquals(byteArrayOf(1, 0, 2, 0, 4, 0), recording.readBytes())
    }

    @Test
    fun lowStorageRefusesToTouchAnExistingRecording() {
        val recording = temp.newFile()
        recording.writeBytes(byteArrayOf(1, 2, 3))
        assertThrows(PcmSink.LowStorage::class.java) {
            PcmSink(recording, reserveBytes = Long.MAX_VALUE).close()
        }
        assertArrayEquals(byteArrayOf(1, 2, 3), recording.readBytes())
    }

    @Test
    fun fullFileIsReadableBeforeCloseAtOneSecondCheckpoints() {
        val recording = File(temp.root, "meeting/recording.pcm")
        val frame = ShortArray(320) { it.toShort() }
        PcmSink(recording).use { sink ->
            repeat(3) { second ->
                repeat(50) { sink.append(frame) }
                assertEquals((second + 1) * 32_000L, recording.length())
                assertEquals(recording.length(), sink.size)
            }
        }
    }

    @Test
    fun playbackRangeIsSampleAlignedAndClampedWithoutOverflow() {
        assertEquals(ByteRange(0, 32_000), Pcm16.range(32_001, -400, 0))
        assertEquals(ByteRange(32, 64), Pcm16.range(32_000, 1, 2))
        assertEquals(ByteRange(32_000, 32_010), Pcm16.range(32_011, 1_000, 1_100))
        assertEquals(ByteRange(6_400, 6_400), Pcm16.range(32_000, 200, 100))
        assertEquals(ByteRange(0, 0), Pcm16.range(1, 0, 1))
        assertEquals(ByteRange(32_000, 32_000), Pcm16.range(32_000, Long.MAX_VALUE, 0))
        assertEquals(ByteRange(57_568_000, 57_600_000), Pcm16.range(57_600_000, 1_799_000, Long.MAX_VALUE))
    }

    @Test
    fun levelDoesNotOverflowOnFullScaleAudio() {
        assertEquals(0f, Pcm16.level(ShortArray(320)), 0f)
        assertEquals(1f, Pcm16.level(ShortArray(320) { Short.MIN_VALUE }), 0f)
        assertEquals(0.5f, Pcm16.level(shortArrayOf(4096, -4096)), 0f)
    }

    @Test
    fun overflowSignalsStopAndPreservesFinalFrame() {
        val queue = FrameQueue(capacity = 2)
        assertTrue(queue.offer(shortArrayOf(1)))
        assertTrue(queue.offer(shortArrayOf(2)))
        assertFalse(queue.offer(shortArrayOf(3)))
        queue.finish()
        val seen = mutableListOf<Int>()
        queue.drain { seen += it.single().toInt() }
        assertEquals(listOf(1, 2, 3), seen)
    }

    @Test
    fun producerDoesNotWaitForBusyWriterAndDrainRespectsOrder() {
        val queue = FrameQueue(capacity = 2)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val seen = mutableListOf<Int>()
        val writer = thread(isDaemon = true) {
            queue.drain {
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                seen += it.single().toInt()
            }
        }
        try {
            assertTrue(queue.offer(shortArrayOf(1)))
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertTrue(queue.offer(shortArrayOf(2)))
            assertTrue(queue.offer(shortArrayOf(3)))
        } finally {
            queue.finish()
            release.countDown()
            writer.join(2_000)
        }
        assertFalse(writer.isAlive)
        assertEquals(listOf(1, 2, 3), seen)
    }
}
