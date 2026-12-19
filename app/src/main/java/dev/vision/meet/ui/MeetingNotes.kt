package dev.vision.meet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Summarize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vision.meet.*

private enum class MenuAction { RETRY, DELETE, DIAGNOSTICS }

@Composable
internal fun MeetingNotes(state: Screen, detail: Detail, actions: Actions) {
    var dialog by remember { mutableStateOf<MenuAction?>(null) }
    // Keep only an ID in saved state. A dismissed suggestion must not reopen
    // when a new recording position, rating or confirmation arrives.
    var editing by rememberSaveable {
        mutableStateOf(state.reviewFactId?.takeIf { id -> detail.facts.any { it.id == id } })
    }
    var disputed by rememberSaveable { mutableStateOf(false) }
    var addingFrom by rememberSaveable { mutableStateOf<Long?>(null) }
    var submitted by remember { mutableStateOf<Fact?>(null) }
    var renaming by remember { mutableStateOf<String?>(null) }
    // After Stop and when opening a saved meeting, always land on the recap.
    // Only an explicit clip review starts on the transcript.
    var transcript by rememberSaveable {
        mutableStateOf(editing == null && state.reviewTurnId != null &&
            detail.turns.any { it.id == state.reviewTurnId })
    }
    var source by rememberSaveable { mutableStateOf(state.reviewTurnId) }
    var original by rememberSaveable { mutableStateOf(false) }
    val hint = remember(detail.meeting.profile) { RunProfile.parse(detail.meeting.profile).hint }
    val canSwitch = remember(detail.turns, detail.feedback, hint) {
        detail.feedback.values.any { it.correction != null } ||
            (hint == SpeechHint.MIXED && detail.turns.any { Hinglish.display(it.text) != it.text })
    }
    val notesPosition = rememberLazyListState()
    val transcriptPosition = rememberLazyListState()
    val turns = remember(detail.turns) { detail.turns.associateBy { it.id } }
    val meeting = detail.meeting
    val partial = meeting.stage == Stage.PARTIAL || meeting.stage == Stage.INTERRUPTED
    val finished = meeting.stage == Stage.READY || meeting.stage == Stage.PARTIAL
    val canRate = !state.busy && finished
    val play = state.playingTurn
    val reviewCount = detail.facts.count { it.review }
    val groups = remember(detail.facts) { detail.facts.groupBy { it.type } }
    val sections = if (!finished && detail.facts.isEmpty() && detail.turns.isEmpty()) emptyList() else FactType.entries.filter { type ->
        type != FactType.DECISION || !groups[type].isNullOrEmpty()
    }
    val taskCount = groups[FactType.ACTION].orEmpty().size
    val recap = remember(detail) { if (FactType.POINT !in groups) detail.outcomeSummary() else null }
    val highlights = remember(detail) {
        if (FactType.POINT !in groups && recap.isNullOrBlank()) detail.reviewHighlights() else emptyList()
    }
    val offerSummary = remember(detail) {
        finished && FactType.POINT !in groups && detail.summaryTurns().isNotEmpty()
    }
    // Excerpts stay inside the summary header, keeping both task shortcuts in sync.
    val taskIndex = listOf(partial, reviewCount > 0).count { it } +
        sections.takeWhile { it != FactType.ACTION }.sumOf { 1 + groups[it].orEmpty().size }

    // Only navigate after the store returns the matching task. A failed save
    // must not move the user away from their selected transcript line.
    LaunchedEffect(submitted, groups, state.busy, state.status) {
        val requested = submitted ?: return@LaunchedEffect
        if (state.status != null) {
            submitted = null
            return@LaunchedEffect
        }
        if (state.busy) return@LaunchedEffect
        val position = groups[FactType.ACTION].orEmpty().indexOfLast {
            it.id < 0 && !it.review && it.text == requested.text && it.owner == requested.owner &&
                it.due == requested.due && it.evidence == requested.evidence
        }
        if (position >= 0) {
            transcript = false
            source = null
            notesPosition.requestScrollToItem(taskIndex + 1 + position)
            submitted = null
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar(meeting, state.busy, actions::home, play, onPlay = {
            if (play == null || play == 0L) actions.playAll() else actions.play(play)
        }, scriptLabel = if (!transcript || !canSwitch) null else
            if (original) "Show formatted text" else "Show original text",
            toggleScript = { original = !original }) { dialog = it }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            state.status?.let { Notice(it, dismiss = actions::dismiss) }
            if (state.summarising) {
                Text("Writing an English summary from saved text…", style = Small, color = Spruce,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Spruce)
            }
            TabChoice(transcript) {
                source = null
                transcript = it
            }
        }
        if (transcript) {
            LaunchedEffect(source) {
                val id = source ?: return@LaunchedEffect
                val index = detail.turns.indexOfFirst { it.id == id }
                // Item zero holds the recording status and speaker naming hint.
                if (index >= 0) transcriptPosition.scrollToItem(index + 1)
            }
            LazyColumn(
                state = transcriptPosition, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (partial) Incomplete(meeting, state.busy) { dialog = MenuAction.RETRY }
                        if (detail.turns.isNotEmpty()) {
                            val tip = when {
                                !canRate -> "Tap a time to listen."
                                original -> "Original transcript. Tap a line to review the formatted text."
                                detail.turns.any { !it.overlap && soloVoice(it.speaker) != null } ->
                                    "Tap text to rate or add an action, a time to listen or a speaker to rename."
                                else -> "Tap text to rate or add an action. Tap a time to listen."
                            }
                            Text(tip, style = Small, modifier = Modifier.padding(horizontal = 6.dp))
                        }
                        if (detail.turns.isEmpty()) Text("No transcript saved.", style = Body)
                    }
                }
                items(detail.turns, key = { it.id }) { turn ->
                    val rating = detail.feedback[turn.id]?.takeUnless { turn.audioOnlyOverlap }
                    val reading = remember(turn.text, hint, rating) { Hinglish.reading(turn, hint, rating) }
                    val active = source == turn.id
                    TranscriptLine(
                        turn, detail.names, text = if (original) turn.text else reading,
                        edited = !original && rating?.correction != null, focused = active,
                        playing = play == turn.id, canEdit = !state.busy, canRate = canRate,
                        onRate = {
                            if (play != null) actions.stopPlayback()
                            original = false
                            source = turn.id
                        }, onPlay = {
                            source = turn.id
                            actions.play(turn.id)
                        }, onName = { renaming = it },
                    )
                    if (active && canRate && (!original || turn.audioOnlyOverlap)) {
                        Column(Modifier.fillMaxWidth().background(Mint).padding(horizontal = 8.dp)) {
                            val hasWords = turn.text.isNotBlank()
                            Text(if (!hasWords) "No reliable words for this clip." else when (rating?.vote) {
                                TranscriptVote.UP -> "Marked accurate"
                                TranscriptVote.DOWN -> "Marked inaccurate"
                                TranscriptVote.CORRECTED -> "Your correction · Original kept"
                                else -> "Are these words right?"
                            }, style = Small, color = Ink)
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                if (hasWords) TranscriptFeedbackBar(
                                    reading, rating,
                                    last = turn.id == detail.turns.lastOrNull { !it.audioOnlyOverlap }?.id,
                                    playing = play == turn.id, listen = { actions.playForEdit(turn.id) },
                                    stop = actions::stopPlayback,
                                ) { actions.rateTurn(turn.id, it) }
                                TextButton(onClick = { addingFrom = turn.id },
                                    modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Add action")
                                }
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = notesPosition, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (partial) item { Incomplete(meeting, state.busy) { dialog = MenuAction.RETRY } }
                if (reviewCount > 0) {
                    item {
                        Text(if (reviewCount == 1) "1 detail to check" else "$reviewCount details to check",
                            style = Subheading, color = Honey)
                    }
                }
                sections.forEach { type ->
                    val rows = groups[type].orEmpty()
                    item(key = type.name) {
                        when (type) {
                            FactType.POINT -> SummaryHeading(
                                taskCount, rows.isEmpty(), recap, highlights, detail.turns.isNotEmpty(),
                                playing = play, enabled = !state.busy,
                                onSummarise = if (offerSummary) actions::summariseTranscript else null,
                                onTasks = { notesPosition.requestScrollToItem(taskIndex) },
                                onTranscript = { transcript = true; source = null },
                                onHighlight = { turn ->
                                    original = false
                                    source = turn.id
                                    transcript = true
                                    actions.play(turn.id)
                                },
                            )
                            FactType.DECISION -> SectionHeading("Decisions")
                            FactType.ACTION -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SectionHeading("Action items", taskCount.toString())
                                if (rows.isEmpty() && finished && detail.turns.isNotEmpty()) {
                                    Text("No tasks yet. Open Transcript, tap a line and choose Add action.",
                                        style = Small, color = Spruce,
                                        modifier = Modifier.fillMaxWidth().clickable(
                                            role = Role.Button, onClickLabel = "Open transcript",
                                        ) { source = null; transcript = true }.heightIn(min = 48.dp))
                                } else if (rows.isEmpty()) {
                                    Text("No tasks were saved.", style = Small)
                                }
                            }
                        }
                    }
                    items(rows, key = { "note-${it.id}" }) { fact ->
                        NoteCard(
                            fact, detail.names, fact.evidence.mapNotNull(turns::get),
                            playingTurn = play, canEdit = !state.busy,
                            confirmed = !fact.review && fact.id in detail.confirmedFactIds,
                            onConfirm = { actions.correct(fact.copy(review = false)) },
                            onEdit = { wrong ->
                                if (play != null && play !in fact.evidence) actions.stopPlayback()
                                disputed = wrong
                                editing = fact.id
                            },
                            onEvidence = { turn ->
                                source = turn.id
                                transcript = true
                                actions.play(turn.id)
                            },
                        )
                    }
                }
            }
        }
    }

    if (canRate) addingFrom?.let(turns::get)?.let { turn ->
        val displayed = if (turn.audioOnlyOverlap) turn
            else turn.copy(text = Hinglish.reading(turn, hint, detail.feedback[turn.id]))
        EditFact(
            original = Fact(0L, FactType.ACTION, "", listOf(turn.id)),
            names = detail.names, evidence = listOf(displayed), disputed = false, suggestedTurn = turn.id,
            playingTurn = play, onPlay = actions::play, stopPlayback = actions::stopPlayback,
            close = { actions.stopPlayback(); addingFrom = null }, reject = null,
        ) { fact ->
            addingFrom = null
            submitted = fact
            actions.addAction(turn, fact)
        }
    }
    if (!state.busy && editing != null) detail.facts.firstOrNull { it.id == editing }?.let { fact ->
        EditFact(
            fact, detail.names, evidence = fact.evidence.mapNotNull(turns::get).map { turn ->
                if (turn.audioOnlyOverlap) turn else turn.copy(text = Hinglish.reading(turn, hint, detail.feedback[turn.id]))
            },
            disputed = disputed, playingTurn = play, onPlay = actions::play, stopPlayback = actions::stopPlayback,
            suggestedTurn = state.reviewTurnId?.takeIf { state.reviewFactId == fact.id },
            close = {
                actions.stopPlayback()
                editing = null
            },
            reject = {
                actions.reject(fact)
                editing = null
            },
        ) {
            actions.correct(it)
            editing = null
        }
    }
    renaming?.let { id ->
        RenameSpeaker(id, detail.names[id], close = { renaming = null }) {
            actions.rename(id, it)
            renaming = null
        }
    }
    when (dialog) {
        MenuAction.DELETE -> ConfirmAction(
            "Delete this meeting?", "The recording, transcript and notes will be removed from this phone. This cannot be undone.",
            "Delete", destructive = true, close = { dialog = null },
        ) { dialog = null; actions.delete() }
        MenuAction.RETRY -> ConfirmRetry(close = { dialog = null }) { count ->
            dialog = null
            actions.retry(count)
        }
        MenuAction.DIAGNOSTICS -> Diagnostics(meeting, state.diagnostics) { dialog = null }
        null -> Unit
    }
}

