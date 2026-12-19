package dev.vision.meet

import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in file benchmark. Identical ASR and speaker adapters. Never open a meeting or export words. */
@RunWith(AndroidJUnit4::class)
class ReferenceReplayTest {
    @Test fun compareWordsAndSpeakers() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.containsKey("fixture") && args.containsKey("hint"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val output = mutableMapOf(
            "ok" to 0L, "duration_ms" to 0L, "asr_ms" to 0L, "diarization_ms" to 0L,
            "ref_words" to 0L, "hyp_words" to 0L, "substitutions" to 0L, "deletions" to 0L,
            "insertions" to 0L, "ref_speakers" to 0L, "hyp_speakers" to 0L,
            "solo_ref_words" to 0L, "solo_deletions" to 0L,
            "overlap_ref_words" to 0L, "overlap_deletions" to 0L,
            "recall" to 0L, "english" to 0L,
        )
        for (row in 0..3) for (col in 0..5) output["speaker_$row$col"] = 0L
        try {
            val token = requireNotNull(args.getString("fixture"))
            require(UUID.fromString(token).toString() == token)
            val hint = requireNotNull(args.getString("hint"))
            require(hint == "en" || hint == "auto")
            val folder = File(context.noBackupFilesDir, "rehearsal").canonicalFile
            fun input(ext: String): File {
                val f = File(folder, "$token.$ext")
                require(f.isFile && f.canonicalFile == f)
                return f
            }
            val pcm = input("pcm")
            val bytes = pcm.length()
            require(bytes in 32L..57_600_000L && bytes % 2 == 0L)
            val duration = bytes / 32L
            output["duration_ms"] = duration
            val annotations = input("json")
            require(annotations.length() in 1L..2_000_000L)
            val annotation = annotations.readText().trim()
            val transcript = if (annotation.startsWith("{")) {
                val fields = JSONObject(annotation)
                require(fields.length() == 1)
                (fields.get("text") as String).also { require(it.isNotBlank() && it.length <= 524_288) }
            } else null
            val rows = if (transcript == null) JSONArray(annotation) else JSONArray()
            if (transcript == null) require(rows.length() in 1..12_000)
            val reference = List(rows.length()) { index ->
                val row = rows.getJSONArray(index)
                require(row.length() == 4)
                val start = row.getLong(0)
                val end = row.getLong(1)
                val label = row.getString(2)
                val word = row.getString(3)
                require(start >= 0 && start < end && end <= duration)
                require(label.length == 1 && label.first() in 'A'..'D')
                require(word.length in 1..160 && word.isNotBlank())
                Turn(index + 1L, start, end, word, label)
            }
            val preset = args.getString("preset", "balanced")
            require(preset == "balanced" || preset == "recall")
            val profile = RunProfile(preset, SpeechHint.parse(hint)).key
            // Report the configuration parsed by the handset, not the caller's requested mode.
            val resolved = RunProfile.parse(profile)
            output["recall"] = if (resolved.blankPenalty == 1f) 1L else 0L
            output["english"] = if (resolved.hint == SpeechHint.ENGLISH) 1L else 0L
            val models = Models.create(context, profile)
            check(models.speech.available() && models.speakers.available())
            val recognised = mutableListOf<Turn>()
            var asr = 0L
            var labels = 0L
            // The benchmark measures speech and attribution only, without loading the notes model.
            val skipNotes = object : NotesEngine {
                override fun available() = false
                override suspend fun generate(turns: List<Turn>, startedAt: Long): List<Fact> = error("Disabled")
            }
            val pipeline = Pipeline(models.speech, models.speakers, skipNotes, SystemClock::elapsedRealtime) { event ->
                when (event.kind) {
                    Update.Kind.LABEL -> recognised.add(requireNotNull(event.turn))
                    Update.Kind.TRACE -> when (event.text) {
                        "STT_REPLAY_MS" -> asr = event.value
                        "SPEAKER_MS" -> labels = event.value
                        else -> Unit
                    }
                    else -> Unit
                }
            }
            runBlocking { withTimeout(duration + 150_000) { pipeline.run(pcm, 0L) { true } } }
            check(asr > 0 && labels > 0 && recognised.isNotEmpty())
            val scores = if (transcript == null) ReferenceScore.score(reference, recognised)
                else ReferenceScore.transcriptOnly(transcript, recognised)
            check(scores.keys == output.keys - setOf("ok", "duration_ms", "asr_ms", "diarization_ms", "recall", "english"))
            output.putAll(scores)
            output["asr_ms"] = asr
            output["diarization_ms"] = labels
            output["ok"] = 1L
        } catch (_: Throwable) {
            // Source data, exceptions and transcripts must stay on the handset.
        } finally {
            instrumentation.sendStatus(0, Bundle().apply { putString("scores", JSONObject(output).toString()) })
        }
    }
}
