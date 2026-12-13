package com.example.inference

import android.content.Context
import com.example.hardware.DeviceHardwareSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.runBlocking
import org.nehuatl.llamacpp.LlamaAndroid
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * On-device GGUF inference runner backed by llama.cpp (via org.nehuatl.llamacpp.LlamaAndroid).
 * Used directly for .gguf models and as a fallback runner when Google LiteRT-LM fails
 * or does not support a downloaded model artifact.
 */
class LlamaCppRunner(
    private val context: Context
) {

    private var llamaAndroid: LlamaAndroid? = null
    @Volatile
    private var activeContextId: Int? = null
    private var loadedFilePath: String? = null
    private var currentSettings: InferenceSamplerSettings = InferenceSamplerSettings()
    private val chatHistory = mutableListOf<Pair<String, String>>()
    private val activeGenerating = AtomicBoolean(false)
    private val tokenSink = AtomicReference<((String) -> Unit)?>(null)
    private var lastThreads: Int = 4

    fun loadModel(
        file: File,
        settings: InferenceSamplerSettings,
        hardware: DeviceHardwareSnapshot
    ): Result<Unit> {
        return try {
            if (!hasGgufMagicHeader(file)) {
                return Result.failure(
                    IllegalStateException("File ${file.name} is not a valid GGUF weights container.")
                )
            }
            unload()
            val threads = (hardware.cpuCores / 2).coerceIn(2, 6)
            lastThreads = threads
            val ctxLen = settings.contextLength.coerceIn(512, 4096)

            val androidBridge = LlamaAndroid(context.contentResolver)
            val startResult = androidBridge.startEngine(
                params = mapOf(
                    "model" to file.absolutePath,
                    "use_mmap" to true,
                    "use_mlock" to false,
                    "n_ctx" to ctxLen,
                    "embedding" to false,
                    "n_batch" to 256,
                    "n_threads" to threads,
                    "n_gpu_layers" to 0,
                    "vocab_only" to false
                )
            ) { token ->
                tokenSink.get()?.invoke(token)
            }

            val errMsg = startResult?.get("error") as? String
            if (!errMsg.isNullOrBlank()) {
                return Result.failure(IllegalStateException("llama.cpp engine error: $errMsg"))
            }
            val ctxId = (startResult?.get("contextId") as? Number)?.toInt()
                ?: return Result.failure(
                    IllegalStateException("llama.cpp did not return a valid context ID for ${file.name}.")
                )

            llamaAndroid = androidBridge
            activeContextId = ctxId
            loadedFilePath = file.absolutePath
            currentSettings = settings
            chatHistory.clear()
            Result.success(Unit)
        } catch (t: Throwable) {
            unload()
            Result.failure(
                IllegalStateException("llama.cpp load failed: ${t.message ?: t::class.java.simpleName}", t)
            )
        }
    }

    fun isLoaded(filePath: String): Boolean = loadedFilePath == filePath && activeContextId != null

    fun resetConversation(settings: InferenceSamplerSettings) {
        currentSettings = settings
        chatHistory.clear()
    }

    fun applySamplerSettings(settings: InferenceSamplerSettings, hardware: DeviceHardwareSnapshot) {
        currentSettings = settings
        lastThreads = (hardware.cpuCores / 2).coerceIn(2, 6)
    }

    fun streamChat(
        prompt: String,
        settings: InferenceSamplerSettings,
        hardware: DeviceHardwareSnapshot,
        isMemoryCritical: () -> Boolean,
        onDelta: (String) -> Unit
    ) {
        val bridge = llamaAndroid
        val ctxId = activeContextId
        if (bridge == null || ctxId == null || loadedFilePath == null) {
            throw IllegalStateException("No llama.cpp GGUF model is loaded.")
        }
        applySamplerSettings(settings, hardware)

        val formattedPrompt = formatPrompt(bridge, ctxId, settings.systemPrompt, chatHistory, prompt)
        val responseBuilder = StringBuilder()
        val memoryAborted = AtomicBoolean(false)
        activeGenerating.set(true)

        tokenSink.set { token ->
            if (isMemoryCritical()) {
                memoryAborted.set(true)
                cancelGeneration()
                return@set
            }
            if (token.isNotEmpty()) {
                responseBuilder.append(token)
                onDelta(token)
            }
        }

        try {
            val result = bridge.launchCompletion(
                ctxId,
                mapOf(
                    "prompt" to formattedPrompt,
                    "temperature" to settings.temperature.coerceIn(0.0, 2.0),
                    "top_p" to settings.topP.coerceIn(0.05, 1.0),
                    "top_k" to settings.topK.coerceIn(1, 100),
                    "n_predict" to 1024,
                    "n_threads" to lastThreads,
                    "penalty_repeat" to 1.1,
                    "emit_partial_completion" to true,
                    "stop" to listOf("<|im_end|>", "<end_of_turn>", "<|eot_id|>", "</s>")
                )
            )
            if (memoryAborted.get()) {
                throw IllegalStateException("Memory pressure reached critical threshold; generation halted safely.")
            }
            val resultErr = result?.get("error") as? String
            if (!resultErr.isNullOrBlank()) {
                throw IllegalStateException(resultErr)
            }
            if (responseBuilder.isEmpty()) {
                val fallbackText = (result?.get("text") as? String).orEmpty()
                if (fallbackText.isNotEmpty()) {
                    responseBuilder.append(fallbackText)
                    onDelta(fallbackText)
                }
            }
            val finalReply = responseBuilder.toString().trim()
            if (finalReply.isNotEmpty()) {
                chatHistory.add(prompt to finalReply)
                while (chatHistory.size > 8) {
                    chatHistory.removeAt(0)
                }
            }
        } catch (ce: CancellationException) {
            cancelGeneration()
            throw ce
        } finally {
            tokenSink.set(null)
            activeGenerating.set(false)
        }
    }

    fun generateBlocking(
        prompt: String,
        systemInstruction: String,
        temperature: Double,
        topP: Double,
        topK: Int,
        hardware: DeviceHardwareSnapshot,
        isMemoryCritical: () -> Boolean
    ): Result<String> {
        val bridge = llamaAndroid
        val ctxId = activeContextId
        if (bridge == null || ctxId == null || loadedFilePath == null) {
            return Result.failure(IllegalStateException("No llama.cpp model loaded."))
        }
        lastThreads = (hardware.cpuCores / 2).coerceIn(2, 6)
        val formattedPrompt = formatPrompt(bridge, ctxId, systemInstruction, emptyList(), prompt)
        val sb = StringBuilder()
        val memoryAborted = AtomicBoolean(false)
        activeGenerating.set(true)

        tokenSink.set { token ->
            if (isMemoryCritical()) {
                memoryAborted.set(true)
                cancelGeneration()
                return@set
            }
            if (token.isNotEmpty()) {
                sb.append(token)
            }
        }

        return try {
            val result = bridge.launchCompletion(
                ctxId,
                mapOf(
                    "prompt" to formattedPrompt,
                    "temperature" to temperature.coerceIn(0.0, 2.0),
                    "top_p" to topP.coerceIn(0.05, 1.0),
                    "top_k" to topK.coerceIn(1, 100),
                    "n_predict" to 1024,
                    "n_threads" to lastThreads,
                    "penalty_repeat" to 1.1,
                    "emit_partial_completion" to true,
                    "stop" to listOf("<|im_end|>", "<end_of_turn>", "<|eot_id|>", "</s>")
                )
            )
            if (memoryAborted.get()) {
                return Result.failure(IllegalStateException("Memory pressure critical during agent step."))
            }
            val resultErr = result?.get("error") as? String
            if (!resultErr.isNullOrBlank()) {
                return Result.failure(IllegalStateException(resultErr))
            }
            val finalOutput = if (sb.isNotEmpty()) sb.toString() else (result?.get("text") as? String).orEmpty()
            Result.success(finalOutput)
        } catch (ce: CancellationException) {
            cancelGeneration()
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            tokenSink.set(null)
            activeGenerating.set(false)
        }
    }

    fun cancelGeneration() {
        val bridge = llamaAndroid ?: return
        val ctxId = activeContextId ?: return
        if (activeGenerating.get()) {
            runCatching {
                runBlocking {
                    bridge.stopCompletion(ctxId)
                }
            }
        }
    }

    fun unload() {
        activeGenerating.set(false)
        tokenSink.set(null)
        val bridge = llamaAndroid
        val ctxId = activeContextId
        if (bridge != null && ctxId != null) {
            runCatching {
                runBlocking { bridge.stopCompletion(ctxId) }
            }
            runCatching { bridge.releaseContext(ctxId) }
        }
        activeContextId = null
        llamaAndroid = null
        loadedFilePath = null
        chatHistory.clear()
    }

    private fun formatPrompt(
        bridge: LlamaAndroid,
        ctxId: Int,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userPrompt: String
    ): String {
        val messages = buildList<Map<String, Any>> {
            if (systemPrompt.isNotBlank()) {
                add(mapOf("role" to "system", "content" to systemPrompt))
            }
            history.takeLast(6).forEach { (u, a) ->
                add(mapOf("role" to "user", "content" to u.take(600)))
                add(mapOf("role" to "assistant", "content" to a.take(800)))
            }
            add(mapOf("role" to "user", "content" to userPrompt))
        }
        val templated = runCatching {
            runBlocking { bridge.getFormattedChat(ctxId, messages, "").firstOrNull() }
        }.getOrNull()
        if (!templated.isNullOrBlank()) {
            return templated
        }
        return buildString {
            if (systemPrompt.isNotBlank()) {
                append("<|im_start|>system\n").append(systemPrompt).append("<|im_end|>\n")
            }
            history.takeLast(6).forEach { (u, a) ->
                append("<|im_start|>user\n").append(u.take(600)).append("<|im_end|>\n")
                append("<|im_start|>assistant\n").append(a.take(800)).append("<|im_end|>\n")
            }
            append("<|im_start|>user\n").append(userPrompt).append("<|im_end|>\n")
            append("<|im_start|>assistant\n")
        }
    }

    companion object {
        fun isGgufCandidate(file: File): Boolean {
            return file.extension.equals("gguf", ignoreCase = true) || hasGgufMagicHeader(file)
        }

        fun hasGgufMagicHeader(file: File): Boolean {
            if (!file.exists() || !file.isFile || file.length() < 4L) return false
            return runCatching {
                file.inputStream().use { input ->
                    val hdr = ByteArray(4)
                    val read = input.read(hdr)
                    read == 4 &&
                        hdr[0] == 'G'.code.toByte() &&
                        hdr[1] == 'G'.code.toByte() &&
                        hdr[2] == 'U'.code.toByte() &&
                        hdr[3] == 'F'.code.toByte()
                }
            }.getOrDefault(false)
        }

        fun findFallbackGgufFile(primaryFile: File): File? {
            if (hasGgufMagicHeader(primaryFile)) return primaryFile
            val parent = primaryFile.parentFile ?: return null
            return parent.listFiles()
                ?.firstOrNull { candidate ->
                    candidate.isFile &&
                        candidate.extension.equals("gguf", ignoreCase = true) &&
                        candidate.length() >= 1024L * 1024L &&
                        hasGgufMagicHeader(candidate)
                }
        }
    }
}