@Composable
private fun TopBar(
    meeting: Meeting, busy: Boolean, onHome: () -> Unit, play: Long?,
    onPlay: () -> Unit, scriptLabel: String?, toggleScript: () -> Unit, choose: (MenuAction) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onHome, enabled = !busy) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to meetings", tint = Ink)
        }
        Column(Modifier.weight(1f)) {
            Text(meeting.title, style = Subheading, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(whenText(meeting.startedAt, "d MMM · h:mm a") + " · " + clock(meeting.durationMs), style = Small)
        }
        FilledIconButton(onClick = onPlay, enabled = !busy) {
            Icon(
                if (play == null) Icons.Default.PlayArrow else Icons.Default.Stop,
                contentDescription = if (play == null) "Play full recording" else "Stop playback",
            )
        }
        Box {
            IconButton(onClick = { open = true }) {
                Icon(Icons.Default.MoreVert, contentDescription = "Meeting options", tint = Ink)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                if (scriptLabel != null) {
                    DropdownMenuItem(text = { Text(scriptLabel) }, onClick = {
                        open = false
                        toggleScript()
                    })
                }
                DropdownMenuItem(enabled = !busy, text = { Text("Regenerate notes") }, onClick = {
                    open = false
                    choose(MenuAction.RETRY)
                })
                DropdownMenuItem(text = { Text("Diagnostics") }, onClick = {
                    open = false
                    choose(MenuAction.DIAGNOSTICS)
                })
                DropdownMenuItem(enabled = !busy, text = { Text("Delete meeting", color = Coral) }, onClick = {
                    open = false
                    choose(MenuAction.DELETE)
                })
            }
        }
    }
}

