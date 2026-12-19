package dev.vision.meet.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val Paper = Color(0xFFF8F8F3)
internal val Ink = Color(0xFF142B29)
internal val Spruce = Color(0xFF075B51)
internal val Night = Color(0xFF093E39)
internal val Mint = Color(0xFFE1F1E9)
internal val Dew = Color(0xFFA4F0C7)
internal val Muted = Color(0xFF566966)
internal val Line = Color(0xFFDFE6E0)
internal val Coral = Color(0xFFBA3B31)
internal val Honey = Color(0xFF77450B)
internal val Cream = Color(0xFFFFEECF)
internal val Round = RoundedCornerShape(22.dp)
internal val Title = TextStyle(
    color = Ink, fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold,
    letterSpacing = (-0.9).sp,
)
internal val Subheading = TextStyle(
    color = Ink, fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold,
    letterSpacing = (-0.35).sp,
)
internal val Body = TextStyle(color = Ink, fontSize = 16.sp, lineHeight = 24.sp)
internal val TranscriptBody = Body.copy(lineHeight = 23.sp)
internal val Small = TextStyle(color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
internal val Label = Small.copy(
    fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp,
)
internal val TimeStyle = Small.copy(fontFamily = FontFamily.Monospace, letterSpacing = (-0.4).sp)
internal val MinutesColours = lightColorScheme(
    primary = Spruce, onPrimary = Color.White, primaryContainer = Mint, onPrimaryContainer = Night,
    secondary = Muted, secondaryContainer = Mint, onSecondaryContainer = Night,
    background = Paper, onBackground = Ink, surface = Paper, onSurface = Ink,
    surfaceVariant = Mint, onSurfaceVariant = Muted, outline = Muted, outlineVariant = Line,
    surfaceContainerHigh = Color.White, error = Coral,
)

private val india = Locale.forLanguageTag("en-IN")

internal fun whenText(ms: Long, pattern: String): String =
    DateTimeFormatter.ofPattern(pattern, india).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(ms))

internal fun clock(ms: Long): String {
    val sec = ms.coerceAtLeast(0L) / 1_000
    return "%02d:%02d".format(Locale.ROOT, sec / 60, sec % 60)
}

private val speakerLabel = Regex("[A-Z]|[1-9][0-9]*")

internal fun soloVoice(id: String?): String? = id?.takeIf(speakerLabel::matches)

@Composable
internal fun VoiceMarker(
    id: String?, names: Map<String, String>, modifier: Modifier = Modifier,
    overlap: Boolean = false, overlapVoices: String? = null,
) {
    if (overlap) {
        // Old recordings may only say that voices overlapped. A lone label
        // does not establish who was speaking over whom.
        val shared = overlapVoices?.split(',')?.map(String::trim)?.distinct()
            ?.takeIf { it.size > 1 && it.all(speakerLabel::matches) }
        val description = shared?.joinToString(", ") { names[it] ?: "Speaker $it" } ?: "Voices unclear"
        Text(shared?.joinToString(" + ") ?: "Voices", style = Small, fontWeight = FontWeight.Bold,
            color = Honey, modifier = modifier.semantics { contentDescription = description })
        return
    }
    val label = soloVoice(id)
    val name = label?.let(names::get)
    val description = when {
        label == null -> "Unknown speaker"
        name == null -> "Speaker $label"
        else -> "$name, speaker $label"
    }
    Text(name ?: label ?: "Unclear", style = Small, fontWeight = FontWeight.Bold, color = Spruce,
        modifier = modifier.semantics { contentDescription = description })
}

@Composable
internal fun OverlapLabel() {
    Text("Overlap", style = Small, color = Honey,
        modifier = Modifier.semantics { contentDescription = "Overlapping voices" })
}

internal const val AUDIO_OVERLAP_LABEL = "Voices overlap · listen"

/** A playback control only. Never pass this label to recognition, notes or feedback. */
@Composable
internal fun OverlapAudioButton(startMs: Long, playing: Boolean, enabled: Boolean, onPlay: () -> Unit) {
    val action = if (playing) "Stop overlapping voices" else "Play overlapping voices"
    Box(
        Modifier.fillMaxWidth().clickable(
            enabled = enabled, role = Role.Button, onClickLabel = "$action at ${clock(startMs)}",
            onClick = onPlay,
        ).heightIn(min = 48.dp).padding(horizontal = 6.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(AUDIO_OVERLAP_LABEL, style = Body, fontWeight = FontWeight.SemiBold, color = Spruce)
    }
}

@Composable
internal fun Mark() {
    Canvas(
        Modifier.size(38.dp).background(Night, RoundedCornerShape(12.dp)).padding(8.dp)
    ) {
        listOf(.32f, .68f, .94f, .53f, .26f).forEachIndexed { i, amp ->
            val x = size.width * (i + .5f) / 5f
            val height = size.height * amp / 2f
            drawLine(
                if (i == 2) Color.White else Dew,
                Offset(x, center.y - height), Offset(x, center.y + height),
                strokeWidth = size.width / 8f, cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
internal fun Tile(
    icon: ImageVector,
    bg: Color = Mint,
    tint: Color = Spruce,
) {
    Box(Modifier.size(42.dp).background(bg, CircleShape), Alignment.Center) {
        Icon(icon, contentDescription = null, Modifier.size(21.dp), tint = tint)
    }
}

@Composable
internal fun Panel(
    modifier: Modifier = Modifier,
    background: Color = Color.White,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.fillMaxWidth().clip(Round).background(background)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
internal fun Action(
    text: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    background: Color = Spruce,
    foreground: Color = Color.White,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 54.dp),
        colors = ButtonDefaults.buttonColors(containerColor = background, contentColor = foreground),
        shape = RoundedCornerShape(17.dp),
        contentPadding = PaddingValues(horizontal = 17.dp, vertical = 10.dp),
        enabled = enabled,
    ) {
        Icon(icon, contentDescription = null, Modifier.size(22.dp))
        Spacer(Modifier.width(9.dp))
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    }
}

@Composable
internal fun Notice(
    text: String,
    dismiss: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Cream)
            .then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick))
            .padding(start = 13.dp, end = if (dismiss == null) 13.dp else 2.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Info, contentDescription = null, Modifier.size(19.dp), tint = Honey)
        Spacer(Modifier.width(10.dp))
        Text(text, style = Small, color = Honey, modifier = Modifier.weight(1f))
        if (dismiss != null) {
            IconButton(onClick = dismiss) {
                Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = Honey)
            }
        }
    }
}

@Composable
internal fun SectionHeading(text: String, suffix: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = Subheading, modifier = Modifier.weight(1f))
        if (suffix != null) {
            Text(suffix, style = Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
