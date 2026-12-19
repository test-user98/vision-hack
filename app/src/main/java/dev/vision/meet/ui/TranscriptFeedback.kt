package dev.vision.meet.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.vision.meet.TranscriptFeedback
import dev.vision.meet.TranscriptVote

private const val MAX_CORRECTION = 2_000

@Composable
internal fun TranscriptFeedbackBar(
    text: String, feedback: TranscriptFeedback?, onRate: (TranscriptFeedback) -> Unit,
) {
    val corrected = feedback?.vote == TranscriptVote.CORRECTED || !feedback?.correction.isNullOrBlank()
    val initial = feedback?.correction?.takeIf { it.isNotBlank() } ?: text
    var editing by remember(text, feedback) { mutableStateOf(false) }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!corrected) {
            Row(Modifier.selectableGroup()) {
                val up = feedback?.vote == TranscriptVote.UP
                val down = feedback?.vote == TranscriptVote.DOWN
                IconButton(
                    onClick = { if (!up) onRate(TranscriptFeedback(TranscriptVote.UP)) },
                    modifier = Modifier.size(48.dp).semantics { selected = up },
                ) {
                    Icon(if (up) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
                        "Transcript is accurate", tint = if (up) Spruce else Muted)
                }
                IconButton(
                    onClick = { if (!down) onRate(TranscriptFeedback(TranscriptVote.DOWN)) },
                    modifier = Modifier.size(48.dp).semantics { selected = down },
                ) {
                    Icon(if (down) Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown,
                        "Transcript is inaccurate", tint = if (down) Coral else Muted)
                }
            }
        }
        TextButton(onClick = { editing = true }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(if (corrected) "Edit correction" else "Correct")
        }
    }

    if (!editing) return
    var draft by remember(initial) { mutableStateOf(initial) }
    val clean = draft.trim()
    val tooLong = clean.length > MAX_CORRECTION
    AlertDialog(
        onDismissRequest = { editing = false },
        title = { Text("Correct transcript", style = Subheading) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Use a trusted offline keyboard. Edits stay on this phone. We keep the original text and audio, and flag linked notes for review without rerunning AI.", style = Small)
                OutlinedTextField(
                    value = draft, onValueChange = { draft = it },
                    label = { Text("Corrected text") },
                    modifier = Modifier.fillMaxWidth().testTag("transcript-correction"),
                    textStyle = TranscriptBody, minLines = 2, maxLines = 5,
                    // Ask Android to withhold surrounding text from the IME. Keep speech visible for editing.
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    isError = tooLong,
                    supportingText = { Text("${clean.length} / $MAX_CORRECTION") },
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = clean.isNotEmpty() && !tooLong && clean != initial.trim(),
                onClick = {
                    editing = false
                    onRate(TranscriptFeedback(TranscriptVote.CORRECTED, clean))
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Save correction") }
        },
        dismissButton = {
            TextButton(onClick = { editing = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
        },
    )
}