@Composable
private fun SummaryHeading(
    taskCount: Int, empty: Boolean, recap: String?, highlights: List<Turn>, hasTranscript: Boolean,
    playing: Long?, enabled: Boolean, onSummarise: (() -> Unit)?,
    onTasks: () -> Unit, onTranscript: () -> Unit, onHighlight: (Turn) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Summary", style = Subheading, modifier = Modifier.weight(1f))
            TextButton(onClick = onTasks) {
                Text("To-dos · $taskCount")
                Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(18.dp))
            }
        }
        if (empty) Panel {
            if (onSummarise != null) {
                Action("Summarise transcript", Icons.Outlined.Summarize, Modifier.fillMaxWidth(),
                    enabled = enabled, onClick = onSummarise)
                Text("Creates an English summary on this phone. Your tasks stay unchanged.", style = Small)
            }
            if (!recap.isNullOrBlank()) {
                Text(recap, style = Body)
                Text("From the decisions and tasks below", style = Small)
            } else if (hasTranscript) {
                if (highlights.isNotEmpty()) {
                    Text("Highlights to check", style = Body, fontWeight = FontWeight.SemiBold)
                    Text("Transcript excerpts · Tap a time to listen", style = Small)
                    highlights.forEach { turn ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TimeButton(turn, playing == turn.id, enabled, highlight = true) { onHighlight(turn) }
                            Text("“${turn.text}”", style = Body, modifier = Modifier.weight(1f),
                                maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                } else {
                    Text("Check the recording", style = Body, fontWeight = FontWeight.SemiBold)
                    Text("Open the transcript and tap a time to hear the original audio.", style = Small)
                }
                TextButton(onClick = onTranscript) { Text("Review transcript") }
            } else {
                Text("Use the play button above to check the recording.", style = Small)
            }
        }
    }
}

