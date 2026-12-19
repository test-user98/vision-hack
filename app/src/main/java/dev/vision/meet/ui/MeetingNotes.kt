package dev.vision.meet.ui

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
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
    var transcript by rememberSaveable { mutableStateOf(detail.facts.isEmpty() && detail.turns.isNotEmpty()) }
    var source by rememberSaveable { mutableStateOf<Long?>(null) }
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
        }) { dialog = it }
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
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (partial) Incomplete(meeting, state.busy) { dialog = MenuAction.RETRY }
                        if (detail.turns.any { it.speaker != null }) {
                            Text("Tap a speaker to name their voice in this meeting.", style = Small)
                        }
                        if (detail.turns.isEmpty()) Text("No transcript saved.", style = Body)
                    }
                }
                items(detail.turns, key = { it.id }) { turn ->
                    TranscriptLine(
                        turn, detail.names, focused = source == turn.id,
                        playing = play == turn.id, canEdit = !state.busy, onPlay = { actions.play(turn.id) },
                        onName = { renaming = it },
                    )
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
            fact, detail.names, evidence = fact.evidence.mapNotNull(turns::get),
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
    onPlay: () -> Unit, choose: (MenuAction) -> Unit,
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
    turn: Turn, names: Map<String, String>, focused: Boolean, playing: Boolean, canEdit: Boolean,
    onPlay: () -> Unit, onName: (String) -> Unit,
) {
    Panel(background = if (playing || focused) Mint else Color.White) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val id = turn.speaker
            if (id == null) {
                Text("Unknown speaker", style = Small, modifier = Modifier.weight(1f))
            } else {
                TextButton(
                    onClick = { onName(id) }, enabled = canEdit, modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(end = 6.dp),
                ) {
                    Text(names[id] ?: "Speaker $id", style = Body, color = Spruce,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Icon(Icons.Outlined.Edit, "Rename speaker", modifier = Modifier.size(16.dp))
                }
            }
            TimeButton(turn, playing, onPlay)
        }
        if (turn.overlap) Text("Overlapping voices", style = Small, color = Honey)
        Text(turn.text, style = Body)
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
    TextButton(onClick = play, contentPadding = PaddingValues(horizontal = 8.dp)) {
        Icon(if (playing) Icons.Default.Stop else Icons.Default.PlayArrow,
            contentDescription = if (playing) "Stop playback" else "Play source at",
            modifier = Modifier.size(18.dp))
        Text(clock(turn.startMs), style = TimeStyle, color = Spruce)
    }
}
