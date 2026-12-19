package dev.vision.meet

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SavedTranscriptTest {
    private val line = Turn(1, 10, 800, "Today the uploads were slow.", "A")
    private val point = Fact(3, FactType.POINT, "Uploads were slow.", listOf(1))
    private val done = Update(Update.Kind.DONE)
    private val got = Update(Update.Kind.FACT, fact = point)
    private fun receive(vararg events: Update): List<Fact>? = runBlocking {
        val channel = Channel<Update>(Channel.UNLIMITED)
        events.forEach { channel.send(it) }
        channel.close()
        SavedTranscript.collect(channel)
    }

    @Test fun serialisesHalfAnHourOfBilingualCaptionsAndPreservesTheirIds() {
        val rows = List(900) {
            Turn(it + 1L, it * 2000L, (it + 1) * 2000L, "आज we tested network speed on the phone.", "B")
        }
        assertEquals(rows, SavedTranscript.decode(requireNotNull(SavedTranscript.encode(rows))))
    }

    @Test fun noPartialSubmissionForOversizeInvalidOrDisputedInput() {
        assertNull(SavedTranscript.encode(emptyList()))
        assertNull(SavedTranscript.encode(listOf(line, line)))
        listOf(line.copy(endMs = 0), line.copy(id = 0), line.copy(overlap = true),
            line.copy(text = " "), line.copy(wordTimesMs = listOf(100L)),
            line.copy(text = "अ".repeat(150_000))).forEach {
            assertNull(SavedTranscript.encode(listOf(it)))
        }
        for (input in listOf(byteArrayOf(0xff.toByte()), "[]".encodeToByteArray(), byteArrayOf())) {
            assertTrue(runCatching { SavedTranscript.decode(input) }.isFailure)
        }
    }

    @Test fun modelUsesOnlyCorrectedTranscriptAndExcludesTentativeOutput() {
        val corrected = line.copy(text = "The team tested uploads today.")
        val payload = requireNotNull(SavedTranscript.encode(listOf(corrected)))
        val candidate = point.copy(review = true)
        var result = listOf(point, candidate)
        val engine = object : NotesEngine {
            override fun available() = true
            override suspend fun generate(turns: List<Turn>, startedAt: Long): List<Fact> =
                error("Saved transcript must not regenerate tasks")
            override suspend fun summarise(turns: List<Turn>, startedAt: Long): List<Fact> {
                assertEquals(listOf(corrected), turns)
                assertEquals(777L, startedAt)
                return result
            }
        }
        runBlocking {
            assertEquals(listOf(point), SavedTranscript.summarise(engine, payload, 777L))
            result = listOf(candidate)
            assertEquals(emptyList<Fact>(), SavedTranscript.summarise(engine, payload, 777L))
        }
    }

    @Test fun dropsIncompleteOrInvalidRepliesEvenAfterAGoodPoint() {
        assertNull(receive(got))
        assertNull(receive(got, done.copy(text = "Failed")))
        assertNull(receive(got, got.copy(fact = null), done))
        assertNull(receive(got, got, got, got, done))
        assertNull(receive(got, Update(Update.Kind.TURN, turn = line), done))
        for (bad in listOf(point.copy(type = FactType.ACTION), point.copy(evidence = emptyList()),
            point.copy(review = true), point.copy(text = ""))) {
            assertNull(receive(got, got.copy(fact = bad), done))
        }
        assertEquals(emptyList<Fact>(), receive(done))
        assertEquals(listOf(point), receive(Update(Update.Kind.TRACE), got, done))
    }
}