@Composable
private fun TabChoice(transcript: Boolean, select: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup().background(Line, RoundedCornerShape(18.dp)).padding(4.dp)) {
        listOf(false, true).forEach { isTranscript ->
            val isSelected = isTranscript == transcript
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(15.dp))
                    .background(if (isSelected) Spruce else Color.Transparent)
                    .selectable(isSelected, role = Role.Tab) { select(isTranscript) }
                    .heightIn(min = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (isTranscript) "Transcript" else "Notes & tasks", style = Body,
                    textAlign = TextAlign.Center, color = if (isSelected) Color.White else Ink,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

@Composable
private fun Incomplete(meeting: Meeting, busy: Boolean, retry: () -> Unit) {
    Panel(background = Cream) {
        Text(if (meeting.stage == Stage.INTERRUPTED) "Recording interrupted" else "Some notes are incomplete",
            style = Subheading, color = Honey)
        meeting.message?.let { Text(it, style = Small, color = Honey) }
        Action("Try again", Icons.Default.Refresh, enabled = !busy, onClick = retry)
    }
}

@Composable
private fun TranscriptLine(
    turn: Turn, names: Map<String, String>, text: String, edited: Boolean,
    focused: Boolean, playing: Boolean, canEdit: Boolean, canRate: Boolean,
    onRate: () -> Unit, onPlay: () -> Unit, onName: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth().background(if (playing || focused) Mint else Color.Transparent)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val id = if (turn.overlap) null else soloVoice(turn.speaker)
            val rename = if (id == null) Modifier else Modifier.clickable(
                enabled = canEdit, role = Role.Button, onClickLabel = "Rename speaker",
            ) { onName(id) }
            Box(rename.sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = 6.dp),
                contentAlignment = Alignment.CenterStart) {
                VoiceMarker(id, names, overlap = turn.overlap, overlapVoices = turn.overlapVoices)
            }
            TimeButton(turn, playing, enabled = canEdit, play = onPlay)
            if (turn.overlap && !turn.audioOnlyOverlap) Box(Modifier.align(Alignment.CenterVertically)) { OverlapLabel() }
        }
        if (turn.audioOnlyOverlap) {
            OverlapAudioButton(turn.startMs, playing, canEdit, onPlay)
        } else {
            if (edited) Text("Corrected", style = Small, color = Spruce, modifier = Modifier.padding(start = 6.dp))
            val rate = if (canRate && turn.text.isNotBlank()) Modifier.clickable(
                role = Role.Button, onClickLabel = "Review transcript line", onClick = onRate,
            ) else Modifier
            Text(text, style = TranscriptBody, modifier = Modifier.fillMaxWidth().then(rate)
                .heightIn(min = 48.dp).padding(horizontal = 6.dp).padding(bottom = 8.dp))
        }
        HorizontalDivider(color = Line)
    }
}

