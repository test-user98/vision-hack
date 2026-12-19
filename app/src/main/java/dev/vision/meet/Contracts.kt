package dev.vision.meet

import java.io.Closeable
import java.io.File
import kotlinx.serialization.Serializable

// All audio offsets refer to the saved 16 kHz mono PCM, never to callback wall time.
@Serializable
data class Turn(
    val id: Long, val startMs: Long, val endMs: Long, val text: String,
    val speaker: String? = null, val overlap: Boolean = false, val wordTimesMs: List<Long> = emptyList(),
    // Acoustic participants only. An overlapping line still has no individual owner.
    val overlapVoices: String? = null
)

/** Diarisation heard simultaneous voices in a gap in recognition. There are no words to cite. */
internal val Turn.audioOnlyOverlap: Boolean get() = overlap && text.isBlank()

enum class FactType { POINT, DECISION, ACTION }
@Serializable
data class Fact(
    val id: Long, val type: FactType, val text: String, val evidence: List<Long>,
    val owner: String? = null, val due: String? = null, val review: Boolean = false
)

enum class SpeechHint(val code: String) {
    MIXED("auto"), ENGLISH("en"), HINDI("hi");

    companion object {
        fun parse(code: String?) = entries.firstOrNull { it.code == code } ?: MIXED
    }
}

/** A confirmed count belongs to one retry. Earlier keys always use automatic speaker detection. */
internal data class RunProfile(val preset: String, val hint: SpeechHint, val speakerCount: Int? = null) {
    init { require(speakerCount == null || speakerCount in speakerCounts) }

    // Compare decoder search with Distant voices while keeping sensitivity constant.
    val blankPenalty get() = when (preset) {
        "recall", "beam" -> 1f
        "recall125" -> 1.25f
        else -> 0f
    }

    val key get() = buildString {
        append(preset)
        if (hint != SpeechHint.MIXED) append("/${hint.code}")
        if (speakerCount != null) append("/speakers=$speakerCount")
    }

    companion object {
        val livePresets = setOf("balanced", "cpu", "fast", "recall")
        val presets = livePresets + setOf("beam", "recall125", "whisper", "turbo", "parakeet", "trelis")
        val speakerCounts = 2..6

        fun parse(key: String): RunProfile {
            val base = RunProfile(
                key.substringBefore('/').takeIf { it in presets } ?: "balanced",
                SpeechHint.parse(key.substringAfter('/', "").substringBefore('/')),
            )
            // Only a canonical, explicit suffix may force a cluster count in the native engine.
            val count = speakerCounts.firstOrNull { key == "${base.key}/speakers=$it" }
            return base.copy(speakerCount = count)
        }
    }
}

enum class Stage { RECORDING, PROCESSING, READY, PARTIAL, INTERRUPTED }
data class Meeting(
    val id: String, val title: String, val startedAt: Long, val durationMs: Long = 0,
    val stage: Stage = Stage.RECORDING, val message: String? = null, val profile: String = "balanced"
)
enum class TranscriptVote { UP, DOWN, CORRECTED, SKIP }
data class TranscriptFeedback(val vote: TranscriptVote, val correction: String? = null)
data class ReviewSuggestion(
    val meetingId: String, val turn: Turn, val reason: String, val factId: Long? = null
)

data class Detail(
    val meeting: Meeting, val turns: List<Turn>, val facts: List<Fact>,
    val names: Map<String, String> = emptyMap(),
    val feedback: Map<Long, TranscriptFeedback> = emptyMap(),
    val confirmedFactIds: Set<Long> = emptySet(),
    val skippedFactIds: Set<Long> = emptySet()
)
data class Event(val title: String, val start: Long, val end: Long)

interface Recorder : Closeable {
    fun start(file: File, onAudio: (ShortArray) -> Unit, onLevel: (Float) -> Unit,
              onEvent: (String, Boolean) -> Unit)
    fun stop()
}
interface Player : Closeable {
    fun play(file: File, startMs: Long, endMs: Long, onComplete: () -> Unit)
    fun stop()
}
interface StreamingSpeech : Closeable {
    fun accept(samples: ShortArray)
    fun finish()
}
interface SpeechEngine {
    fun available(): Boolean
    fun start(onPartial: (String) -> Unit, onTurn: (Turn) -> Unit): StreamingSpeech
}
interface SpeakerEngine {
    fun available(): Boolean
    fun label(pcm: File, turns: List<Turn>): List<Turn>
}
interface NotesEngine {
    fun available(): Boolean
    suspend fun generate(turns: List<Turn>, startedAt: Long): List<Fact>
    suspend fun summarise(turns: List<Turn>, startedAt: Long): List<Fact> =
        generateWithContext(turns, startedAt).filter { it.type == FactType.POINT }
    // Adapters joining caption fragments need to know when an unheard voice intervened.
    suspend fun generateWithContext(turns: List<Turn>, startedAt: Long): List<Fact> =
        generate(turns.filterNot { it.audioOnlyOverlap }, startedAt)
}

interface MeetingStore {
    suspend fun save(meeting: Meeting)
    suspend fun recent(): List<Meeting>
    suspend fun get(id: String): Detail?
    suspend fun recoverActions(id: String, reviewOnly: Boolean = false)
    suspend fun appendSummary(snapshot: Detail, points: List<Fact>): Boolean
    suspend fun append(id: String, turn: Turn)
    suspend fun result(id: String, turns: List<Turn>, facts: List<Fact>, finalState: Meeting? = null)
    suspend fun rateTurn(id: String, turn: Turn, feedback: TranscriptFeedback)
    suspend fun skipNoteReview(id: String, factId: Long)
    suspend fun reject(id: String, fact: Fact)
    suspend fun correct(id: String, fact: Fact)
    suspend fun addAction(id: String, turn: Turn, fact: Fact)
    suspend fun rename(id: String, speaker: String, name: String)
    suspend fun delete(id: String)
    suspend fun trace(id: String, event: String, value: Long = 0L)
    suspend fun diagnostics(id: String): List<String>
}

data class Screen(
    val recent: List<Meeting> = emptyList(), val current: Detail? = null,
    val events: List<Event> = emptyList(), val calendarAllowed: Boolean = false,
    val partial: String = "", val level: Float = 0f, val status: String? = null,
    val models: Map<String, Boolean> = emptyMap(), val profile: String = "balanced",
    val playingTurn: Long? = null, val diagnostics: List<String> = emptyList(), val busy: Boolean = false,
    val suggestion: ReviewSuggestion? = null, val reviewTurnId: Long? = null,
    val fastInstalled: Boolean = false, val speechHint: SpeechHint = SpeechHint.MIXED,
    val reviewFactId: Long? = null, val summarising: Boolean = false
)
interface Actions {
    fun record(title: String? = null)
    fun stop()
    fun open(id: String)
    fun home()
    fun calendar()
    fun rateTurn(turnId: Long, feedback: TranscriptFeedback)
    fun openSuggestion()
    fun dismissSuggestion()
    fun retry(speakerCount: Int? = null)
    fun summariseTranscript()
    fun play(turnId: Long)
    fun playForEdit(turnId: Long)
    fun playAll()
    fun stopPlayback()
    fun rename(speaker: String, name: String)
    fun reject(fact: Fact)
    fun correct(fact: Fact)
    fun addAction(turn: Turn, fact: Fact)
    fun delete()
    fun profile(value: String)
    fun hint(value: SpeechHint)
    fun dismiss()
}
