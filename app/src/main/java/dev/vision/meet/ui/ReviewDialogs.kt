package dev.vision.meet.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.vision.meet.Fact
import dev.vision.meet.FactType
import dev.vision.meet.Meeting
import dev.vision.meet.RunProfile

@Composable
internal fun EditFact(
    original: Fact, names: Map<String, String>, close: () -> Unit,
    reject: () -> Unit, save: (Fact) -> Unit,
) {
    val ownerLabel = resolvedName(original.owner, names).orEmpty()
    var text by remember(original.id) { mutableStateOf(original.text) }
    var owner by remember(original.id) { mutableStateOf(ownerLabel) }
    var due by remember(original.id) { mutableStateOf(original.due.orEmpty()) }
    val action = original.type == FactType.ACTION
    var confirmRemoval by remember(original.id) { mutableStateOf(false) }
    if (confirmRemoval) {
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
        title = { Text(if (original.review) "Check the details" else "Edit note", style = Subheading) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(if (action) "Task" else "Note") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 5,
                )
                if (action) {
                    OutlinedTextField(
                        value = owner,
                        onValueChange = { owner = it },
                        label = { Text("Owner") },
                        supportingText = { Text("Leave blank to mark this task Open.") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = due,
                        onValueChange = { due = it },
                        label = { Text("Due date") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
                Text("Your edits keep the original audio and transcript linked.", style = Small)
                TextButton(onClick = { confirmRemoval = true }) {
                    Text("Remove from notes", color = Coral)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank(),
                onClick = {
                    // Preserve an existing speaker link if its display name was left alone.
                    val assigned = if (owner.trim() == ownerLabel) original.owner else owner.trim().ifBlank { null }
                    save(original.copy(
                        text = text.trim(), owner = assigned,
                        due = due.trim().ifBlank { null }, review = false,
                    ))
                },
            ) { Text(if (original.review) "Confirm" else "Save changes") }
        },
        dismissButton = {
            TextButton(onClick = close) { Text(if (original.review) "Decide later" else "Cancel") }
        },
    )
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
                Text("A successful retry may replace edits and speaker names. The recording stays intact.", style = Body)
                Text("How many people spoke?", style = Subheading)
                Text("Choose the exact number for this retry. If unsure, keep Auto.", style = Small)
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
