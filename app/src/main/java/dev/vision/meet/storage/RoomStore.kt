package dev.vision.meet.storage

import android.content.Context
import androidx.room.withTransaction
import dev.vision.meet.Detail
import dev.vision.meet.Fact
import dev.vision.meet.Meeting
import dev.vision.meet.MeetingStore
import dev.vision.meet.Stage
import dev.vision.meet.Turn
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.security.MessageDigest
import java.util.Base64

/**
 * The recorder owns the PCM file. Metadata, confirmed turns, evidence and edits live
 * here. A screen read never sees a mixture of two generations of the same meeting.
 */
class RoomStore internal constructor(private val db: MinutesDatabase) : MeetingStore, Closeable {
    constructor(context: Context) : this(MinutesDatabase.open(context))

    private val dao = db.queries()

    override suspend fun save(meeting: Meeting) = dao.save(SessionRow(meeting))

    override suspend fun recent(): List<Meeting> = dao.recent().map { it.meeting }

    override suspend fun get(id: String): Detail? = db.withTransaction {
        val session = dao.session(id) ?: return@withTransaction null
        val links = evidenceByFact(id)
        Detail(
            session.meeting,
            dao.turns(id).map { it.turn },
            dao.facts(id).map { it.toFact(links.getValue(it.id)) },
            dao.aliases(id).associate { it.speaker to it.name }
        )
    }

    override suspend fun append(id: String, turn: Turn) = db.withTransaction {
        // A delayed live callback must never overwrite a final speaker-labelled turn.
        if (dao.session(id)?.meeting?.stage == Stage.RECORDING) {
            dao.append(TurnRow(id, turn))
        }
    }

    private suspend fun evidenceByFact(id: String) =
        dao.links(id).groupBy({ it.factId }, { it.turnId })

    override suspend fun result(
        id: String, turns: List<Turn>, facts: List<Fact>, finalState: Meeting?
    ) {
        require(finalState == null || finalState.id == id)
        val byId = turns.associateBy { it.id }
        require(byId.size == turns.size) { "Duplicate transcript ID" }
        require(facts.all { fact ->
            fact.evidence.isNotEmpty() && fact.evidence.all(byId::containsKey)
        }) { "Missing source for meeting notes" }

        db.withTransaction {
            if (dao.session(id) == null) return@withTransaction
            val aliases = dao.aliases(id)
            val previous = dao.facts(id)
            val hasEdits = previous.any { it.edited }
            val original = if (aliases.isEmpty() && !hasEdits) emptyMap()
                else dao.turns(id).associate { it.turn.id to it.turn }

            // A changed cluster must never transfer an old alias to a new voice.
            for (alias in aliases) {
                val assigned = turns.filter { it.speaker == alias.speaker }
                if (assigned.isEmpty() || assigned.any { !it.sameSource(original[it.id]) }) {
                    dao.removeAlias(id, alias.speaker)
                    record(id, "ALIAS_RESET")
                }
            }
            // Each model pass numbers facts afresh. The same turn may support multiple
            // actions. Match the original wording and source, never the ordinal or ID.
            val oldLinks = if (hasEdits) evidenceByFact(id) else emptyMap()
            val rejected = dao.rejections(id).toSet()
            val accepted = if (rejected.isEmpty()) facts
                else facts.filterNot { it.signature(byId) in rejected }
            val current = accepted.mapIndexed { position, candidate ->
                val sameEvidence = previous.filter {
                    it.type == candidate.type && oldLinks[it.id] == candidate.evidence
                }
                val old = sameEvidence.singleOrNull { it.sourceText == candidate.text }
                val unique = old != null && facts.count {
                    it.type == candidate.type && it.evidence == candidate.evidence &&
                        it.text == candidate.text
                } == 1
                when {
                    old != null && old.edited && unique && candidate.evidence.all {
                        byId.getValue(it).sameSource(original[it])
                    } -> old.copy(id = candidate.id, position = position)
                    sameEvidence.any { it.edited } && (!unique || old.edited) ->
                        FactRow.from(id, position, candidate.copy(review = true), false)
                    else -> FactRow.from(id, position, candidate, false)
                }
            }

            // Shared transaction: a failed replacement rolls back the old transcript,
            // notes, citations and speaker mapping together.
            // The profile is evidence about the same run. Commit it with the citations.
            if (finalState != null) dao.save(SessionRow(finalState))
            dao.clearFacts(id)
            dao.clearTurns(id)
            dao.insertTurns(turns.map { TurnRow(id, it) })
            dao.insertFacts(current)
            dao.insertLinks(accepted.flatMap { fact ->
                fact.evidence.mapIndexed { position, turnId ->
                    EvidenceRow(id, fact.id, position, turnId)
                }
            })
        }
    }

