package dev.vision.meet

/** A zero end tells the PCM player to read to the last complete sample in the saved file. */
internal fun playbackEndMs(turn: Turn?, turns: List<Turn>, editing: Boolean): Long {
    if (turn == null) return 0L
    val clipEnd = turn.endMs + 450
    if (!editing) return clipEnd
    // A missed word can fall in the gap after this line or beyond the final ASR timestamp.
    val index = turns.indexOfFirst { it.id == turn.id }
    if (index < 0) return clipEnd
    val next = turns.asSequence().drop(index + 1).firstOrNull { !it.audioOnlyOverlap } ?: return 0L
    return maxOf(clipEnd, next.startMs)
}
