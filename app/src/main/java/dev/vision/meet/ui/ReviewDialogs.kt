package dev.vision.meet.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Meeting
import dev.vision.meet.ReviewPolicy
import dev.vision.meet.RunProfile
import dev.vision.meet.Turn
import dev.vision.meet.audioOnlyOverlap

private const val MAX_NOTE_LENGTH = 2_000
private const val MAX_ACTION_FIELD = 200
// Request private input and keep the note visible while editing.
private val noteKeyboard = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)

@Composable
internal fun EditFact(
    original: Fact, names: Map<String, String>, evidence: List<Turn>,
    disputed: Boolean, suggestedTurn: Long?,
    playingTurn: Long?, onPlay: (Long) -> Unit, stopPlayback: () -> Unit,
    close: () -> Unit, reject: (() -> Unit)?, save: (Fact) -> Unit,
) {
    val creating = reject == null
    val ownerLabel = resolvedName(original.owner, names).orEmpty()
    var text by remember(original.id) { mutableStateOf(original.text) }
    var owner by remember(original.id) { mutableStateOf(ownerLabel) }
    var due by remember(original.id) { mutableStateOf(original.due.orEmpty()) }
    var selectedSource by remember(original.id) { mutableStateOf(playingTurn ?: suggestedTurn) }
    val action = original.type == FactType.ACTION
    val review = original.review && !disputed
    val changed = text.trim() != original.text.trim() || owner.trim() != ownerLabel.trim() ||
        due.trim() != original.due.orEmpty().trim()
    // Preserve an existing speaker link if its display name was left alone.
    val assigned = if (owner.trim() == ownerLabel) original.owner else owner.trim().ifBlank { null }
    val updated = original.copy(text = text.trim(), owner = assigned, due = due.trim().ifBlank { null }, review = false)
    val longText = updated.text.length > MAX_NOTE_LENGTH
    val longOwner = action && updated.owner.orEmpty().length > MAX_ACTION_FIELD
    val longDue = action && updated.due.orEmpty().length > MAX_ACTION_FIELD
    var confirmRemoval by remember(original.id) { mutableStateOf(false) }
    if (confirmRemoval && reject != null) {
        ConfirmAction(
            title = "Remove this item?",
            description = "This removes the item from your notes. The recording and transcript stay on this phone.",
            button = "Remove", destructive = true,
            close = { confirmRemoval = false }, execute = reject,
        )
        return
    }

    AlertDialog(
        onDismissRequest = close,
        title = {
            Text(when {
                creating -> "New action"
                disputed -> "Edit or remove this note"
                review -> ReviewPolicy.question(original, evidence)
                else -> "Edit note"
            }, style = Subheading)
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val remove = {
                    stopPlayback()
                    confirmRemoval = true
                }
                if (disputed) {
                    Text("Correct the details below or remove the note. The original recording and transcript stay intact.", style = Small)
                    TextButton(onClick = remove) { Text("Remove from notes", color = Coral) }
                }
                ReviewSources(evidence, selectedSource, playingTurn) { id ->
                    selectedSource = id
                    onPlay(id)
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(if (action) "Task" else "Note") },
                    modifier = Modifier.fillMaxWidth().testTag("note-text"),
                    keyboardOptions = noteKeyboard, isError = longText,
                    maxLines = 5,
                )
                if (longText) Text("Use up to $MAX_NOTE_LENGTH characters.", style = Small, color = Coral)
                if (action) {
                    OutlinedTextField(
                        value = owner,
                        onValueChange = { owner = it },
                        label = { Text(if (creating) "Owner (optional)" else "Owner") },
                        supportingText = {
                            Text(if (longOwner) "Use up to $MAX_ACTION_FIELD characters."
                                else "Leave blank to mark this task Open.")
                        },
                        modifier = Modifier.fillMaxWidth().testTag("note-owner"),
                        keyboardOptions = noteKeyboard, isError = longOwner,
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = due,
                        onValueChange = { due = it },
                        label = { Text(if (creating) "Due date (optional)" else "Due date") },
                        modifier = Modifier.fillMaxWidth().testTag("note-due"),
                        keyboardOptions = noteKeyboard, isError = longDue,
                        singleLine = true,
                    )
                    if (longDue) Text("Use up to $MAX_ACTION_FIELD characters.", style = Small, color = Coral)
                }
                if (creating) {
                    Text("This action will link to the line and recording above.", style = Small)
                } else if (!disputed) {
                    Text("Your edits keep the original audio and transcript linked.", style = Small)
                    TextButton(onClick = remove) { Text("Remove from notes", color = Coral) }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = updated.text.isNotEmpty() && !longText && !longOwner && !longDue && (!disputed || changed),
                onClick = { save(updated) },
            ) { Text(when {
                creating -> "Save action"
                review -> "Confirm"
                else -> "Save changes"
            }) }
        },
        dismissButton = {
            TextButton(onClick = close) { Text(if (review) "Decide later" else "Cancel") }
        },
    )
}

