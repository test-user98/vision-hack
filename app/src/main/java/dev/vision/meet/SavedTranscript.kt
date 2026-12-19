package dev.vision.meet

import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Private, single-request Binder payload. Never truncate a meeting to fit a transaction. */
internal object SavedTranscript {
    private const val LIMIT = 384 * 1024

    fun encode(turns: List<Turn>): ByteArray? {
        if (!valid(turns)) return null
        return Json.encodeToString(turns).encodeToByteArray().takeIf { it.size <= LIMIT }
    }

    fun decode(bytes: ByteArray): List<Turn> {
        require(bytes.size in 1..LIMIT)
        return Json.decodeFromString<List<Turn>>(bytes.decodeToString(throwOnInvalidSequence = true))
            .also { require(valid(it)) }
    }

    private fun valid(turns: List<Turn>) = turns.isNotEmpty() &&
        turns.distinctBy(Turn::id).size == turns.size && turns.all {
            it.id > 0 && it.startMs >= 0 && it.endMs > it.startMs && it.text.isNotBlank() &&
                !it.overlap && it.wordTimesMs.isEmpty()
        }

    suspend fun summarise(notes: NotesEngine, input: ByteArray, startedAt: Long): List<Fact> {
        val turns = decode(input)
        check(notes.available())
        return notes.summarise(turns, startedAt).filter { it.type == FactType.POINT && !it.review }
    }

    /** A closed connection or a model error discards even apparently valid partial results.
     * Room separately checks each claim against the complete, still-current evidence. */
    suspend fun collect(updates: ReceiveChannel<Update>): List<Fact>? {
        val points = mutableListOf<Fact>()
        for (update in updates) when (update.kind) {
            Update.Kind.TRACE -> continue
            Update.Kind.FACT -> {
                val fact = update.fact ?: return null
                if (points.size >= 3 || fact.type != FactType.POINT || fact.review ||
                    fact.evidence.isEmpty() || fact.text.isBlank()) return null
                points += fact
            }
            Update.Kind.DONE -> return points.takeIf { update.text.isEmpty() }
            else -> return null
        }
        return null
    }
}
