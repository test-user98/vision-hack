package dev.vision.meet.notes

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.ResponseFormat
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

    override suspend fun generateWithContext(turns: List<Turn>, startedAt: Long) = generate(turns, startedAt)

    override suspend fun generate(turns: List<Turn>, startedAt: Long): List<Fact> =
        runModel(turns, startedAt, summaryOnly = false)

    override suspend fun summarise(turns: List<Turn>, startedAt: Long): List<Fact> =
        runModel(turns, startedAt, summaryOnly = true)

    private suspend fun runModel(turns: List<Turn>, startedAt: Long, summaryOnly: Boolean): List<Fact> =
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
                        var constrained = true
                        fun ask(prompt: String, summary: Boolean, pick: Boolean = false): String {
                            ensureActive()
                            val instruction = if (pick) TopicSelection.INSTRUCTION else
                                if (summary) NotesPipeline.SUMMARY else NotesPipeline.INSTRUCTION
                            val schema = if (pick) TopicSelection.SCHEMA else
                                if (summary) NotesPipeline.SUMMARY_SCHEMA else NotesPipeline.SCHEMA
                            fun decode(format: ResponseFormat?): String {
                                val settings = ConversationConfig(
                                    systemInstruction = Contents.of(instruction),
                                    samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                                    thinkingConfig = ThinkingConfig(enableThinking = false),
                                    enableResponseFormat = format != null,
                                    maxOutputToken = if (pick) 24 else if (summary) 192 else 512,
                                )
                                // Each request has a fresh KV cache. The weights are loaded only once.
                                return engine.createConversation(settings).use {
                                    it.sendMessage(prompt, responseFormat = format).toString()
                                }
                            }
                            if (constrained) {
                                try {
                                    return decode(ResponseFormat.json(schema))
                                } catch (cancel: CancellationException) {
                                    throw cancel
                                } catch (_: Exception) {
                                    // Constraint support can vary by runtime. Keep validating on every path.
                                    constrained = false
                                    onEvent("FORMAT_FALLBACK")
                                    ensureActive()
                                }
                            }
                            return decode(null)
                        }
                        val pipeline = NotesPipeline(onEvent)
                        fun withSummary(facts: List<Fact>): List<Fact> = try {
                            TopicSelection.recover(turns, facts, onEvent) { ask(it, true, pick = true) }
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            onEvent("TOPIC_INVALID")
                            facts
                        }
                        // A saved-transcript request never regenerates tasks or touches the recogniser.
                        if (summaryOnly) return@use withSummary(pipeline.summarise(turns) { ask(it, true) })
                        val candidates = try {
                            pipeline.extract(turns, startedAt, summary = { prompt ->
                                try {
                                    ask(prompt, true)
                                } catch (cancel: CancellationException) {
                                    throw cancel
                                } catch (_: Exception) {
                                    // Losing an optional summary must not discard checked actions.
                                    onEvent("NATIVE_ERROR")
                                    "[]"
                                }
                            }) { prompt -> ask(prompt, false) }
                        } catch (_: InvalidNotes) {
                            emptyList()
                        }
                        val facts = CaptionContext.supplement(turns, candidates)
                        if (facts.size > candidates.size || candidates.indices.any { i ->
                                (candidates[i].owner == null && facts[i].owner != null) ||
                                    (candidates[i].due == null && facts[i].due != null)
                            }) onEvent("EXPLICIT_RECOVERY")
                        for (index in facts.indices) {
                            if (candidates.getOrNull(index)?.review != true && facts[index].review) {
                                onEvent("CLAIM_REVIEW")
                                onEvent("VALIDATION_FAILED")
                            }
                        }
                        withSummary(facts)
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    // Native exceptions can include private prompt contents. Report only a code.
                    onEvent("NATIVE_ERROR")
                } catch (_: LinkageError) {
                    // Some Android GPU drivers cannot load the optional OpenCL library.
                    onEvent("NATIVE_ERROR")
                }
                ensureActive()
                if (backend is Backend.GPU) onEvent("GPU_FALLBACK")
            }
            throw IllegalStateException("Offline note generation unavailable")
        }
}
