package dev.vision.meet.storage

import android.content.Context
import androidx.room.withTransaction
import dev.vision.meet.Detail
import dev.vision.meet.Fact
import dev.vision.meet.Meeting
import dev.vision.meet.MeetingStore
import dev.vision.meet.ReviewPolicy
import dev.vision.meet.Stage
import dev.vision.meet.TranscriptFeedback
import dev.vision.meet.TranscriptVote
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
        val turns = dao.turns(id).map { it.turn }
        Detail(
            session.meeting,
            turns,
            dao.facts(id).map { it.toFact(links.getValue(it.id)) },
            dao.aliases(id).associate { it.speaker to it.name },
            feedback = feedbackFor(id, turns)
        )
    }

    private suspend fun feedbackFor(id: String, turns: List<Turn>): Map<Long, TranscriptFeedback> {
        val ratings = dao.transcriptFeedback(id)
        if (ratings.isEmpty()) return emptyMap()
        val bySource = turns.groupBy { it.sourceFields().fingerprint() }
        return buildMap {
            for (row in ratings) {
                val source = bySource[row.target]?.singleOrNull() ?: continue
                val vote = TranscriptVote.valueOf(row.kind.removePrefix("TRANSCRIPT_"))
                put(source.id, TranscriptFeedback(vote, row.replacement))
            }
        }
    }

    override suspend fun rateTurn(id: String, turn: Turn, feedback: TranscriptFeedback) = db.withTransaction {
        val correction = feedback.correction
        if (feedback.vote == TranscriptVote.CORRECTED) {
            if (correction.isNullOrBlank() || correction.length > 2_000) return@withTransaction
        } else if (correction != null) return@withTransaction

        // Reject taps from an obsolete screen. The immutable turn remains the source
        // for replay and citations, even after several successive text corrections.
        val source = dao.turns(id).singleOrNull { turn.sameSource(it.turn) }?.turn
        if (source == null || source.id != turn.id) return@withTransaction
        val key = source.sourceFields().fingerprint()
        val prior = dao.transcriptFeedback(id).firstOrNull { it.target == key }
        val event = "TRANSCRIPT_${feedback.vote.name}"
        val replacement = correction?.trim()
        if (prior?.kind == event && prior.replacement == replacement) return@withTransaction
        if (prior?.replacement != null && replacement == null) return@withTransaction
        dao.recordFeedback(FeedbackRow(id, event, key, prior?.replacement, replacement))
        if (feedback.questionsSource()) {
            val links = evidenceByFact(id)
            val notes = dao.facts(id)
            val affected = notes.filter { !it.edited && !it.review && turn.id in links.getValue(it.id) }
            affected.forEach { dao.edit(it.copy(review = true)) }
            if (affected.isNotEmpty()) {
                record(id, "REVIEW_COUNT", (notes.count { it.review } + affected.size).toLong())
            }
        }
        record(id, event)
    }

    private fun TranscriptFeedback.questionsSource() =
        vote == TranscriptVote.DOWN || vote == TranscriptVote.CORRECTED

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
            // Match the model's original task and audio spans in either citation order.
            // Only the full signature can authorise reuse, including speaker, utterance,
            // overlap, original owner and date. Neither generation may be ambiguous.
            val oldLinks = if (hasEdits) evidenceByFact(id) else emptyMap()
            val priorByTask = if (!hasEdits) emptyMap() else previous.groupBy { row ->
                row.toFact(oldLinks.getValue(row.id)).copy(text = row.sourceText).taskKey(original)
            }
            val occurrences = if (!hasEdits) emptyMap() else facts.groupingBy { it.taskKey(byId) }.eachCount()
            val rejected = dao.rejections(id).toSet()
            val accepted = if (rejected.isEmpty()) facts
                else facts.filterNot { it.signature(byId) in rejected }
            // A failed replacement rolls back alias changes too. MeetingRun restores the old
            // metadata on failure. A replay of only rejected items must never erase good notes.
            check(previous.isEmpty() || accepted.isNotEmpty() || finalState == null) {
                "No new notes remained after checking prior rejections"
            }
            val questioned = feedbackFor(id, turns).filterValues { it.questionsSource() }.keys
            val current = accepted.mapIndexed { position, prediction ->
                val candidate = if (prediction.evidence.any { it in questioned })
                    prediction.copy(review = true) else prediction
                if (!hasEdits) return@mapIndexed FactRow.from(id, position, candidate, false)
                val key = candidate.taskKey(byId)
                val matches = priorByTask[key].orEmpty()
                val old = matches.singleOrNull()
                when {
                    old != null && old.edited && occurrences[key] == 1 &&
                        old.sourceSignature == candidate.signature(byId) ->
                        old.copy(id = candidate.id, position = position)
                    matches.any { it.edited } ->
                        FactRow.from(id, position, candidate.copy(review = true), false)
                    else -> FactRow.from(id, position, candidate, false)
                }
            }

            // Reconciling human corrections may reveal conflicts invisible to the model.
            // Do this before saving a new profile, clearing facts or replacing evidence.
            check(finalState == null || previous.none { !it.review } || current.none { it.review }) {
                "Conflicting retry needs review. Kept the previous notes."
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
            if (previous.isNotEmpty() || rejected.isNotEmpty()) {
                record(id, "FEEDBACK_REUSED_COUNT", current.count { it.edited }.toLong())
                record(id, "REJECTION_REUSED_COUNT", (facts.size - accepted.size).toLong())
            }
            record(id, "REVIEW_COUNT", current.count { it.review }.toLong())
        }
    }

    private fun Fact.taskKey(turns: Map<Long, Turn>) = Triple(type, text, evidence
        .map { turns.getValue(it) }
        .sortedWith(compareBy<Turn>({ it.startMs }, { it.endMs }))
        .map { it.startMs to it.endMs })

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
        record(id, "REVIEW_COUNT", dao.facts(id).count { it.review }.toLong())
        ReviewPolicy.feedback(prior, fact).forEach { record(id, it) }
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
        record(id, "REVIEW_COUNT", dao.facts(id).count { it.review }.toLong())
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
        sources.forEach { fields.put(it.sourceFields()) }
        return fields.fingerprint()
    }

    private fun Turn.sourceFields(): JSONArray = JSONArray().put(startMs).put(endMs).put(text)
        .put(speaker ?: JSONObject.NULL).put(overlap)

    private fun JSONArray.fingerprint(): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(toString().toByteArray())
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
        dao.traces(id).groupBy { it.event }.values.map { group ->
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
            "STT_LAG_MS" to "Unread audio backlog",
            "FIRST_TEXT_MS" to "Recording start to first text",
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
            "OVERLAP_COUNT" to "Turns with overlapping voices",
            "UNASSIGNED_COUNT" to "Turns with unknown speaker",
            "REVIEW_OVERLAP" to "Check overlapping speech",
            "REVIEW_OWNER" to "Check the owner",
            "REVIEW_DATE" to "Check the date",
            "REVIEW_DECISION" to "Check the decision",
            "REVIEW_SUMMARY" to "Check the summary",
            "REVIEW_ACTION" to "Check the action",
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
            "TRANSCRIPT_UP" to "Transcript line confirmed",
            "TRANSCRIPT_DOWN" to "Transcript line flagged",
            "TRANSCRIPT_CORRECTED" to "Transcript line corrected",
            "TRANSCRIPT_SKIP" to "Transcript review skipped",
            "FACT_EDIT" to "Note confirmed or edited",
            "FACT_CONFIRMED" to "Note confirmed",
            "OWNER_CORRECTED" to "Owner corrected",
            "DATE_CORRECTED" to "Date corrected",
            "TEXT_CORRECTED" to "Note text corrected",
            "FEEDBACK_REUSED_COUNT" to "Corrections and confirmations reused",
            "REJECTION_REUSED_COUNT" to "Rejected notes suppressed",
            "FACT_REJECT" to "Note removed",
            "ALIAS_RESET" to "Speaker match uncertain",
            "OTHER" to "Other event"
        )
    }
}
