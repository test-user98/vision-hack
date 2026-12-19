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
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.vision.meet.TranscriptFeedback
import dev.vision.meet.TranscriptVote

private const val MAX_CORRECTION = 2_000

@Composable
internal fun RatingButtons(
    target: String, up: Boolean, down: Boolean = false, enabled: Boolean = true,
    onUp: () -> Unit, onDown: () -> Unit,
) {
    Row(Modifier.selectableGroup()) {
        IconButton(
            onClick = { if (!up) onUp() }, enabled = enabled,
            modifier = Modifier.size(48.dp).semantics { selected = up },
        ) {
            Icon(if (up) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
                "$target is accurate", tint = if (up) Spruce else Muted)
        }
        IconButton(
            onClick = { if (!down) onDown() }, enabled = enabled,
            modifier = Modifier.size(48.dp).semantics { selected = down },
        ) {
            Icon(if (down) Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown,
                "$target is inaccurate", tint = if (down) Coral else Muted)
        }
    }
}

@Composable
internal fun TranscriptFeedbackBar(
    text: String, feedback: TranscriptFeedback?, last: Boolean, playing: Boolean,
    listen: () -> Unit, stop: () -> Unit, onRate: (TranscriptFeedback) -> Unit,
) {
    val corrected = feedback?.vote == TranscriptVote.CORRECTED || !feedback?.correction.isNullOrBlank()
    val initial = feedback?.correction?.takeIf { it.isNotBlank() } ?: text
    var editing by remember(text, feedback) { mutableStateOf(false) }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!corrected) {
            RatingButtons(
                "Transcript", up = feedback?.vote == TranscriptVote.UP, down = feedback?.vote == TranscriptVote.DOWN,
                onUp = { onRate(TranscriptFeedback(TranscriptVote.UP)) },
                onDown = { onRate(TranscriptFeedback(TranscriptVote.DOWN)) },
            )
        }
        if (corrected || feedback?.vote == TranscriptVote.DOWN) {
            TextButton(onClick = { stop(); editing = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Edit transcript")
            }
        }
    }

    if (!editing) return
    DisposableEffect(Unit) { onDispose { stop() } }
    var draft by remember(initial) { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val clean = draft.text.trim()
    val tooLong = clean.length > MAX_CORRECTION
    AlertDialog(
        onDismissRequest = { editing = false },
        title = { Text("Edit transcript", style = Subheading) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = if (playing) stop else listen, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(when {
                        playing -> "Stop playback"
                        last -> "Play through end"
                        else -> "Replay line"
                    })
                }
                Text("Add any missing words from this speaker. Use an offline keyboard. Original text and audio stay on your phone. Linked notes are flagged for review.", style = Small)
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
