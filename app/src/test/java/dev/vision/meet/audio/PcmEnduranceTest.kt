package dev.vision.meet.audio

import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Exercise the production disk writer at both time limits without a microphone or user data. */
class PcmEnduranceTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun halfHourIsByteExactAfterRestartAtFiveMinutes() {
        val file = temp.newFile()
        val expected = MessageDigest.getInstance("SHA-256")
        val samples = ShortArray(Pcm16.SAMPLES_PER_FRAME) { (it * 379).toShort() }
        val encoded = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        val five = 300 * Pcm16.RATE / samples.size
        val thirty = 6 * five
        for (frames in listOf(0 until five, five until thirty)) {
            if (frames.first > 0) {
                // A partial last sample from an interrupted write is never a playable sample.
                FileOutputStream(file, true).use { it.write(0x7f) }
            }
            PcmSink(file).use { output ->
                assertEquals(frames.first.toLong() * samples.size * 2, output.size)
                for (frame in frames) {
                    samples[0] = frame.toShort()
                    samples[1] = (frame ushr 16).toShort()
                    encoded.asShortBuffer().put(samples)
                    expected.update(encoded.array())
                    output.append(samples)
                }
            }
            assertEquals((frames.last + 1L) * samples.size * 2, file.length())
        }
        assertEquals(57_600_000L, file.length())
        val actual = MessageDigest.getInstance("SHA-256")
        val block = ByteArray(65536)
        file.inputStream().use { input ->
            while (true) {
                val count = input.read(block)
                if (count == -1) break
                actual.update(block, 0, count)
            }
        }
        assertArrayEquals(expected.digest(), actual.digest())
    }
}
