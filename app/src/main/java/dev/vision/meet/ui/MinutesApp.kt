package dev.vision.meet.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vision.meet.Actions
import dev.vision.meet.Event
import dev.vision.meet.Meeting
import dev.vision.meet.Screen
import dev.vision.meet.Stage
import dev.vision.meet.SpeechHint
import dev.vision.meet.audioOnlyOverlap
import kotlin.math.exp
import kotlin.math.sin

internal val SpeechHint.label: String get() = when (this) {
    SpeechHint.MIXED -> "Auto"
    SpeechHint.ENGLISH -> "English"
    SpeechHint.HINDI -> "Hindi"
}

@Composable
fun MinutesApp(state: Screen, actions: Actions) {
    MaterialTheme(colorScheme = MinutesColours) {
        Box(
            Modifier.fillMaxSize().background(Paper).safeDrawingPadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            val detail = state.current
            Box(Modifier.widthIn(max = 660.dp).fillMaxSize()) {
                key(detail?.meeting?.id) {
                    when {
                        detail == null -> Library(state, actions)
                        detail.meeting.stage == Stage.RECORDING -> Live(state, detail, actions)
                        detail.meeting.stage == Stage.PROCESSING -> Processing(state, detail, actions)
                        else -> MeetingNotes(state, detail, actions)
                    }
                }
            }
        }
    }
}

@Composable
private fun Library(state: Screen, actions: Actions) {
    var settings by rememberSaveable { mutableStateOf(false) }
    val ready = state.models.isNotEmpty() && state.models.values.all { it }

    LazyColumn(
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 34.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Mark()
                Text("Minutes", style = Title, modifier = Modifier.padding(start = 10.dp).weight(1f))
                IconButton(onClick = { settings = true }) {
                    Icon(Icons.Outlined.Tune, contentDescription = "On-device models and diagnostics", tint = Ink)
                }
            }
        }
        state.status?.let { item { Notice(it, dismiss = actions::dismiss) } }
        item {
            Box(Modifier.fillMaxWidth().clip(Round).background(Night)) {
                // A decorative print on the cover, separate from the microphone meter.
                Canvas(Modifier.align(Alignment.TopEnd).width(136.dp).height(109.dp)) {
                    val n = 32
                    repeat(n) { i ->
                        val t = i / n.toFloat()
                        val x = t * size.width
                        val y = center.y * (1f + .1f * sin(t * 6f))
                        val envelope = exp(-13f * (t - .72f) * (t - .72f))
                        val h = size.height * envelope * (.24f + .16f * sin(26f * t))
                        drawLine(Dew.copy(alpha = .35f * t), Offset(x, y - h), Offset(x, y + h),
                            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                    }
                }
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Lock, null, Modifier.size(14.dp), tint = Dew)
                        Spacer(Modifier.width(6.dp))
                        Text("ON THIS PHONE", style = Label, color = Dew)
                    }
                    Text("New meeting", style = Title, color = Color.White)
                    if (state.speechHint != SpeechHint.MIXED) {
                        Text("Speech hint · " + state.speechHint.label, style = Small, color = Dew)
                    }
                    Text("Make sure everyone agrees to be recorded.",
                        style = Small, color = Color(0xFFD0E8DD))
                    Action(
                        "Start recording", Icons.Default.Mic, Modifier.fillMaxWidth(),
                        background = Dew, foreground = Night, enabled = !state.busy,
                    ) { actions.record() }
                }
            }
        }
        state.suggestion?.let { suggestion ->
            item(key = "review-suggestion") {
                val duration = suggestion.turn.endMs - suggestion.turn.startMs
                val length = if (duration < 1_000) "$duration ms" else "${(duration + 999) / 1_000} s"
                Panel(background = Mint) {
                    val isNote = suggestion.factId != null
                    Text(when {
                        isNote -> "One note to check"
                        suggestion.turn.audioOnlyOverlap -> AUDIO_OVERLAP_LABEL
                        else -> "Did we hear this correctly?"
                    }, style = Body, fontWeight = FontWeight.SemiBold)
                    Text(suggestion.reason + " · " + length, style = Small)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled = !state.busy, onClick = actions::openSuggestion) { Text(if (isNote) "Review note" else "Review clip") }
                        TextButton(enabled = !state.busy, onClick = actions::dismissSuggestion) { Text("Skip") }
                    }
                }
            }
        }
        if (!ready) {
            item {
                Notice("Some models are unavailable. Audio can still be saved. Tap for setup details.",
                    onClick = { settings = true })
            }
        }
        if (!state.calendarAllowed) {
            item {
                Panel(onClick = actions::calendar) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Tile(Icons.Outlined.CalendarToday)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text("Show calendar meetings", style = Body, fontWeight = FontWeight.SemiBold)
                            Text("Use events already on this phone.", style = Small)
                        }
                        Chevron()
                    }
                }
            }
        } else if (state.events.isNotEmpty()) {
            item { SectionHeading("On your calendar") }
            items(state.events) { event ->
                ScheduleCard(event, !state.busy) { actions.record(event.title) }
            }
        }
        item { SectionHeading("Recent meetings") }
        if (state.recent.isEmpty()) {
            item {
                Column(Modifier.padding(vertical = 10.dp)) {
                    Text("Your library is empty", style = Body, fontWeight = FontWeight.Medium)
                    Text("Recordings, notes and action items will appear here.", style = Small)
                }
            }
        } else {
            items(state.recent, key = { it.id }) { meeting ->
                HistoryCard(meeting) { if (!state.busy) actions.open(meeting.id) }
            }
        }
    }
    if (settings) DeviceDialog(state, actions) { settings = false }
}