@Composable
private fun NoteCard(
    fact: Fact, names: Map<String, String>, evidence: List<Turn>, playingTurn: Long?, canEdit: Boolean,
    confirmed: Boolean, onConfirm: () -> Unit, onEdit: (Boolean) -> Unit, onEvidence: (Turn) -> Unit,
) {
    Panel(background = if (fact.review) Cream else Color.White) {
        if (fact.review) {
            Text("Unverified", style = Label, color = Honey)
            Text(ReviewPolicy.question(fact, evidence), style = Small, color = Honey, fontWeight = FontWeight.SemiBold)
        } else if (confirmed) {
            Text("Confirmed by you", style = Small, color = Spruce, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        Text(fact.text, style = Body,
            fontWeight = if (!fact.review && fact.type == FactType.ACTION) FontWeight.SemiBold else FontWeight.Normal)
        if (fact.type == FactType.ACTION) {
            val owner = resolvedName(fact.owner, names) ?: if (fact.review) "Owner unclear" else "Open"
            val date = fact.due?.let { "Due $it" } ?: if (fact.review) "Date unverified" else "No due date"
            Text("$owner  ·  $date", style = Small, color = Ink)
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            if (evidence.isEmpty()) Text("No linked audio", style = Small)
            evidence.forEach { turn ->
                TimeButton(turn, playingTurn == turn.id, enabled = canEdit) { onEvidence(turn) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RatingButtons("Note", up = confirmed, enabled = canEdit,
                    onUp = onConfirm, onDown = { onEdit(true) })
                TextButton(enabled = canEdit, onClick = { onEdit(false) }) {
                    Text(if (fact.review) "Review" else "Edit")
                }
            }
        }
    }
}

internal fun resolvedName(owner: String?, names: Map<String, String>): String? {
    if (owner == null || !owner.startsWith("Speaker ")) return owner
    return names[owner.removePrefix("Speaker ")] ?: owner
}

@Composable
private fun TimeButton(
    turn: Turn, playing: Boolean, enabled: Boolean, highlight: Boolean = false, play: () -> Unit,
) {
    val time = clock(turn.startMs)
    TextButton(onClick = play, enabled = enabled, contentPadding = PaddingValues(horizontal = 4.dp),
        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics {
            contentDescription = when {
                playing && highlight -> "Stop highlight at $time"
                playing -> "Stop playback at $time"
                highlight -> "Play highlight at $time"
                else -> "Play source at $time"
            }
        }) {
        Icon(if (playing) Icons.Default.Stop else Icons.Default.PlayArrow,
            contentDescription = null, modifier = Modifier.size(15.dp))
        Text(if (highlight) "Clip $time" else time, style = TimeStyle, color = Spruce)
    }
}