    private fun Turn.sameSource(other: Turn?): Boolean =
        other != null && startMs == other.startMs && endMs == other.endMs &&
            text == other.text && speaker == other.speaker && overlap == other.overlap

    override suspend fun correct(id: String, fact: Fact) = db.withTransaction {
        val row = dao.facts(id).find { it.id == fact.id } ?: return@withTransaction
        val prior = row.toFact(evidenceByFact(id).getValue(fact.id))
        // A correction can change fields without quietly redirecting the source tap.
        if (prior.evidence != fact.evidence || prior.type != fact.type) return@withTransaction
        if (prior == fact && row.edited) return@withTransaction
        val sourceSignature = row.sourceSignature
            ?: prior.signature(dao.turns(id).associate { it.turn.id to it.turn })
        dao.edit(FactRow.from(id, row.position, fact, true, row.sourceText, sourceSignature))
        dao.recordFeedback(
            FeedbackRow(id, "FACT", fact.id.toString(), prior.snapshot(), fact.snapshot())
        )
        record(id, "FACT_EDIT")
    }

    override suspend fun reject(id: String, fact: Fact) = db.withTransaction {
        val row = dao.facts(id).find { it.id == fact.id } ?: return@withTransaction
        val prior = row.toFact(evidenceByFact(id).getValue(fact.id))
        if (prior != fact) return@withTransaction
        val turns = dao.turns(id).associate { it.turn.id to it.turn }
        dao.recordFeedback(
            FeedbackRow(id, "REJECT", prior.signature(turns), prior.snapshot(), null,
                sourceTarget = row.sourceSignature)
        )
        dao.deleteFact(id, fact.id)
        record(id, "FACT_REJECT")
    }

