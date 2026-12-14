package com.example

import android.content.Context
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.agent.AgentActionParser
import com.example.agent.AgentDecision
import com.example.data.local.LocalMindDatabase
import com.example.hardware.DeviceHardwareDetector
import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.InferenceBackendCapability
import com.example.hardware.ThermalCondition
import com.example.huggingface.ModelDownloadWorker
import com.example.inference.InferenceSamplerSettings
import com.example.inference.LiteRtLmInferenceEngine
import com.example.inference.LlamaCppRunner
import com.example.service.LocalInferenceService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AgentAndStabilityTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `main activity launches cleanly and displays home screen`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_screen").assertExists()

        composeRule.onNodeWithTag("nav_models").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("models_screen").assertExists()

        composeRule.onNodeWithTag("nav_characters").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("characters_screen").assertExists()

        composeRule.onNodeWithTag("nav_home").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_screen").assertExists()
    }

    @Test
    fun `lightweight initial hardware snapshot completes without EGL or disk failures`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val detector = DeviceHardwareDetector(context)
        val snapshot = detector.lightweightInitialSnapshot()
        assertTrue(snapshot.cpuCores >= 1)
        assertTrue(snapshot.apiLevel > 0)
        assertTrue(snapshot.supportedBackends.isNotEmpty())

        val fullSnapshot = detector.collectSnapshot()
        assertTrue(fullSnapshot.gpuRenderer.isNotBlank())
        assertTrue(fullSnapshot.gpuVendor.isNotBlank())
    }

    @Test
    fun `room migrations 1 to 2 and 2 to 3 are idempotent when columns already exist`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val callback = object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE `conversations` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `modelRepoId` TEXT NOT NULL,
                        `systemPrompt` TEXT NOT NULL,
                        `characterId` INTEGER DEFAULT NULL,
                        `userPersonaName` TEXT NOT NULL DEFAULT 'User',
                        `createdAtMs` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(callback)
            .build()
        FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
            val db = helper.writableDatabase
            LocalMindDatabase.MIGRATION_1_2.migrate(db)
            LocalMindDatabase.MIGRATION_1_2.migrate(db)
            LocalMindDatabase.MIGRATION_2_3.migrate(db)
            LocalMindDatabase.MIGRATION_2_3.migrate(db)
        }
    }

    @Test
    fun `agent parser handles markdown fences, aliases, final variants, and plain-text fallback`() {
        val fencedTool = """
            ```json
            {"tool_name": "excel_create", "args": {"fileName": "budget.xlsx"}}
            ```
        """.trimIndent()
        val d1 = AgentActionParser.parseAgentAction(fencedTool)
        assertTrue(d1 is AgentDecision.ToolCall)
        d1 as AgentDecision.ToolCall
        assertEquals("excel_create", d1.tool)
        assertEquals("budget.xlsx", d1.arguments["fileName"])

        val multiJson = """Sure, running tool now: {"name": "device_memory", "parameters": {}} done."""
        val d2 = AgentActionParser.parseAgentAction(multiJson)
        assertTrue(d2 is AgentDecision.ToolCall)
        assertEquals("device_memory", (d2 as AgentDecision.ToolCall).tool)

        val toolAsFinal = """{"tool": "final", "summary": "Saved report.pdf"}"""
        val d3 = AgentActionParser.parseAgentAction(toolAsFinal)
        assertTrue(d3 is AgentDecision.FinalAnswer)
        assertEquals("Saved report.pdf", (d3 as AgentDecision.FinalAnswer).text)

        val proseFinal = "All requested calculations finished and saved to workspace/emi.xlsx."
        assertTrue(AgentActionParser.parseAgentAction(proseFinal, allowPlainTextFinal = false) is AgentDecision.Malformed)
        assertTrue(AgentActionParser.parseAgentAction(proseFinal, allowPlainTextFinal = true) is AgentDecision.FinalAnswer)
    }

    @Test
    fun `agent server inference routes tools accurately and blocks gmail in offline mode`() {
        val offlineServers = AgentActionParser.inferRequiredServers(
            prompt = "Create an Excel EMI sheet, write a PDF summary, and send Gmail draft",
            offlineMode = true
        )
        assertTrue("excel_mcp" in offlineServers)
        assertTrue("pdf_mcp" in offlineServers)
        assertFalse("gmail_mcp" in offlineServers)

        val onlineServers = AgentActionParser.inferRequiredServers(
            prompt = "Check my inbox and draft a reply",
            offlineMode = false
        )
        assertTrue("gmail_mcp" in onlineServers)
    }

    @Test
    fun `model file validation rejects missing, lfs pointer, and html files cleanly`() {
        val dir = Files.createTempDirectory("litert_validate_test").toFile()
        try {
            val missing = File(dir, "missing.litertlm")
            assertNotNull(LiteRtLmInferenceEngine.validateModelFileOnDisk(missing))

            val lfsPointer = File(dir, "lfs.litertlm").apply {
                writeText("version https://git-lfs.github.com/spec/v1\noid sha256:abc\nsize 100\n")
            }
            val lfsErr = LiteRtLmInferenceEngine.validateModelFileOnDisk(lfsPointer)
            assertNotNull(lfsErr)
            assertTrue(lfsErr!!.contains("pointer", ignoreCase = true) || lfsErr.contains("incomplete", ignoreCase = true))

            val htmlPage = File(dir, "gated.litertlm").apply {
                writeText("<!DOCTYPE html><html><body>401 Unauthorized</body></html>")
            }
            val htmlErr = LiteRtLmInferenceEngine.validateModelFileOnDisk(htmlPage)
            assertNotNull(htmlErr)

            val randomHeader = File(dir, "corrupt.litertlm").apply {
                outputStream().use { out ->
                    val chunk = ByteArray(64 * 1024) { 0x5A }
                    repeat(18) { out.write(chunk) } // > 1 MB but lacks LITERTLM/GGUF header
                }
            }
            val corruptErr = LiteRtLmInferenceEngine.validateModelFileOnDisk(randomHeader)
            assertNotNull(corruptErr)

            val validModel = File(dir, "valid.litertlm").apply {
                outputStream().use { out ->
                    out.write("LITERTLM".toByteArray(Charsets.US_ASCII))
                    val chunk = ByteArray(64 * 1024) { 0x5A }
                    repeat(18) { out.write(chunk) } // > 1 MB with real LITERTLM magic
                }
            }
            assertNull(LiteRtLmInferenceEngine.validateModelFileOnDisk(validModel))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `llama cpp runner detects gguf magic headers and sibling fallback models`() {
        val dir = Files.createTempDirectory("gguf_fallback_test").toFile()
        try {
            val nonGguf = File(dir, "model.litertlm").apply {
                writeBytes(ByteArray(1024) { 0x11 })
            }
            assertFalse(LlamaCppRunner.hasGgufMagicHeader(nonGguf))
            assertNull(LlamaCppRunner.findFallbackGgufFile(nonGguf))

            val validGguf = File(dir, "model-q4_k_m.gguf").apply {
                outputStream().use { out ->
                    out.write(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte()))
                    val payload = ByteArray(64 * 1024) { 0x22 }
                    repeat(20) { out.write(payload) } // > 1 MB
                }
            }
            assertTrue(LlamaCppRunner.hasGgufMagicHeader(validGguf))
            assertTrue(LlamaCppRunner.isGgufCandidate(validGguf))
            assertEquals(validGguf.absolutePath, LlamaCppRunner.findFallbackGgufFile(nonGguf)?.absolutePath)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `concurrent download workers receive distinct foreground notification ids`() {
        val id1 = ModelDownloadWorker.notificationIdFor("org/model-a__a.litertlm")
        val id2 = ModelDownloadWorker.notificationIdFor("org/model-b__b.gguf")
        assertNotEquals(id1, id2)
    }

    @Test
    fun `local inference service rapid start and stop does not crash on Android 16`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        LocalInferenceService.start(context, "LocalMind AI", "Loading test")
        LocalInferenceService.updateProgress(context, "LocalMind AI", "Step 1")
        LocalInferenceService.stop(context)
    }

    @Test
    fun `llama cpp runner falls back from mmap to no-mmap and lower n_ctx then streams tokens`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = Files.createTempDirectory("gguf_retry_test").toFile()
        try {
            val ggufFile = File(dir, "Qwen3.5-2B-Q4_K_M.gguf").apply {
                outputStream().use { out ->
                    out.write(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte()))
                    out.write(ByteArray(2 * 1024 * 1024) { 0x1A })
                }
            }

            val observedAttempts = mutableListOf<LlamaCppRunner.GgufLoadAttempt>()
            val fakeFactory = object : LlamaCppRunner.LlamaSessionFactory {
                override fun openSession(
                    file: File,
                    fileUri: String,
                    attempt: LlamaCppRunner.GgufLoadAttempt,
                    tokenCallback: (String) -> Unit
                ): LlamaCppRunner.LlamaSession {
                    assertTrue(fileUri.startsWith("file://"))
                    observedAttempts += attempt
                    // Fail mmap=true and n_ctx=4096; succeed at n_ctx=2048, use_mmap=false (PocketPal/LlamaHelper profile)
                    if (attempt.useMmap || attempt.nCtx > 2048) {
                        throw IllegalStateException("Failed to initialize llama context")
                    }
                    return object : LlamaCppRunner.LlamaSession {
                        private var cb: (String) -> Unit = tokenCallback
                        override val contextPtr: Long = 0x123456L
                        override val modelDetails: Map<String, Any> = mapOf("desc" to "qwen35")
                        override fun setTokenCallback(callback: (String) -> Unit) {
                            cb = callback
                        }
                        override fun getFormattedChat(messages: List<Map<String, Any>>, chatTemplate: String): String =
                            "<|im_start|>user\nhi<|im_end|>\n<|im_start|>assistant\n"
                        override fun completion(params: Map<String, Any>): Map<String, Any> {
                            cb("Hello")
                            cb("!")
                            return mapOf("text" to "Hello!")
                        }
                        override fun stopCompletion() = Unit
                        override fun release() = Unit
                    }
                }
            }

            val hardware = fakeHardwareSnapshot()

            val runner = LlamaCppRunner(context, fakeFactory) { emptyList() }
            val loadRes = runner.loadModel(ggufFile, InferenceSamplerSettings(contextLength = 4096), hardware)
            assertTrue("Expected fallback load to succeed: ${loadRes.exceptionOrNull()?.message}", loadRes.isSuccess)
            assertTrue(runner.isLoaded(ggufFile.absolutePath))
            assertEquals(4, observedAttempts.size)
            assertFalse(observedAttempts.last().useMmap)
            assertEquals(2048, observedAttempts.last().nCtx)

            val streamed = StringBuilder()
            runner.streamChat(
                prompt = "hi",
                settings = InferenceSamplerSettings(),
                hardware = hardware,
                isMemoryCritical = { false },
                onDelta = { streamed.append(it) }
            )
            assertEquals("Hello!", streamed.toString())
            runner.unload()
            assertFalse(runner.isLoaded(ggufFile.absolutePath))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `llama cpp runner surfaces native error logs instead of generic null engine message`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = Files.createTempDirectory("gguf_native_err_test").toFile()
        try {
            val ggufFile = File(dir, "Gemma-4-E2B-IQ3_M.gguf").apply {
                outputStream().use { out ->
                    out.write(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte()))
                    out.write(ByteArray(2 * 1024 * 1024) { 0x33 })
                }
            }

            var callCount = 0
            val failingFactory = object : LlamaCppRunner.LlamaSessionFactory {
                override fun openSession(
                    file: File,
                    fileUri: String,
                    attempt: LlamaCppRunner.GgufLoadAttempt,
                    tokenCallback: (String) -> Unit
                ): LlamaCppRunner.LlamaSession {
                    callCount++
                    throw IllegalStateException("Failed to initialize llama context")
                }
            }

            val logSnapshots = ArrayDeque(
                listOf(
                    listOf("D/RNLlama: older line"),
                    listOf(
                        "D/RNLlama: older line",
                        "E/RNLlama: unable to load model: failed to allocate buffer of size 2400 MiB"
                    )
                )
            )

            val hardware = fakeHardwareSnapshot()
            val runner = LlamaCppRunner(context, failingFactory) {
                if (logSnapshots.isNotEmpty()) logSnapshots.removeFirst() else emptyList()
            }
            val loadRes = runner.loadModel(ggufFile, InferenceSamplerSettings(contextLength = 4096), hardware)
            assertTrue(loadRes.isFailure)
            assertTrue(callCount > 1)
            val errMsg = loadRes.exceptionOrNull()?.message.orEmpty()
            assertTrue("Expected native log error in message, got: $errMsg", errMsg.contains("failed to allocate buffer of size 2400 MiB"))
            assertFalse(errMsg.contains("context ID", ignoreCase = true))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `llama cpp runner stops retrying immediately on non-retryable architecture or ABI error`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = Files.createTempDirectory("gguf_non_retry_test").toFile()
        try {
            val ggufFile = File(dir, "bad-arch.gguf").apply {
                outputStream().use { out ->
                    out.write(byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte()))
                    out.write(ByteArray(2 * 1024 * 1024) { 0x44 })
                }
            }
            var callCount = 0
            val failingFactory = object : LlamaCppRunner.LlamaSessionFactory {
                override fun openSession(
                    file: File,
                    fileUri: String,
                    attempt: LlamaCppRunner.GgufLoadAttempt,
                    tokenCallback: (String) -> Unit
                ): LlamaCppRunner.LlamaSession {
                    callCount++
                    throw IllegalStateException("unknown model architecture: 'custom_arch'")
                }
            }
            val runner = LlamaCppRunner(context, failingFactory) { emptyList() }
            val res = runner.loadModel(ggufFile, InferenceSamplerSettings(contextLength = 4096), fakeHardwareSnapshot())
            assertTrue(res.isFailure)
            assertEquals(1, callCount)
            assertTrue(res.exceptionOrNull()?.message.orEmpty().contains("unknown model architecture: 'custom_arch'"))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun fakeHardwareSnapshot(): DeviceHardwareSnapshot {
        val gb = 1024L * 1024L * 1024L
        return DeviceHardwareSnapshot(
            manufacturer = "TestOEM",
            model = "TestPhone",
            deviceName = "TestOEM TestPhone",
            androidVersion = "16",
            apiLevel = 36,
            cpuArchitecture = "arm64-v8a",
            supportedAbis = listOf("arm64-v8a"),
            cpuCores = 8,
            totalPhysicalRamBytes = 8L * gb,
            availablePhysicalRamBytes = 4L * gb,
            appRamUsedBytes = 128L * 1024L * 1024L,
            totalStorageBytes = 64L * gb,
            freeStorageBytes = 20L * gb,
            downloadedModelsStorageBytes = 0L,
            gpuRenderer = "Adreno",
            gpuVendor = "Qualcomm",
            hasVulkanSupport = true,
            vulkanHardwareLevel = 1,
            hasOpenClHint = true,
            supportedBackends = listOf(InferenceBackendCapability.LLAMA_CPP, InferenceBackendCapability.CPU),
            thermalStatus = ThermalCondition.NONE,
            batteryLevelPercent = 90,
            isCharging = true,
            batteryTemperatureC = 31f,
            isLowMemorySystemFlag = false
        )
    }
}