@Composable
private fun ScheduleCard(event: Event, enabled: Boolean, start: () -> Unit) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(event.title, style = Body, fontWeight = FontWeight.SemiBold)
                Text(
                    whenText(event.start, "d MMM · h:mm a") + " – " + whenText(event.end, "h:mm a"),
                    style = Small,
                )
            }
            TextButton(onClick = start, enabled = enabled) {
                Icon(Icons.Default.Mic, contentDescription = null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Record")
            }
        }
    }
}

@Composable
private fun HistoryCard(meeting: Meeting, onClick: () -> Unit) {
    Panel(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Tile(Icons.Outlined.GraphicEq)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(meeting.title, style = Body, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(whenText(meeting.startedAt, "d MMM · h:mm a") + " · " + clock(meeting.durationMs), style = Small)
                val status = when (meeting.stage) {
                    Stage.RECORDING -> "Recording"
                    Stage.PROCESSING -> "Preparing notes & tasks"
                    Stage.INTERRUPTED -> "Interrupted"
                    Stage.PARTIAL -> "Needs attention"
                    Stage.READY -> "Notes & tasks · Transcript"
                }
                Text(status, color = if (meeting.stage == Stage.READY) Spruce else Honey, style = Small)
            }
            Chevron()
        }
    }
}

@Composable
private fun Chevron() {
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Muted)
}

@Composable
private fun DeviceDialog(state: Screen, actions: Actions, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("On this phone", style = Subheading) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("LOCAL MODELS", style = Label)
                state.models.forEach { (model, ready) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (ready) Icons.Outlined.CheckCircle else Icons.Outlined.Info,
                            contentDescription = if (ready) "Installed" else "Missing",
                            modifier = Modifier.size(18.dp), tint = if (ready) Spruce else Honey)
                        Text(model, style = Small, color = Ink, modifier = Modifier.padding(start = 8.dp))
                    }
                }
                if (state.models.isEmpty() || state.models.values.any { !it }) {
                    Text("Use the setup tool on your Mac to transfer missing model files over USB.", style = Small)
                }
                HorizontalDivider()
                Text("PROCESSING PROFILE", style = Label)
                Column(Modifier.selectableGroup()) {
                    val options = buildList {
                        add("balanced" to "GPU with CPU fallback")
                        add("cpu" to "CPU only")
                        add("recall" to "Distant voices · beta")
                        if (state.fastInstalled) add("fast" to "Live captions · 160 ms")
                    }
                    options.forEach { (id, title) ->
                        val selected = state.profile == id
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(selected = selected, enabled = !state.busy, role = Role.RadioButton) {
                                    actions.profile(id)
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selected, onClick = null, enabled = !state.busy)
                            Text(title, color = Ink, fontSize = 14.sp, modifier = Modifier.padding(start = 10.dp))
                        }
                    }
                }
                if (state.profile == "recall") {
                    Text("Distant voices may catch more quiet speech but can substitute incorrect words. Check names, numbers and dates against the audio.", style = Small)
                }
                HorizontalDivider()
                Text("SPEECH LANGUAGE", style = Label)
                Row(Modifier.testTag("speech-hints").horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SpeechHint.entries.forEach { hint ->
                        FilterChip(
                            selected = state.speechHint == hint,
                            onClick = { actions.hint(hint) },
                            enabled = !state.busy,
                            label = { Text(hint.label) },
                        )
                    }
                }
                Text("Keep Auto for Hinglish. Choose a language for a meeting spoken in one language.", style = Small)
                Text("Changes apply to the next recording or retry.", style = Small)
                if (state.fastInstalled) Text("Standard captions use 560 ms windows. The 160 ms option uses GPU notes with CPU fallback.", style = Small)
                if (state.diagnostics.isNotEmpty()) {
                    HorizontalDivider()
                    Text("DIAGNOSTICS", style = Label)
                    state.diagnostics.forEach { Text(it, style = TimeStyle) }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Done") } },
    )
}
