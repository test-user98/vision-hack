package dev.vision.meet.notes

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import dev.vision.meet.Fact
import dev.vision.meet.NotesEngine
import dev.vision.meet.Turn
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The model is staged and SHA-256 checked by tools/notes_models.py before the demo. */
class LocalNotes(
    context: Context,
    root: File,
    private val preferGpu: Boolean = true,
    private val onEvent: (String) -> Unit = {},
) : NotesEngine {
    private val model = File(root, "notes/Qwen3.5-0.8B_mixed48_h1024.litertlm")
    private val cache = context.cacheDir.absolutePath

    override fun available(): Boolean = model.isFile && model.length() == 486_539_264L

    override suspend fun generate(turns: List<Turn>, startedAt: Long): List<Fact> =
        withContext(Dispatchers.Default) {
            if (turns.none { it.text.isNotBlank() }) return@withContext emptyList()
            check(available()) { "Notes model missing or incomplete" }
            val backends = if (preferGpu) listOf(Backend.GPU(), Backend.CPU()) else listOf(Backend.CPU())
            for (backend in backends) {
                ensureActive()
                try {
                    Engine.setNativeMinLogSeverity(LogSeverity.ERROR)
                    val config = EngineConfig(
                        modelPath = model.absolutePath,
                        backend = backend,
                        maxNumTokens = 4096,
                        cacheDir = cache,
                    )
                    // Use one native engine per meeting. Close it before a CPU retry.
                    return@withContext Engine(config).use { engine ->
                        engine.initialize()
                        val settings = ConversationConfig(
                            systemInstruction = Contents.of(NotesPipeline.INSTRUCTION),
                            samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                            thinkingConfig = ThinkingConfig(enableThinking = false),
                            maxOutputToken = 512,
                        )
                        NotesPipeline(onEvent).extract(turns, startedAt) { prompt ->
                            ensureActive()
                            // A fresh conversation keeps the KV cache bounded across batches.
                            engine.createConversation(settings).use { it.sendMessage(prompt).toString() }
                        }
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (format: InvalidNotes) {
                    throw format
                } catch (_: Exception) {
                    // Native exceptions can include private prompt contents. Report only a code.
                } catch (_: LinkageError) {
                    // Some Android GPU drivers cannot load the optional OpenCL library.
                }
                ensureActive()
                if (backend is Backend.GPU) onEvent("GPU_FALLBACK")
            }
            throw IllegalStateException("Offline note generation unavailable")
        }
}
