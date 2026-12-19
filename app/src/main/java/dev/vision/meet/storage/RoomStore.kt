package dev.vision.meet.storage

import android.content.Context
import androidx.room.withTransaction
import dev.vision.meet.Detail
import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.audioOnlyOverlap
import dev.vision.meet.losesVerifiedCoverage
import dev.vision.meet.notes.CaptionContext
import dev.vision.meet.SummaryEvidence
import dev.vision.meet.reviewState
import dev.vision.meet.RetainPreviousResult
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

    override suspend fun recent(): List<Meeting> = dao.recent().map { it.meeting.reviewState() }

    override suspend fun get(id: String): Detail? = db.withTransaction { readDetail(id) }

    private suspend fun readDetail(id: String): Detail? {
        val session = dao.session(id) ?: return null
        val links = evidenceByFact(id)
        val turns = dao.turns(id).map { it.turn }
        val byId = turns.associateBy { it.id }
        val rows = dao.facts(id)
        val ratings = feedbackFor(id, turns)
        val summaries = SummaryEvidence(turns, ratings)
        val facts = rows.map { it.displayFact(links.getValue(it.id), summaries) }
        val skipped = dao.skippedNotes(id).toSet()
        return Detail(
            session.meeting.reviewState(), turns, facts,
            dao.aliases(id).associate { it.speaker to it.name },
            feedback = ratings,
            confirmedFactIds = rows.filter { it.edited && !it.review }.mapTo(mutableSetOf()) { it.id },
            skippedFactIds = if (skipped.isEmpty()) emptySet() else facts
                .filter { it.signature(byId) in skipped }.mapTo(mutableSetOf()) { it.id }
        )
    }

    // Older prompts could supply a topic. Use the same effective status for display
    // and replay protection. Human confirmations always take precedence.
    private fun FactRow.displayFact(links: List<Long>, summaries: SummaryEvidence): Fact {
        val fact = toFact(links)
        if (type != FactType.POINT || edited || review) return fact
        return if (summaries.supports(fact)) fact else fact.copy(review = true)
    }

    // Model inference runs outside Room. If the user edited, deleted, retried or already
    // summarised the meeting in the meantime, discard this stale result in its entirety.
    override suspend fun appendSummary(snapshot: Detail, points: List<Fact>): Boolean = db.withTransaction {
        val id = snapshot.meeting.id
        val current = readDetail(id) ?: return@withTransaction false
        if (current != snapshot || current.meeting.stage !in setOf(Stage.READY, Stage.PARTIAL) ||
            current.facts.any { it.type == FactType.POINT } || points.size !in 1..3) return@withTransaction false

        val summaries = SummaryEvidence(current.turns, current.feedback)
        if (!points.all(summaries::supports)) return@withTransaction false
        // Rejections use the immutable audio-source signature even when text was corrected.
        val raw = current.turns.associateBy(Turn::id)
        val rejected = dao.rejections(id).toSet()
        val accepted = points.filterNot { it.signature(raw) in rejected }.distinctBy { it.text.trim().lowercase() }
        if (accepted.isEmpty()) return@withTransaction false

        val rows = dao.facts(id)
        val last = maxOf(0L, rows.maxOfOrNull { it.id } ?: 0L)
        val lastPosition = rows.maxOfOrNull { it.position } ?: -1
        if (last > Long.MAX_VALUE - accepted.size || lastPosition > Int.MAX_VALUE - accepted.size)
            return@withTransaction false
        val items = accepted.mapIndexed { i, item -> item.copy(id = last + i + 1L) }
        dao.insertFacts(items.mapIndexed { i, item -> FactRow.from(id, lastPosition + i + 1, item, false) })
        dao.insertLinks(items.flatMap { item ->
            item.evidence.mapIndexed { i, turn -> EvidenceRow(id, item.id, i, turn) }
        })
        record(id, "SAVED_POINT_COUNT", items.size.toLong())
        true
    }

    override suspend fun skipNoteReview(id: String, factId: Long) = db.withTransaction {
        val row = dao.facts(id).firstOrNull { it.id == factId } ?: return@withTransaction
        val fact = row.toFact(evidenceByFact(id).getValue(factId))
        val target = fact.signature(dao.turns(id).associate { it.turn.id to it.turn })
        if (target in dao.skippedNotes(id)) return@withTransaction
        dao.recordFeedback(FeedbackRow(id, "NOTE_SKIP", target, null, null))
        record(id, "NOTE_SKIP")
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

    // On finish or explicit open, backfill actions from a saved transcript without replaying
    // ASR or replacing any existing rows. Leave rejected or disputed meetings untouched.
    override suspend fun recoverActions(id: String, reviewOnly: Boolean) = db.withTransaction {
        val meeting = dao.session(id)?.meeting ?: return@withTransaction
        if (meeting.stage !in setOf(Stage.READY, Stage.PARTIAL)) return@withTransaction
        val rows = dao.facts(id)
        if (rows.any { it.type == FactType.ACTION } || dao.rejections(id).isNotEmpty()) return@withTransaction
        val turns = dao.turns(id).map { it.turn }
        if (turns.isEmpty() || feedbackFor(id, turns).values.any { it.questionsSource() }) return@withTransaction
        val byId = turns.associateBy(Turn::id)
        val recovered = CaptionContext.supplement(turns, emptyList()).filter { fact ->
            fact.type == FactType.ACTION && fact.evidence.isNotEmpty() &&
                fact.evidence.all { byId[it]?.text?.isNotBlank() == true }
        }.map { fact ->
            fact.copy(review = reviewOnly || meeting.stage == Stage.PARTIAL ||
                ReviewPolicy.check(fact, fact.evidence.map(byId::getValue)) != null)
        }
        if (recovered.isEmpty()) return@withTransaction
        val last = rows.maxOfOrNull { it.id } ?: 0L
        val position = (rows.maxOfOrNull { it.position } ?: -1) + 1
        val items = recovered.mapIndexed { i, item -> item.copy(id = Math.addExact(last, i + 1L)) }
        dao.insertFacts(items.mapIndexed { i, item -> FactRow.from(id, position + i, item, false) })
        dao.insertLinks(items.flatMap { item ->
            item.evidence.mapIndexed { i, turn -> EvidenceRow(id, item.id, i, turn) }
        })
        record(id, "SAVED_ACTION_COUNT", items.size.toLong())
        record(id, "REVIEW_COUNT", (rows.count { it.review } + items.count { it.review }).toLong())
    }

    override suspend fun rateTurn(id: String, turn: Turn, feedback: TranscriptFeedback) = db.withTransaction {
        if (turn.audioOnlyOverlap && feedback.vote != TranscriptVote.SKIP) return@withTransaction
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
        require(facts.all { it.id >= 0 }) // Negative IDs belong to actions added by the user.
        require(facts.all { fact ->
            fact.evidence.isNotEmpty() && fact.evidence.all { byId[it]?.text?.isNotBlank() == true }
        }) { "Missing source for meeting notes" }

        db.withTransaction {
            if (dao.session(id) == null) return@withTransaction
            val aliases = dao.aliases(id)
            val previous = dao.facts(id)
            val hasEdits = previous.any { it.edited }
            val needPrevious = aliases.isNotEmpty() || hasEdits || finalState != null && previous.isNotEmpty()
            val oldTurns = if (needPrevious) dao.turns(id).map { it.turn } else emptyList()
            val original = oldTurns.associateBy { it.id }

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
            val oldLinks = if (needPrevious) evidenceByFact(id) else emptyMap()
            // Keep a human-created action even if the model never mentions it again. Only an
            // exact, unique match can move its timestamp link to a newly numbered turn.
            val manual = previous.filter { it.id < 0 }.associateWith { row ->
                val source = original.getValue(oldLinks.getValue(row.id).single())
                if (oldTurns.count { it.sameSource(source) } != 1) throw RetainPreviousResult()
                turns.singleOrNull { it.sameSource(source) }?.id ?: throw RetainPreviousResult()
            }
            val priorByTask = if (!hasEdits) emptyMap() else previous.filter { it.id >= 0 }.groupBy { row ->
                row.toFact(oldLinks.getValue(row.id)).copy(text = row.sourceText).taskKey(original)
            }
            val occurrences = if (!hasEdits) emptyMap() else facts.groupingBy { it.taskKey(byId) }.eachCount()
            val rejected = dao.rejections(id).toSet()
            val eligible = if (rejected.isEmpty()) facts else facts.filterNot { it.signature(byId) in rejected }
            val replaced = mutableSetOf<Long>()
            for ((row, source) in manual) {
                val matches = eligible.filter { fact ->
                    fact.type == FactType.ACTION && source in fact.evidence &&
                        (row.text.equals(fact.text, true) || row.sourceText.equals(fact.text, true))
                }
                // An extra citation may be a correction, or several people may share a task.
                // Never silently attach a second owner or date to the user's single action.
                if (matches.isEmpty()) continue
                val match = matches.singleOrNull() ?: throw RetainPreviousResult()
                if (match.evidence.size != 1 || !replaced.add(match.id)) throw RetainPreviousResult()
            }
            val accepted = eligible.filterNot { it.id in replaced }
            // A failed replacement rolls back alias changes too. MeetingRun restores the old
            // metadata on failure. A replay of only rejected items must never erase good notes.
            if (previous.any { it.id >= 0 } && accepted.isEmpty() && finalState != null) {
                throw RetainPreviousResult()
            }
            val ratings = feedbackFor(id, turns)
            val questioned = ratings.filterValues { it.questionsSource() }.keys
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
            if (finalState != null && previous.isNotEmpty()) {
                // Rejections and human corrections can change the category coverage after inference.
                val summaries = SummaryEvidence(oldTurns, feedbackFor(id, oldTurns))
                val generated = previous.filter { it.id >= 0 }
                val restoredEdits = current.filter { it.edited }.mapNotNull { it.sourceSignature }.toSet()
                if (generated.any { it.edited && it.sourceSignature !in restoredEdits })
                    throw RetainPreviousResult()
                val before = generated.map { it.displayFact(oldLinks.getValue(it.id), summaries) }
                val effective = SummaryEvidence(turns, ratings)
                val after = current.mapIndexed { i, row ->
                    row.displayFact(accepted[i].evidence, effective)
                }
                if (losesVerifiedCoverage(before, after)) throw RetainPreviousResult()
            }

            // Shared transaction: a failed replacement rolls back the old transcript,
            // notes, citations and speaker mapping together.
            // The profile is evidence about the same run. Commit it with the citations.
            if (finalState != null) dao.save(SessionRow(finalState))
            dao.clearFacts(id)
            dao.clearTurns(id)
            dao.insertTurns(turns.map { TurnRow(id, it) })
            dao.insertFacts(current + manual.keys.mapIndexed { index, row -> row.copy(position = current.size + index) })
            dao.insertLinks(accepted.flatMap { fact ->
                fact.evidence.mapIndexed { position, turnId ->
                    EvidenceRow(id, fact.id, position, turnId)
                }
            } + manual.map { (row, source) -> EvidenceRow(id, row.id, 0, source) })
            if (previous.isNotEmpty() || rejected.isNotEmpty()) {
                record(id, "FEEDBACK_REUSED_COUNT", current.count { it.edited }.toLong() + manual.size)
                record(id, "REJECTION_REUSED_COUNT", (facts.size - eligible.size).toLong())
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
            text == other.text && speaker == other.speaker && overlap == other.overlap &&
            overlapVoices == other.overlapVoices

    override suspend fun addAction(id: String, turn: Turn, fact: Fact) = db.withTransaction {
        require(fact.type == FactType.ACTION && fact.evidence == listOf(turn.id) &&
            !fact.review && fact.text.isNotBlank())
        check(dao.session(id)?.meeting?.stage in setOf(Stage.READY, Stage.PARTIAL))
        val source = dao.turns(id).firstOrNull { it.turn.id == turn.id }?.turn
        check(turn.sameSource(source))
        val rows = dao.facts(id)
        val links = evidenceByFact(id)
        val action = fact.copy(text = fact.text.trim(), owner = fact.owner?.trim()?.ifBlank { null },
            due = fact.due?.trim()?.ifBlank { null })
        // Explicitly adding an existing prediction makes it durable even when the next
        // generation omits it. Double taps on a manual action remain idempotent.
        val matches = rows.filter {
            it.toFact(links.getValue(it.id)).copy(review = false) == action.copy(id = it.id)
        }
        if (matches.any { it.id < 0 }) return@withTransaction
        matches.forEach { dao.deleteFact(id, it.id) }
        val key = minOf(0L, rows.minOfOrNull { it.id } ?: 0L) - 1L
        val position = (rows.maxOfOrNull { it.position } ?: -1) + 1
        val saved = action.copy(id = key)
        dao.insertFacts(listOf(FactRow.from(id, position, saved, true)))
        dao.insertLinks(listOf(EvidenceRow(id, key, 0, turn.id)))
        dao.recordFeedback(FeedbackRow(id, "ACTION_ADDED", key.toString(), null, saved.snapshot()))
        record(id, "ACTION_ADDED")
        if (matches.any { it.review }) record(id, "REVIEW_COUNT", dao.facts(id).count { it.review }.toLong())
    }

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
        // The display may flag an older generated topic without changing its saved content.
        if (prior.copy(review = fact.review) != fact) return@withTransaction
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
            compareBy<Turn>({ it.startMs }, { it.endMs }, { it.speaker }, { it.text }, { it.overlap }, { it.overlapVoices })
        )
        sources.forEach { fields.put(it.sourceFields()) }
        return fields.fingerprint()
    }

    private fun Turn.sourceFields(): JSONArray = JSONArray().put(startMs).put(endMs).put(text)
        .put(speaker ?: JSONObject.NULL).put(overlap)
        .also { fields -> if (overlapVoices != null) fields.put(overlapVoices) }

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
            "FIRST_AUDIO_MS" to "Mic request to first saved frame",
            "STT_LOAD_MS" to "Speech model loaded",
            "STT_START_LAG_MS" to "Audio queued when speech model loaded",
            "STT_LAG_MS" to "Unread audio backlog",
            "FIRST_INPUT_MS" to "Audio submitted by first text",
            "FIRST_TEXT_MS" to "Recording start to first text",
            "STT_REPLAY_MS" to "Audio reprocessed",
            "STT_FAILED" to "Transcription failed",
            "STT_SKIPPED" to "Transcription skipped",
            "SPEAKER_MS" to "Speaker labelling",
            "SPEAKER_FAILED" to "Speaker labelling failed",
            "SPEAKER_SKIPPED" to "Speaker labelling skipped",
            "NOTES_MS" to "Notes generated",
            "NOTES_FAILED" to "Notes failed",
            "NO_SUPPORTED_NOTES" to "No notes supported by the transcript",
            "NOTE_SKIP" to "Note review skipped",
            "NOTES_SKIPPED" to "Notes skipped",
            "TURN_COUNT" to "Turns",
            "REVIEW_COUNT" to "For review",
            "OVERLAP_COUNT" to "Turns with overlapping voices",
            "AUDIO_ONLY_COUNT" to "Overlap clips without words",
            "SAVED_ACTION_COUNT" to "Tasks recovered from saved speech",
            "SAVED_POINT_COUNT" to "Summary points from saved speech",
            "UNASSIGNED_COUNT" to "Turns with unknown speaker",
            "REVIEW_OVERLAP" to "Check overlapping speech",
            "REVIEW_QUANTITY" to "Check the quantity",
            "INVALID_FACT_COUNT" to "Invalid note references",
            "TOPIC_SELECTION" to "Checking key findings",
            "TOPIC_SELECTED" to "Model selected a condensed finding",
            "TOPIC_ABSTAINED" to "No key finding selected",
            "TOPIC_INVALID" to "Selection could not be verified",
            "SUMMARY_POINT_COUNT" to "Verified summary points",
            "SUMMARY_UNVERIFIED" to "No new summary verified",
            "SUMMARY_INTERRUPTED" to "Summary interrupted",
            "REVIEW_OWNER" to "Check the owner",
            "REVIEW_DATE" to "Check the date",
            "REVIEW_DECISION" to "Check the decision",
            "REVIEW_SUMMARY" to "Check the summary",
            "REVIEW_ACTION" to "Check the action",
            "REVIEW_DETAIL" to "Action needs more detail",
            "FINISH_MS" to "Final processing",
            "RECOVERED" to "Recovered recording",
            "GPU_FALLBACK" to "Using CPU fallback",
            "VALIDATION_FAILED" to "Draft details filtered or flagged",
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
            "ACTION_ADDED" to "Added an action from the transcript",
            "FACT_CONFIRMED" to "Note confirmed",
            "OWNER_CORRECTED" to "Owner corrected",
            "DATE_CORRECTED" to "Date corrected",
            "TEXT_CORRECTED" to "Note text corrected",
            "RETRY_RETAINED" to "Kept the earlier notes",
            "FEEDBACK_REUSED_COUNT" to "Corrections and confirmations reused",
            "REJECTION_REUSED_COUNT" to "Rejected notes suppressed",
            "FACT_REJECT" to "Note removed",
            "ALIAS_RESET" to "Speaker match uncertain",
            "OTHER" to "Other event"
        )
    }
}
