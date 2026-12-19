package dev.vision.meet.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.vision.meet.*

private enum class MenuAction { RETRY, DELETE, DIAGNOSTICS }

@Composable
internal fun MeetingNotes(state: Screen, detail: Detail, actions: Actions) {
    var dialog by remember { mutableStateOf<MenuAction?>(null) }
    var editing by remember { mutableStateOf<Fact?>(null) }
    var renaming by remember { mutableStateOf<String?>(null) }
    var transcript by rememberSaveable {
        mutableStateOf(state.reviewTurnId != null || (detail.facts.isEmpty() && detail.turns.isNotEmpty()))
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
    val play = state.playingTurn
    val reviewCount = detail.facts.count { it.review }

    Column(Modifier.fillMaxSize()) {
        TopBar(meeting, state.busy, actions::home, play, onPlay = {
            if (play == null || play == 0L) actions.playAll() else actions.play(play)
        }, scriptLabel = if (!transcript || !canSwitch) null else
            if (original) "Show formatted text" else "Show original text",
            toggleScript = { original = !original }) { dialog = it }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            state.status?.let { Notice(it, dismiss = actions::dismiss) }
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
                                original -> "Original speech recognition"
                                detail.turns.any { it.speaker != null } -> "Tap a name to rename · Tap a time to listen and rate"
                                else -> "Tap a time to listen and rate"
                            }
                            Text(tip, style = Small, modifier = Modifier.padding(horizontal = 6.dp))
                        }
                        if (detail.turns.isEmpty()) Text("No transcript saved.", style = Body)
                    }
                }
                items(detail.turns, key = { it.id }) { turn ->
                    val rating = detail.feedback[turn.id]
                    val reading = remember(turn.text, hint, rating) { Hinglish.reading(turn, hint, rating) }
                    val active = source == turn.id
                    TranscriptLine(
                        turn, detail.names, text = if (original) turn.text else reading,
                        edited = !original && rating?.correction != null, focused = active,
                        playing = play == turn.id, canEdit = !state.busy, onPlay = {
                            source = turn.id
                            actions.play(turn.id)
                        }, onName = { renaming = it },
                    )
                    if (active && !state.busy && !original &&
                        (meeting.stage == Stage.READY || meeting.stage == Stage.PARTIAL)) {
                        Column(Modifier.fillMaxWidth().background(Mint).padding(horizontal = 8.dp)) {
                            Text(when (rating?.vote) {
                                TranscriptVote.UP -> "Marked accurate"
                                TranscriptVote.DOWN -> "Marked inaccurate"
                                TranscriptVote.CORRECTED -> "Your correction · Original kept"
                                else -> "Are these words right?"
                            }, style = Small, color = Ink)
                            TranscriptFeedbackBar(
                                reading, rating, last = turn.id == detail.turns.lastOrNull()?.id,
                                playing = play == turn.id, listen = { actions.playForEdit(turn.id) },
                                stop = actions::stopPlayback,
                            ) { actions.rateTurn(turn.id, it) }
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
                if (detail.facts.isEmpty() && !partial) {
                    item {
                        Panel {
                            Text("No notes yet", style = Subheading)
                            Text("Play the audio or try generating notes again.", style = Small)
                            TextButton(enabled = !state.busy, onClick = { dialog = MenuAction.RETRY }) {
                                Text("Generate notes")
                            }
                        }
                    }
                }
                FactType.entries.forEach { type ->
                    val rows = detail.facts.filter { it.type == type }
                    if (rows.isNotEmpty()) {
                        item {
                            SectionHeading(
                                when (type) {
                                    FactType.POINT -> "Summary"
                                    FactType.DECISION -> "Decisions"
                                    FactType.ACTION -> "Action items"
                                },
                                if (type == FactType.ACTION) rows.size.toString() else null,
                            )
                        }
                        items(rows) { fact ->
                            NoteCard(
                                fact, detail.names, fact.evidence.mapNotNull(turns::get),
                                playingTurn = play, canEdit = !state.busy,
                                onEdit = { editing = fact },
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
    }

    editing?.let { fact ->
        EditFact(
            fact, detail.names, evidence = fact.evidence.mapNotNull(turns::get).map { turn ->
                turn.copy(text = Hinglish.reading(turn, hint, detail.feedback[turn.id]))
            },
            playingTurn = play, onPlay = actions::play, stopPlayback = actions::stopPlayback,
            close = {
                if (fact.review) actions.stopPlayback()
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
        IconButton(onClick = onHome) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to meetings", tint = Ink)
        }
        Column(Modifier.weight(1f)) {
            Text(meeting.title, style = Subheading, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(whenText(meeting.startedAt, "d MMM · h:mm a") + " · " + clock(meeting.durationMs), style = Small)
        }
        FilledIconButton(onClick = onPlay) {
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
private fun TabChoice(transcript: Boolean, select: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup().background(Line, RoundedCornerShape(18.dp)).padding(4.dp)) {
        listOf(false, true).forEach { isTranscript ->
            val isSelected = isTranscript == transcript
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(15.dp))
                    .background(if (isSelected) Color.White else Color.Transparent)
                    .selectable(isSelected, role = Role.Tab) { select(isTranscript) }
                    .heightIn(min = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (isTranscript) "Transcript" else "Notes", style = Body,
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
    focused: Boolean, playing: Boolean, canEdit: Boolean,
    onPlay: () -> Unit, onName: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth().background(if (playing || focused) Mint else Color.Transparent)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val id = turn.speaker
            val rename = if (id == null) Modifier else Modifier.clickable(
                enabled = canEdit, role = Role.Button, onClickLabel = "Rename speaker",
            ) { onName(id) }
            Box(rename.sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = 6.dp),
                contentAlignment = Alignment.CenterStart) {
                VoiceMarker(id, names)
            }
            TimeButton(turn, playing, onPlay)
            if (turn.overlap) Box(Modifier.align(Alignment.CenterVertically)) { OverlapLabel() }
        }
        if (edited) Text("Corrected", style = Small, color = Spruce, modifier = Modifier.padding(start = 6.dp))
        Text(text, style = TranscriptBody,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp).padding(bottom = 8.dp))
        HorizontalDivider(color = Line)
    }
}

@Composable
private fun NoteCard(
    fact: Fact, names: Map<String, String>, evidence: List<Turn>, playingTurn: Long?, canEdit: Boolean,
    onEdit: () -> Unit, onEvidence: (Turn) -> Unit,
) {
    Panel(background = if (fact.review) Cream else Color.White) {
        if (fact.review) {
            Text(ReviewPolicy.question(fact, evidence), style = Small, color = Honey, fontWeight = FontWeight.SemiBold)
        }
        Text(fact.text, style = Body, fontWeight = if (fact.type == FactType.ACTION) FontWeight.SemiBold else FontWeight.Normal)
        if (fact.type == FactType.ACTION) {
            val owner = resolvedName(fact.owner, names) ?: if (fact.review) "Owner unclear" else "Open"
            val date = fact.due?.let { "Due $it" } ?: if (fact.review) "Date unverified" else "No due date"
            Text("$owner  ·  $date", style = Small, color = Ink)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (evidence.isEmpty()) Text("No linked audio", style = Small)
                evidence.forEach { turn ->
                    TimeButton(turn, playingTurn == turn.id) { onEvidence(turn) }
                }
            }
            TextButton(enabled = canEdit, onClick = onEdit) { Text(if (fact.review) "Review" else "Edit") }
        }
    }
}

internal fun resolvedName(owner: String?, names: Map<String, String>): String? {
    if (owner == null || !owner.startsWith("Speaker ")) return owner
    return names[owner.removePrefix("Speaker ")] ?: owner
}

@Composable
private fun TimeButton(turn: Turn, playing: Boolean, play: () -> Unit) {
    val time = clock(turn.startMs)
    TextButton(onClick = play, contentPadding = PaddingValues(horizontal = 4.dp),
        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics {
            contentDescription = if (playing) "Stop playback at $time" else "Play source at $time"
        }) {
        Icon(if (playing) Icons.Default.Stop else Icons.Default.PlayArrow,
            contentDescription = null, modifier = Modifier.size(15.dp))
        Text(time, style = TimeStyle, color = Spruce)
    }
}