@Composable
private fun ReviewSources(evidence: List<Turn>, selected: Long?, playingTurn: Long?, onPlay: (Long) -> Unit) {
    val source = evidence.firstOrNull { it.id == selected } ?: evidence.firstOrNull()
    if (source == null) {
        Text("No linked audio", style = Small, color = Honey)
        return
    }
    Column {
        Text("Source · " + clock(source.startMs), style = Small, color = Spruce)
        if (source.audioOnlyOverlap) {
            OverlapAudioButton(source.startMs, playingTurn == source.id, enabled = true) { onPlay(source.id) }
        } else {
            Text(source.text, style = Small, color = Ink)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            evidence.forEach { turn ->
                val playing = playingTurn == turn.id
                TextButton(onClick = { onPlay(turn.id) }) {
                    Icon(if (playing) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text((if (playing) "Stop" else "Play") + " · " + clock(turn.startMs))
                }
            }
        }
    }
}

@Composable
internal fun RenameSpeaker(id: String, initial: String?, close: () -> Unit, save: (String) -> Unit) {
    var name by remember(id) { mutableStateOf(initial.orEmpty()) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Name speaker $id", style = Subheading) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Updates this voice and linked tasks throughout this meeting.", style = Body)
                OutlinedTextField(value = name, onValueChange = { name = it },
                    label = { Text("Name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                if (!initial.isNullOrBlank()) {
                    Text("Clear the name to restore Speaker $id.", style = Small)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.trim() != initial.orEmpty(),
                onClick = { save(name.trim()) },
            ) { Text(if (name.isBlank() && !initial.isNullOrBlank()) "Remove name" else "Save name") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
internal fun ConfirmAction(
    title: String, description: String, button: String, destructive: Boolean,
    close: () -> Unit, execute: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title, style = Subheading) },
        text = { Text(description, style = Body) },
        confirmButton = {
            TextButton(onClick = execute) { Text(button, color = if (destructive) Coral else Spruce) }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
internal fun ConfirmRetry(close: () -> Unit, execute: (Int?) -> Unit) {
    var count by remember { mutableStateOf<Int?>(null) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Regenerate notes?", style = Subheading) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Regenerating processes the entire recording again. It may replace your transcript, edits and speaker names. The audio stays intact.", style = Body)
                Text("To correct one note, cancel and use Review or Edit on the note.", style = Small)
                Text("How many people spoke?", style = Subheading)
                Text("If only two people spoke, choose 2. If unsure, keep Auto. This applies to this run only.", style = Small)
                FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (listOf<Int?>(null) + RunProfile.speakerCounts).forEach { option ->
                        FilterChip(
                            selected = count == option,
                            onClick = { count = option },
                            label = { Text(option?.toString() ?: "Auto") },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { execute(count) }) { Text("Regenerate") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
internal fun Diagnostics(meeting: Meeting, events: List<String>, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Meeting diagnostics", style = Subheading) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val run = RunProfile.parse(meeting.profile)
                Text("Profile · " + run.preset, style = Small)
                Text("Speech hint · " + run.hint.label, style = Small)
                Text("Speaker count setting · " + (run.speakerCount?.toString() ?: "Auto"), style = Small)
                Text("Status · " + meeting.stage.name.lowercase(), style = Small)
                HorizontalDivider()
                if (events.isEmpty()) Text("No diagnostic events available.", style = Small)
                events.forEach { Text(it, style = TimeStyle) }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Done") } },
    )
}