    // The same audio can receive new turn IDs on replay. Key rejections by source
    // spans and content, independent of transient IDs and model citation order.
    private fun Fact.signature(turns: Map<Long, Turn>): String {
        val fields = JSONArray().put(type.name).put(text)
            .put(owner ?: JSONObject.NULL).put(due ?: JSONObject.NULL)
        val sources = evidence.map { turns.getValue(it) }.sortedWith(
            compareBy<Turn>({ it.startMs }, { it.endMs }, { it.speaker }, { it.text }, { it.overlap })
        )
        sources.forEach { turn ->
            fields.put(JSONArray().put(turn.startMs).put(turn.endMs).put(turn.text)
                .put(turn.speaker ?: JSONObject.NULL).put(turn.overlap))
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(fields.toString().toByteArray())
        return Base64.getEncoder().encodeToString(hash)
    }

    override suspend fun rename(id: String, speaker: String, name: String) = db.withTransaction {
        if (dao.session(id) == null || speaker.isBlank()) return@withTransaction
        val prior = dao.aliases(id).find { it.speaker == speaker }?.name
        val replacement = name.trim().ifBlank { null }
        if (replacement == prior) return@withTransaction
        if (replacement == null) dao.removeAlias(id, speaker)
        else dao.saveAlias(AliasRow(id, speaker, replacement))
        dao.recordFeedback(FeedbackRow(id, "SPEAKER", speaker, prior, replacement))
        record(id, "SPEAKER_EDIT")
    }

    override suspend fun delete(id: String) = dao.delete(id)

    override suspend fun trace(id: String, event: String, value: Long) = db.withTransaction {
        if (dao.session(id) != null) record(id, event, value)
    }

    private suspend fun record(id: String, event: String, value: Long = 0L) {
        // Never persist arbitrary strings supplied by a model, exception or user as logs.
        val safe = if (event in events) event else "OTHER"
        dao.recordTrace(TraceRow(id, safe, value))
        dao.trimTraces(id)
    }

    override suspend fun diagnostics(id: String): List<String> =
        dao.traces(id).groupBy { it.event }.values.take(12).map { group ->
            val latest = group.first()
            val unit = when {
                latest.event.endsWith("_MS") -> " · ${latest.value} ms"
                latest.event.endsWith("_MB") -> " · ${latest.value} MB"
                latest.event.endsWith("_COUNT") -> " · ${latest.value}"
                group.size > 1 -> " ×${group.size}"
                else -> ""
            }
            events.getValue(latest.event) + unit
        }

    override fun close() = db.close()

    private fun Fact.snapshot(): String = JSONObject()
        .put("id", id)
        .put("type", type.name)
        .put("text", text)
        .put("owner", owner ?: JSONObject.NULL)
        .put("due", due ?: JSONObject.NULL)
        .put("review", review)
        .put("turns", JSONArray(evidence))
        .toString()

    private companion object {
        val events = mapOf(
            "RECORDING_STARTED" to "Recording started",
            "AUDIO_CHECKPOINT_MS" to "Audio checkpoint",
            "CAPTURE_GAP_MS" to "Audio gap",
            "CAPTURE_FAILED" to "Audio capture failed",
            "CAPTURE_INTERRUPTED" to "Audio interrupted",
            "STT_LOAD_MS" to "Speech model loaded",
            "STT_LAG_MS" to "Transcript lag",
            "STT_REPLAY_MS" to "Audio reprocessed",
            "STT_FAILED" to "Transcription failed",
            "STT_SKIPPED" to "Transcription skipped",
            "SPEAKER_MS" to "Speaker labelling",
            "SPEAKER_FAILED" to "Speaker labelling failed",
            "SPEAKER_SKIPPED" to "Speaker labelling skipped",
            "NOTES_MS" to "Notes generated",
            "NOTES_FAILED" to "Notes failed",
            "NOTES_SKIPPED" to "Notes skipped",
            "TURN_COUNT" to "Turns",
            "REVIEW_COUNT" to "For review",
            "FINISH_MS" to "Final processing",
            "RECOVERED" to "Recovered recording",
            "GPU_FALLBACK" to "Using CPU fallback",
            "VALIDATION_FAILED" to "Evidence check failed",
            "DRAFT_INVALID" to "Unusable model output",
            "CITATION_INVALID" to "Missing or invalid source",
            "CLAIM_REJECTED" to "Unsupported claim omitted",
            "CLAIM_REVIEW" to "Claim needs review",
            "FORMAT_FALLBACK" to "Used standard decoding",
            "SUMMARY_RETRY" to "Retried the summary",
            "EXPLICIT_RECOVERY" to "Recovered explicit commitments",
            "NATIVE_ERROR" to "Model runtime error",
            "PEAK_RAM_MB" to "Peak memory",
            "STOPPED" to "Recording stopped",
            "NETWORK_DISABLED" to "Offline",
            "SPEAKER_EDIT" to "Speaker corrected",
            "FACT_EDIT" to "Note confirmed or edited",
            "FACT_REJECT" to "Note removed",
            "ALIAS_RESET" to "Speaker match uncertain",
            "OTHER" to "Other event"
        )
    }
}
