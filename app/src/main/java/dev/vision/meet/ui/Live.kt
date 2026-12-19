package dev.vision.meet.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vision.meet.Actions
import dev.vision.meet.Detail
import dev.vision.meet.Hinglish
import dev.vision.meet.RunProfile
import dev.vision.meet.SpeechHint
import dev.vision.meet.Screen
import dev.vision.meet.audioOnlyOverlap
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.sqrt

@Composable
internal fun Live(state: Screen, detail: Detail, actions: Actions) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 6.dp)) {
        val compact = maxHeight < 430.dp
        if (compact) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(.4f).fillMaxHeight()) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        RecordingHeader(detail, state.level, true)
                    }
                    Stop(actions)
                }
                TranscriptStream(state, detail, actions, Modifier.weight(.6f))
            }
        } else {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                RecordingHeader(detail, state.level, false)
                TranscriptStream(state, detail, actions, Modifier.weight(1f))
                Stop(actions)
            }
        }
    }
}

@Composable
private fun RecordingHeader(detail: Detail, level: Float, compact: Boolean) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).background(Coral, CircleShape))
            Text(if (detail.meeting.durationMs == 0L) "STARTING MICROPHONE" else "RECORDING", modifier = Modifier.padding(start = 7.dp), style = Label, color = Coral)
        }
        Text(detail.meeting.title, style = Subheading, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(
            Modifier.fillMaxWidth().background(Night, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(clock(detail.meeting.durationMs), style = TimeStyle, fontWeight = FontWeight.Medium,
                color = Color.White, fontSize = if (compact) 20.sp else 26.sp,
                lineHeight = if (compact) 25.sp else 31.sp)
            LiveMeter(level, Modifier.weight(1f).height(28.dp))
        }
    }
}

@Composable
private fun LiveMeter(level: Float, modifier: Modifier) {
    val latest by rememberUpdatedState(level)
    val history = remember { mutableStateListOf<Float>() }
    // Sample real levels at a steady display rate, independent of recogniser callbacks.
    LaunchedEffect(Unit) {
        while (true) {
            if (history.size == 48) history.removeAt(0)
            history.add(sqrt(latest.coerceIn(0f, 1f)))
            delay(80L)
        }
    }
    Canvas(modifier) {
        val step = size.width / 48f
        repeat(48) { i ->
            val height = (history.getOrNull(i - 48 + history.size) ?: 0f) * size.height * .42f
            val x = step * (i + .5f)
            drawLine(
                if (height < 1f) Dew.copy(alpha = .4f) else Dew,
                Offset(x, center.y - height), Offset(x, center.y + height),
                strokeWidth = (step * .5f).coerceAtMost(3.dp.toPx()), cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
private fun TranscriptStream(state: Screen, detail: Detail, actions: Actions, modifier: Modifier) {
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val awayFromEnd by remember { derivedStateOf { scroll.firstVisibleItemIndex > 0 || scroll.firstVisibleItemScrollOffset > 50 } }
    val turns = detail.turns
    val mode = remember(detail.meeting.profile) { RunProfile.parse(detail.meeting.profile).hint }
    val partial = remember(state.partial, mode) {
        val draft = state.partial.trim()
        if (mode == SpeechHint.MIXED) Hinglish.display(draft) else draft
    }
    val warning = state.status ?: detail.meeting.message
    Column(modifier.fillMaxHeight()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Live transcript", style = Small, color = Ink, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).padding(vertical = 4.dp))
            if (awayFromEnd) {
                TextButton(onClick = { scope.launch { scroll.animateScrollToItem(0) } }) {
                    Icon(Icons.Default.KeyboardArrowDown, null)
                    Text("Latest")
                }
            }
        }
        if (warning != null) {
            Box(Modifier.heightIn(max = 105.dp).verticalScroll(rememberScrollState())) {
                Notice(warning, dismiss = if (state.status != null) actions::dismiss else null)
            }
        }
        if (turns.isEmpty() && partial.isBlank()) {
            Text("Waiting for live text…", modifier = Modifier.padding(top = 14.dp), style = Body, color = Muted)
        } else {
            // Bottom anchoring follows new speech unless the reader has scrolled back.
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), state = scroll,
                reverseLayout = true, verticalArrangement = Arrangement.spacedBy(7.dp, Alignment.Top),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                item(key = "draft") {
                    if (partial.isNotEmpty()) {
                        Text(partial, style = TranscriptBody, color = Spruce, fontWeight = FontWeight.Medium,
                            modifier = Modifier.fillMaxWidth())
                    }
                }
                items(turns.size, key = { turns[turns.lastIndex - it].id }) { index ->
                    val turn = turns[turns.lastIndex - index]
                    Column(Modifier.fillMaxWidth()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (turn.speaker != null || turn.overlap) {
                                VoiceMarker(turn.speaker, detail.names, overlap = turn.overlap, overlapVoices = turn.overlapVoices)
                            }
                            Text(clock(turn.startMs), style = TimeStyle)
                            if (turn.overlap && !turn.audioOnlyOverlap) OverlapLabel()
                        }
                        Text(if (turn.audioOnlyOverlap) "$AUDIO_OVERLAP_LABEL after recording"
                            else remember(turn.text, mode) { Hinglish.reading(turn, mode, null) },
                            style = TranscriptBody, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
private fun Stop(actions: Actions) {
    Action("Stop recording", Icons.Default.Stop, Modifier.fillMaxWidth(),
        background = Coral, onClick = actions::stop)
}

@Composable
internal fun Processing(state: Screen, detail: Detail, actions: Actions) {
    val mode = remember(detail.meeting.profile) { RunProfile.parse(detail.meeting.profile).hint }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
    ) {
        Mark()
        Text("Preparing notes & tasks", style = Title)
        Text(detail.meeting.title + " · " + clock(detail.meeting.durationMs), style = Body)
        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Spruce, trackColor = Mint)
        Text(detail.meeting.message ?: "Processing the recording on this phone.", style = Body, color = Muted)
        Text("Your summary and action items will open together in Notes & tasks.", style = Small)
        state.status?.let { Notice(it, dismiss = actions::dismiss) }
        detail.turns.lastOrNull()?.let { turn ->
            Column(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(20.dp)).padding(18.dp)) {
                Text(clock(turn.startMs), style = TimeStyle)
                Text(if (turn.audioOnlyOverlap) "$AUDIO_OVERLAP_LABEL after processing"
                    else remember(turn.text, mode) { Hinglish.reading(turn, mode, null) },
                    style = TranscriptBody, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
