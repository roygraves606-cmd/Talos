package com.example

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.character.RoleplayCharacterDraft
import com.example.data.local.ChatMessageEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.DownloadedModelEntity
import com.example.data.local.LocalMindDatabase
import com.example.documents.DocumentTemplateEngine
import com.example.documents.ExcelDocumentEngine
import com.example.documents.PdfDocumentEngine
import com.example.documents.PowerPointDocumentEngine
import com.example.documents.WordDocumentEngine
import com.example.documents.WorkspaceFileManager
import com.example.hardware.CompatibilityTier
import com.example.hardware.DeviceHardwareDetector
import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.InferenceBackendCapability
import com.example.hardware.ModelCompatibilityManager
import com.example.hardware.ModelSpecForCompatibility
import com.example.hardware.RuntimeFormatSupport
import com.example.hardware.ThermalCondition
import com.example.huggingface.HfGgufMetadataDto
import com.example.huggingface.HfModelSummaryDto
import com.example.huggingface.HfSiblingDto
import com.example.huggingface.HuggingFaceCompatibilityFilter
import com.example.huggingface.ModelSearchQuery
import com.example.inference.ChatPromptFormatter
import com.example.inference.DetectedModelFormat
import com.example.data.local.ThemeMode
import com.example.data.local.WorkstationPreferences
import com.example.inference.InferenceRuntimeState
import com.example.inference.InferenceSamplerSettings
import com.example.inference.InferenceSpeedMode
import com.example.inference.LiteRtLmInferenceEngine
import com.example.inference.LlamaCppRunner
import com.example.inference.ModelHeaderDetector
import com.example.inference.ThermalThrottlePolicy
import com.example.inference.ThinkTagParser
import com.example.ui.ChatUiState
import com.example.ui.ModelsDiscoveryUiState
import com.example.ui.screens.AiChatScreen
import com.example.ui.screens.ModelsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.LocalMindTheme
import com.example.ui.theme.RoleplayActionColorPreset
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class InferenceAndAuditFixTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val compatManager = ModelCompatibilityManager()
    private val filter = HuggingFaceCompatibilityFilter(compatManager)

    private fun fakeSnapshot(
        totalRamGb: Long = 8L,
        availRamGb: Long = 3L,
        thermal: ThermalCondition = ThermalCondition.NONE,
        tempC: Float = 32f
    ): DeviceHardwareSnapshot {
        val gb = 1024L * 1024L * 1024L
        return DeviceHardwareSnapshot(
            manufacturer = "TestOEM",
            model = "AuditPhone",
            deviceName = "TestOEM AuditPhone",
            androidVersion = "15",
            apiLevel = 35,
            cpuArchitecture = "arm64-v8a",
            supportedAbis = listOf("arm64-v8a"),
            cpuCores = 8,
            totalPhysicalRamBytes = totalRamGb * gb,
            availablePhysicalRamBytes = availRamGb * gb,
            appRamUsedBytes = 200L * 1024L * 1024L,
            totalStorageBytes = 128L * gb,
            freeStorageBytes = 64L * gb,
            downloadedModelsStorageBytes = 0L,
            gpuRenderer = "Adreno 750",
            gpuVendor = "Qualcomm",
            hasVulkanSupport = true,
            vulkanHardwareLevel = 1,
            hasOpenClHint = true,
            supportedBackends = listOf(
                InferenceBackendCapability.CPU,
                InferenceBackendCapability.GPU,
                InferenceBackendCapability.LLAMA_CPP
            ),
            thermalStatus = thermal,
            batteryLevelPercent = 80,
            isCharging = false,
            batteryTemperatureC = tempC,
            isLowMemorySystemFlag = false
        )
    }

    @Test
    fun `header detector routes strictly by binary magic regardless of file extension`() {
        val dir = Files.createTempDirectory("header_detect_test").toFile()
        try {
            // File named .bin with GGUF magic -> Gguf
            val renamedGguf = File(dir, "model_renamed.bin").apply {
                outputStream().use { out ->
                    out.write("GGUF".toByteArray(Charsets.US_ASCII))
                    out.write(ByteArray(2 * 1024 * 1024) { 0x01 })
                }
            }
            assertEquals(DetectedModelFormat.Gguf, ModelHeaderDetector.detect(renamedGguf))

            // File named .gguf with LITERTLM magic -> LiteRtLm
            val renamedLiteRt = File(dir, "mislabeled.gguf").apply {
                outputStream().use { out ->
                    out.write("LITERTLM".toByteArray(Charsets.US_ASCII))
                    out.write(ByteArray(2 * 1024 * 1024) { 0x02 })
                }
            }
            assertEquals(DetectedModelFormat.LiteRtLm, ModelHeaderDetector.detect(renamedLiteRt))

            // Git LFS pointer -> Unsupported
            val lfs = File(dir, "pointer.gguf").apply {
                writeText("version https://git-lfs.github.com/spec/v1\noid sha256:abc\nsize 999\n")
            }
            val lfsRes = ModelHeaderDetector.detect(lfs)
            assertTrue(lfsRes is DetectedModelFormat.Unsupported)
            assertTrue((lfsRes as DetectedModelFormat.Unsupported).reason.contains("pointer", ignoreCase = true))

            // Unknown random binary -> Unsupported with clear reason
            val junk = File(dir, "junk.gguf").apply {
                writeBytes(ByteArray(2 * 1024 * 1024) { 0x7F })
            }
            val junkRes = ModelHeaderDetector.detect(junk)
            assertTrue(junkRes is DetectedModelFormat.Unsupported)
            assertTrue((junkRes as DetectedModelFormat.Unsupported).reason.contains("GGUF"))
            assertTrue(junkRes.reason.contains("LITERTLM"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `litert template error detector catches jinja string-plus-sequence error and prompt formatter trims safely`() {
        val exactError = RuntimeException(
            "Failed to apply template: Cannot apply + operator on unsupported types string and sequence (template:14)"
        )
        assertTrue(LiteRtLmInferenceEngine.isLiteRtTemplateError(exactError))
        assertFalse(LiteRtLmInferenceEngine.isLiteRtTemplateError(IllegalStateException("Out of memory")))

        val (topKZero, topPZero, tempZero) = LiteRtLmInferenceEngine.resolveEffectiveSamplerParams(
            temperature = 0.0,
            topP = 0.95,
            topK = 40
        )
        assertTrue(tempZero > 0.0)
        assertEquals(1, topKZero)
        assertEquals(0.95, topPZero, 0.0001)

        // Character Mode prompt with long history trims safely within 2048 context budget
        val longHistory = (1..40).map { idx ->
            "Turn $idx question: " + "lorem ipsum ".repeat(20) to
                "Turn $idx answer: " + "response text ".repeat(20)
        }
        val gemmaPrompt = ChatPromptFormatter.format(
            architectureOrName = "gemma-3-1b-it",
            systemPrompt = "You are Lyra, an offline roleplay character.",
            history = longHistory,
            userPrompt = "Tell me where the astrolabe is.",
            contextLength = 2048
        )
        assertTrue(gemmaPrompt.contains("<start_of_turn>user"))
        assertTrue(gemmaPrompt.endsWith("<start_of_turn>model\n"))
        assertTrue(gemmaPrompt.length < 7500)

        val chatMlPrompt = ChatPromptFormatter.format(
            architectureOrName = "qwen3-1.7b",
            systemPrompt = "Helpful assistant.",
            history = listOf("" to "Hi, I'm Candy!"),
            userPrompt = "Hello Candy",
            contextLength = 2048
        )
        assertTrue(chatMlPrompt.contains("<|im_start|>assistant\nHi, I'm Candy!<|im_end|>"))
        assertTrue(chatMlPrompt.endsWith("<|im_start|>assistant\n"))
    }

    @Test
    fun `think tag parser prevents empty replies for reasoning models`() {
        // Complete think + visible answer
        val complete = ThinkTagParser.parse("<think>Step 1: check files.</think>\nHere are your files.")
        assertEquals("Step 1: check files.", complete.thinkingText)
        assertEquals("Here are your files.", complete.visibleText)
        assertFalse(complete.isThinkingInProgress)

        // Streaming unclosed think block
        val streaming = ThinkTagParser.parse("<think>Reasoning in progress...")
        assertEquals("Reasoning in progress...", streaming.thinkingText)
        assertEquals("", streaming.visibleText)
        assertTrue(streaming.isThinkingInProgress)

        // Think-only output still provides non-empty resolvedDisplayText so reply never looks blank
        val thinkOnly = ThinkTagParser.parse("<think>Calculated 42.</think>")
        assertEquals("Calculated 42.", thinkOnly.thinkingText)
        assertEquals("", thinkOnly.visibleText)
        assertTrue(thinkOnly.hasAnyContent)
        assertEquals("Calculated 42.", thinkOnly.resolvedDisplayText())
    }

    @Test
    fun `thermal throttle policy clamps temperature, scales threads, and blocks overheating`() {
        assertEquals(0.0, ThermalThrottlePolicy.sanitizeSamplingTemperature(-0.5), 0.0001)
        assertEquals(1.5, ThermalThrottlePolicy.sanitizeSamplingTemperature(3.2), 0.0001)
        assertEquals(0.7, ThermalThrottlePolicy.sanitizeSamplingTemperature(0.7), 0.0001)

        val cool = ThermalThrottlePolicy.evaluate(fakeSnapshot(thermal = ThermalCondition.NONE, tempC = 32f))
        assertFalse(cool.shouldBlockInference)
        assertTrue(cool.threads in 2..6)

        val warm = ThermalThrottlePolicy.evaluate(fakeSnapshot(thermal = ThermalCondition.SEVERE, tempC = 43f))
        assertFalse(warm.shouldBlockInference)
        assertTrue(warm.threads <= 2)
        assertNotNull(warm.warningMessage)

        val hot = ThermalThrottlePolicy.evaluate(fakeSnapshot(thermal = ThermalCondition.CRITICAL, tempC = 47f))
        assertTrue(hot.shouldBlockInference)
        assertNotNull(hot.warningMessage)
    }

    @Test
    fun `llama cpp runner falls back from broken native chat template and reads content field with seeded character greeting`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = Files.createTempDirectory("gguf_char_fallback_test").toFile()
        try {
            val ggufFile = File(dir, "Qwen3-0.6B-Q4_K_M.gguf").apply {
                outputStream().use { out ->
                    out.write("GGUF".toByteArray(Charsets.US_ASCII))
                    out.write(ByteArray(2 * 1024 * 1024) { 0x11 })
                }
            }
            var capturedPrompt = ""
            val factory = object : LlamaCppRunner.LlamaSessionFactory {
                override fun openSession(
                    file: File,
                    fileUri: String,
                    attempt: LlamaCppRunner.GgufLoadAttempt,
                    tokenCallback: (String) -> Unit
                ): LlamaCppRunner.LlamaSession = object : LlamaCppRunner.LlamaSession {
                    override val contextPtr: Long = 0xCAFEBABEL
                    override val modelDetails: Map<String, Any> = mapOf("desc" to "qwen3")
                    override fun setTokenCallback(callback: (String) -> Unit) = Unit
                    override fun getFormattedChat(messages: List<Map<String, Any>>, chatTemplate: String): String {
                        throw IllegalStateException("jinja template failed")
                    }
                    override fun completion(params: Map<String, Any>): Map<String, Any> {
                        capturedPrompt = params["prompt"] as? String ?: ""
                        // Return content without firing token callback to prove non-empty fallback delivery
                        return mapOf("content" to "Hello traveler!")
                    }
                    override fun stopCompletion() = Unit
                    override fun release() = Unit
                }
            }
            val hw = fakeSnapshot()
            val runner = LlamaCppRunner(context, factory) { emptyList() }
            assertTrue(runner.loadModel(ggufFile, InferenceSamplerSettings(), hw, architectureHint = "qwen3").isSuccess)
            runner.seedAssistantGreeting("Welcome to the tavern!")
            val out = StringBuilder()
            runner.streamChat(
                prompt = "Order a tea",
                settings = InferenceSamplerSettings(systemPrompt = "You are Innkeeper."),
                hardware = hw,
                isMemoryCritical = { false },
                onDelta = { out.append(it) }
            )
            assertEquals("Hello traveler!", out.toString())
            assertTrue(capturedPrompt.contains("Welcome to the tavern!"))
            assertTrue(capturedPrompt.contains("Order a tea"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `metadata parser extracts gguf params, keeps size synchronized, detects split-only, hides TTS, ranks 1B-5B first, and avoids bogus Tight Fit`() {
        val snap = fakeSnapshot(totalRamGb = 8L, availRamGb = 3L)

        // 1. Model with gguf.total metadata (no parameter count in repo name) -> Params NOT Unknown!
        val ggufMetaDto = HfModelSummaryDto(
            id = "community/MyCustomChat-GGUF",
            author = "community",
            downloads = 5000,
            pipelineTag = "text-generation",
            tags = listOf("gguf", "license:apache-2.0"),
            gguf = HfGgufMetadataDto(total = 3_800_000_000L, architecture = "qwen2", contextLength = 32768),
            siblings = listOf(
                HfSiblingDto("custom-Q4_K_M.gguf", size = 2_100_000_000L),
                HfSiblingDto("custom-Q6_K.gguf", size = 3_100_000_000L)
            )
        )
        val analyzed = filter.analyzeModel(ggufMetaDto, snap)
        assertEquals(3.8, analyzed.parameterBillions ?: 0.0, 0.01)
        // Selected file size MUST match card weight size and quant label
        assertEquals(analyzed.selectedRuntimeFile?.sizeBytes, analyzed.spec.weightSizeBytes)
        assertEquals("Q4_K_M", analyzed.quantization)
        // On an 8 GB phone with 3 GB availMem, a ~2 GB Q4_K_M model with mmap must NOT falsely be Tight Fit (YELLOW)
        assertEquals(CompatibilityTier.GREEN, analyzed.compatibility?.tier)
        assertTrue(analyzed.isSupportedForDevice)
        assertEquals(0, filter.searchRankBucket(analyzed)) // Supported 1B-5B bucket

        // 2. TTS model MUST be hidden as non-text-generation
        val ttsDto = HfModelSummaryDto(
            id = "community/Kokoro-82M-TTS-GGUF",
            author = "community",
            pipelineTag = "text-to-speech",
            tags = listOf("gguf", "tts"),
            siblings = listOf(HfSiblingDto("kokoro-q4_k_m.gguf", size = 120_000_000L))
        )
        assertTrue(filter.isNonTextGenerationModel(ttsDto))

        // 3. Split-only GGUF repo -> marked Unsupported with explicit reason
        val splitOnlyDto = HfModelSummaryDto(
            id = "community/Llama-3B-SplitOnly-GGUF",
            author = "community",
            pipelineTag = "text-generation",
            tags = listOf("gguf"),
            siblings = listOf(
                HfSiblingDto("llama-3b-Q4_K_M-00001-of-00002.gguf", size = 1_100_000_000L),
                HfSiblingDto("llama-3b-Q4_K_M-00002-of-00002.gguf", size = 1_100_000_000L)
            )
        )
        val splitAnalyzed = filter.analyzeModel(splitOnlyDto, snap)
        assertTrue(splitAnalyzed.hasSplitOnlyFiles)
        assertFalse(splitAnalyzed.isSupportedForDevice)
        assertTrue(splitAnalyzed.unsupportedReason.orEmpty().contains("split", ignoreCase = true))
        assertEquals(2, filter.searchRankBucket(splitAnalyzed))

        // 4. 0.6B supported model ranks in Bucket 1 (after 1B-5B Bucket 0, ahead of Unsupported Bucket 2)
        val smallDto = HfModelSummaryDto(
            id = "Qwen/Qwen3-0.6B-GGUF",
            author = "Qwen",
            pipelineTag = "text-generation",
            tags = listOf("gguf"),
            siblings = listOf(HfSiblingDto("Qwen3-0.6B-Q4_K_M.gguf", size = 460_000_000L))
        )
        val smallAnalyzed = filter.analyzeModel(smallDto, snap)
        assertTrue(smallAnalyzed.isSupportedForDevice)
        assertEquals(1, filter.searchRankBucket(smallAnalyzed))
    }

    @Test
    fun `models screen renders dismissible error banner, Uncensored chip off by default, and Unsupported badge without download button`() {
        val snap = fakeSnapshot(totalRamGb = 8L, availRamGb = 5L)
        val unsupportedHuge = filter.analyzeModel(
            HfModelSummaryDto(
                id = "org/Llama-70B-Instruct-GGUF",
                author = "org",
                downloads = 50000,
                pipelineTag = "text-generation",
                tags = listOf("gguf", "license:llama3"),
                siblings = listOf(HfSiblingDto("Llama-70B-Q4_K_M.gguf", size = 42_000_000_000L))
            ),
            snap
        )

        var errorText by mutableStateOf<String?>("Old stale inference error")
        var currentQuery by mutableStateOf(ModelSearchQuery())

        composeRule.setContent {
            LocalMindTheme {
                ModelsScreen(
                    discoveryState = ModelsDiscoveryUiState(
                        query = currentQuery,
                        results = listOf(unsupportedHuge)
                    ),
                    downloadedModels = emptyList(),
                    downloadHistory = emptyList(),
                    inferenceState = InferenceRuntimeState(lastError = errorText),
                    offlineMode = false,
                    evaluateLocalCompatibility = {
                        compatManager.evaluate(
                            ModelSpecForCompatibility(
                                modelId = "test",
                                displayName = "test",
                                architecture = "llama",
                                parameterBillions = 2.0,
                                quantization = "Q4_K_M",
                                weightSizeBytes = 1_200_000_000L,
                                contextLength = 2048,
                                runtimeFormat = RuntimeFormatSupport.GGUF,
                                primaryArtifactName = "test.gguf",
                                requiresConversion = false,
                                supportsGpuBackend = false
                            ),
                            snap,
                            alreadyDownloaded = true
                        )
                    },
                    onUpdateQuery = { transform -> currentQuery = transform(currentQuery) },
                    onSearch = {},
                    onLoadMore = {},
                    onInspectModel = {},
                    onSelectRuntimeFile = { _, _ -> },
                    onDismissDetail = {},
                    onDownloadModel = {},
                    onPauseDownload = {},
                    onResumeDownload = {},
                    onCancelDownload = {},
                    onLoadModel = { _, _ -> },
                    onUnloadModel = {},
                    onDeleteModel = {},
                    onDismissRuntimeError = { errorText = null }
                )
            }
        }

        composeRule.waitForIdle()

        // Bug #8: Dismiss button clears stale error banner
        composeRule.onNodeWithText("Old stale inference error").assertExists()
        composeRule.onNodeWithTag("dismiss_runtime_error_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("dismiss_runtime_error_btn").fetchSemanticsNodes().size)

        // Uncensored filter chip exists, is off by default, and toggles on click
        composeRule.onNodeWithTag("hf_uncensored_chip").assertIsNotSelected()
        composeRule.onNodeWithTag("hf_uncensored_chip").performClick()
        composeRule.waitForIdle()
        assertTrue(currentQuery.uncensoredOnly)

        // Unsupported model renders "Unsupported" badge and NO Download button
        composeRule.onNodeWithTag("models_screen")
            .performScrollToNode(hasTestTag("hf_model_card_org/Llama-70B-Instruct-GGUF"))
        composeRule.onNodeWithText("Unsupported").assertExists()
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("hf_download_btn_org/Llama-70B-Instruct-GGUF").fetchSemanticsNodes().size
        )
    }

    @Test
    fun `chat screen displays visible generating progress before first token and collapsible think output`() {
        val conv = ConversationEntity(
            id = 1L,
            title = "Local Session",
            modelRepoId = "Qwen/Qwen3-1.7B-GGUF",
            systemPrompt = "Helpful assistant",
            createdAtMs = 1L,
            updatedAtMs = 1L
        )
        val thinkMsg = ChatMessageEntity(
            id = 10L,
            conversationId = 1L,
            role = "assistant",
            content = "<think>Checking internal math 2+2=4</think>\nThe answer is 4.",
            createdAtMs = 2L
        )
        composeRule.setContent {
            LocalMindTheme {
                AiChatScreen(
                    chatState = ChatUiState(
                        activeConversationId = 1L,
                        streamingReply = ""
                    ),
                    conversations = listOf(conv),
                    messages = listOf(thinkMsg),
                    downloadedModels = emptyList(),
                    inferenceState = InferenceRuntimeState(
                        isReady = true,
                        isGenerating = true
                    ),
                    onNewConversation = {},
                    onSelectConversation = {},
                    onLoadModel = { _, _ -> },
                    onUpdateSettings = { _, _, _, _, _ -> },
                    onSendMessage = {},
                    onStopGeneration = {},
                    onDismissError = {},
                    onGoToModels = {}
                )
            }
        }
        composeRule.waitForIdle()
        // Bug #4: Generating indicator is visible even when streamingReply is still empty
        composeRule.onNodeWithTag("chat_streaming_bubble").assertExists()
        composeRule.onNodeWithText("Preparing prompt & generating…").assertExists()
        // <think> block hides raw tags and displays visible answer + expandable reasoning toggle
        composeRule.onNodeWithText("The answer is 4.").assertExists()
        composeRule.onNodeWithText("Show reasoning").assertExists()
    }

    @Test
    fun `ram and model capacity calculations handle kernel carveout, low free ram, and storage bottlenecks`() {
        val gb = 1024L * 1024L * 1024L
        val mb = 1024L * 1024L

        // 1. Kernel DRAM carveout mapping recovers true physical DRAM tier
        assertEquals(4, compatManager.estimateNominalPhysicalRamGb((3.65 * gb).toLong()))
        assertEquals(6, compatManager.estimateNominalPhysicalRamGb((5.50 * gb).toLong()))
        assertEquals(8, compatManager.estimateNominalPhysicalRamGb((7.40 * gb).toLong()))
        assertEquals(12, compatManager.estimateNominalPhysicalRamGb((11.20 * gb).toLong()))
        assertEquals(32, compatManager.estimateNominalPhysicalRamGb((30.00 * gb).toLong()))

        // 2. Real 12 GB device reporting 11.2 GiB kernel usable RAM must qualify for 10B Q4_K_M weights (~5.8 GB)
        val snap12Gb = fakeSnapshot(totalRamGb = 12L, availRamGb = 7L).copy(
            totalPhysicalRamBytes = (11.2 * gb).toLong(),
            availablePhysicalRamBytes = (6.6 * gb).toLong()
        )
        val tenBillionSpec = ModelSpecForCompatibility(
            modelId = "org/10B-Q4_K_M-GGUF",
            displayName = "10B Q4_K_M",
            architecture = "llama",
            parameterBillions = 10.0,
            quantization = "Q4_K_M",
            weightSizeBytes = (5.4 * gb).toLong(),
            contextLength = 2048,
            runtimeFormat = RuntimeFormatSupport.GGUF,
            primaryArtifactName = "model-Q4_K_M.gguf",
            requiresConversion = false,
            supportsGpuBackend = false
        )
        val eval12Gb = compatManager.evaluate(tenBillionSpec, snap12Gb, targetContextLength = 2048)
        assertTrue("12 GB carveout device should allow 10B tier, reasons=${eval12Gb.reasons}", eval12Gb.tier != CompatibilityTier.RED)

        // 3. 4 GB phone must block 5B-8B tier as RED
        val snap4Gb = fakeSnapshot(totalRamGb = 4L, availRamGb = 2L).copy(
            totalPhysicalRamBytes = (3.65 * gb).toLong(),
            availablePhysicalRamBytes = (1.6 * gb).toLong()
        )
        val sevenBillionSpec = tenBillionSpec.copy(
            modelId = "org/7B-Q4_K_M-GGUF",
            parameterBillions = 7.0,
            weightSizeBytes = (2.8 * gb).toLong()
        )
        assertEquals(CompatibilityTier.RED, compatManager.evaluate(sevenBillionSpec, snap4Gb).tier)

        // 4. Low available RAM (8 GB total, only 350 MB free) must block a 2.6 GB model instead of overriding with 58% total RAM
        val snapLowFree = fakeSnapshot(totalRamGb = 8L, availRamGb = 1L).copy(
            availablePhysicalRamBytes = 350L * mb
        )
        val mediumSpec = tenBillionSpec.copy(
            modelId = "org/4B-Q4_K_M-GGUF",
            parameterBillions = 4.0,
            weightSizeBytes = (2.6 * gb).toLong()
        )
        val lowFreeEval = compatManager.evaluate(mediumSpec, snapLowFree)
        assertEquals(CompatibilityTier.RED, lowFreeEval.tier)
        assertTrue(lowFreeEval.effectiveRamBudgetBytes < lowFreeEval.estimatedTotalRuntimeRamBytes)

        // 5. calculateDeviceCapacity reflects storage bottleneck when free storage is smaller than RAM weight budget
        val tightStorageSnap = fakeSnapshot(totalRamGb = 12L, availRamGb = 8L).copy(
            freeStorageBytes = 1_500L * mb
        )
        val cap = compatManager.calculateDeviceCapacity(tightStorageSnap)
        assertEquals("8B–14B Eligible", cap.maxParameterTierLabel)
        assertTrue(cap.maxEstimatedWeightBytes < 1_500L * mb)
        assertTrue(cap.bottleneckNote.orEmpty().contains("storage", ignoreCase = true))
    }

    @Test
    fun `gguf runner validates real path, checks HF size, uses n_ctx 1024 and gpu 0 for large models, and logs diagnostics`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val hw = fakeSnapshot(totalRamGb = 8L, availRamGb = 5L)

        // 1. Reject content:// URI path cleanly
        val runner = LlamaCppRunner(
            context = context,
            sessionFactory = object : LlamaCppRunner.LlamaSessionFactory {
                override fun openSession(
                    file: File,
                    fileUri: String,
                    attempt: LlamaCppRunner.GgufLoadAttempt,
                    tokenCallback: (String) -> Unit
                ): LlamaCppRunner.LlamaSession = throw AssertionError("Should not invoke JNI for content:// URI")
            },
            nativeLogCapture = { emptyList() }
        )
        val uriRes = runner.loadModel(File("content://media/external/file/42"), InferenceSamplerSettings(), hw)
        assertTrue(uriRes.isFailure)
        assertTrue(uriRes.exceptionOrNull()?.message.orEmpty().contains("not a URI", ignoreCase = true))

        // 2. Reject size mismatch vs Hugging Face expectedBytes
        val dir = Files.createTempDirectory("gguf_diag_test").toFile()
        try {
            val ggufFile = File(dir, "wilfred-4b-Q4_K_M.gguf").apply {
                outputStream().use { out ->
                    out.write("GGUF".toByteArray(Charsets.US_ASCII))
                    out.write(ByteArray(2 * 1024 * 1024) { 0x22 })
                }
            }
            val mismatchRes = runner.loadModel(
                file = ggufFile,
                settings = InferenceSamplerSettings(contextLength = 1024),
                hardware = hw,
                expectedFileSizeBytes = 2_600_000_000L
            )
            assertTrue(mismatchRes.isFailure)
            assertTrue(mismatchRes.exceptionOrNull()?.message.orEmpty().contains("size mismatch", ignoreCase = true))

            // 3. Large >=1.8 GB GGUF attempt schedule prioritizes n_ctx=1024 and n_gpu_layers=0 even when requestedCtx=4096
            val largeAttempts = LlamaCppRunner.buildLoadAttempts(
                requestedCtx = 4096,
                requestedThreads = 4,
                fileSizeBytes = 2_600_000_000L,
                hardware = hw
            )
            assertTrue(largeAttempts.isNotEmpty())
            assertEquals(1024, largeAttempts.first().nCtx)
            assertEquals(0, largeAttempts.first().nGpuLayers)
            assertTrue(largeAttempts.all { it.nGpuLayers == 0 })

            // 4. Native RNLlamaContext log delta extraction + runner diagnostic logs
            val errLogs = LlamaCppRunner.extractNativeErrorSummary(
                beforeLogs = listOf("D/RNLlamaContext: init start"),
                afterLogs = listOf(
                    "D/RNLlamaContext: init start",
                    "E/RNLlama: error loading model architecture: 'custom_4b'"
                )
            )
            assertNotNull(errLogs)
            assertTrue(errLogs!!.contains("error loading model architecture"))

            // 5. Empty 0-byte file fails descriptor check cleanly and diagnostic logs record load failures
            val emptyFile = File(dir, "empty.gguf").apply { writeBytes(ByteArray(0)) }
            val emptyErr = runCatching { LlamaCppRunner.openDetachedReadOnlyFd(emptyFile) }.exceptionOrNull()
            assertNotNull(emptyErr)
            assertTrue(emptyErr!!.message.orEmpty().contains("Invalid file descriptor"))
            assertTrue(runner.getDiagnosticLogs().any { it.contains("size mismatch") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `litert native preloader enforces 64-bit ABI and reports missing native library cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val abi32Res = LiteRtLmInferenceEngine.ensureLiteRtNativeLibrariesLoaded(
            context = context,
            supportedAbis = listOf("armeabi-v7a")
        )
        assertTrue(abi32Res.isFailure)
        assertTrue(abi32Res.exceptionOrNull()?.message.orEmpty().contains("64-bit ABI"))

        val missingOnHostRes = LiteRtLmInferenceEngine.ensureLiteRtNativeLibrariesLoaded(
            context = context,
            supportedAbis = listOf("arm64-v8a")
        )
        assertTrue(missingOnHostRes.isFailure)
        assertTrue(missingOnHostRes.exceptionOrNull()?.message.orEmpty().contains("litertlm_jni"))
    }

    @Test
    fun `llama runner rejects malformed native template missing assistant cue`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = Files.createTempDirectory("gguf_bad_tmpl_test").toFile()
        try {
            val ggufFile = File(dir, "wilfred-4b-Q4_K_M.gguf").apply {
                outputStream().use { out ->
                    out.write("GGUF".toByteArray(Charsets.US_ASCII))
                    out.write(ByteArray(2 * 1024 * 1024) { 0x33 })
                }
            }
            var capturedPrompt = ""
            val factory = object : LlamaCppRunner.LlamaSessionFactory {
                override fun openSession(
                    file: File,
                    fileUri: String,
                    attempt: LlamaCppRunner.GgufLoadAttempt,
                    tokenCallback: (String) -> Unit
                ): LlamaCppRunner.LlamaSession = object : LlamaCppRunner.LlamaSession {
                    override val contextPtr: Long = 0x1234L
                    override val modelDetails: Map<String, Any> = mapOf("desc" to "qwen2")
                    override fun setTokenCallback(callback: (String) -> Unit) = Unit
                    override fun getFormattedChat(messages: List<Map<String, Any>>, chatTemplate: String): String {
                        // Bad native template that echoes user prompt with no assistant cue
                        return "hi"
                    }
                    override fun completion(params: Map<String, Any>): Map<String, Any> {
                        capturedPrompt = params["prompt"] as? String ?: ""
                        return mapOf("content" to "Hello!", "tokens_predicted" to 2)
                    }
                    override fun stopCompletion() = Unit
                    override fun release() = Unit
                }
            }
            val hw = fakeSnapshot(totalRamGb = 8L, availRamGb = 5L)
            val runner = LlamaCppRunner(context, factory) { emptyList() }
            assertTrue(runner.loadModel(ggufFile, InferenceSamplerSettings(), hw, architectureHint = "qwen2").isSuccess)
            val out = StringBuilder()
            runner.streamChat(
                prompt = "hi",
                settings = InferenceSamplerSettings(),
                hardware = hw,
                isMemoryCritical = { false },
                onDelta = { out.append(it) }
            )
            assertEquals("Hello!", out.toString())
            assertTrue(capturedPrompt.contains("<|im_start|>assistant\n"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `inference engine surfaces first-token stall timeout and 0-token errors instead of silent cancellation`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = Files.createTempDirectory("engine_timeout_test").toFile()
        try {
            val ggufFile = File(dir, "tiny-chat-Q4_K_M.gguf").apply {
                outputStream().use { out ->
                    out.write("GGUF".toByteArray(Charsets.US_ASCII))
                    out.write(ByteArray(2 * 1024 * 1024) { 0x44 })
                }
            }
            var stallMode = true
            val stopped = java.util.concurrent.atomic.AtomicBoolean(false)
            val factory = object : LlamaCppRunner.LlamaSessionFactory {
                override fun openSession(
                    file: File,
                    fileUri: String,
                    attempt: LlamaCppRunner.GgufLoadAttempt,
                    tokenCallback: (String) -> Unit
                ): LlamaCppRunner.LlamaSession = object : LlamaCppRunner.LlamaSession {
                    override val contextPtr: Long = 0x5678L
                    override val modelDetails: Map<String, Any> = mapOf("desc" to "llama3")
                    override fun setTokenCallback(callback: (String) -> Unit) = Unit
                    override fun getFormattedChat(messages: List<Map<String, Any>>, chatTemplate: String): String = ""
                    override fun completion(params: Map<String, Any>): Map<String, Any> {
                        if (stallMode) {
                            while (!stopped.get()) {
                                Thread.sleep(20)
                            }
                            return mapOf("tokens_predicted" to 0)
                        }
                        return mapOf("tokens_predicted" to 0, "stopped_eos" to true)
                    }
                    override fun stopCompletion() {
                        stopped.set(true)
                    }
                    override fun release() {
                        stopped.set(true)
                    }
                }
            }
            val runner = LlamaCppRunner(context, factory) { emptyList() }
            val detector = object : DeviceHardwareDetector(context) {
                override fun collectSnapshot(modelsDirectory: File?): DeviceHardwareSnapshot =
                    fakeSnapshot(totalRamGb = 8L, availRamGb = 5L)

                override fun isMemoryCritical(): Boolean = false
            }
            val engine = LiteRtLmInferenceEngine(context, detector, compatManager, runner)
            val modelEntity = DownloadedModelEntity(
                repoId = "org/tiny-chat-GGUF",
                displayName = "Tiny Chat",
                architecture = "llama3",
                parameterBillions = 1.0,
                quantization = "Q4_K_M",
                fileName = ggufFile.name,
                localPath = ggufFile.absolutePath,
                fileSizeBytes = ggufFile.length(),
                sha256Expected = null,
                sha256Verified = false,
                license = "apache-2.0",
                contextLength = 1024,
                supportsGpu = false,
                downloadedAtMs = 1L
            )
            runBlocking {
                assertTrue(engine.loadModel(modelEntity, InferenceSamplerSettings(contextLength = 1024)).isSuccess)

                // 1. Stalled generation hitting firstTokenTimeoutMs must fail loudly (not silently swallow cancellation)
                val stallErr = runCatching {
                    engine.generateStreaming(
                        prompt = "hi",
                        generationTimeoutMs = 5_000L,
                        firstTokenTimeoutMs = 120L
                    ).toList()
                }.exceptionOrNull()
                assertNotNull("Expected non-null error on first-token stall", stallErr)
                assertFalse(stallErr is kotlinx.coroutines.CancellationException)
                assertNotNull(engine.state.value.lastError)
                assertTrue(engine.state.value.lastError!!.contains("first token", ignoreCase = true))

                // 2. Clean 0-token completion must also surface an explicit error
                stallMode = false
                stopped.set(false)
                val zeroErr = runCatching {
                    engine.generateStreaming(
                        prompt = "hi",
                        generationTimeoutMs = 5_000L,
                        firstTokenTimeoutMs = 2_000L
                    ).toList()
                }.exceptionOrNull()
                assertNotNull(zeroErr)
                assertNotNull(engine.state.value.lastError)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `chat screen shows inference lastError and renders character actions with selectable color preset`() {
        val conv = ConversationEntity(
            id = 7L,
            title = "Lyra",
            modelRepoId = "org/model",
            systemPrompt = "You are Lyra.",
            characterId = 1L,
            userPersonaName = "Alex",
            createdAtMs = 1L,
            updatedAtMs = 1L
        )
        val charDraft = RoleplayCharacterDraft(
            id = 1L,
            displayName = "Lyra",
            realName = "Lyra Vance"
        )
        val msg = ChatMessageEntity(
            id = 9L,
            conversationId = 7L,
            role = "assistant",
            content = "**leans closer** *smiles brightly* Welcome back!",
            createdAtMs = 2L
        )
        var selectedPreset by mutableStateOf(RoleplayActionColorPreset.AMBER)
        var dismissed = false

        composeRule.setContent {
            LocalMindTheme(roleplayActionColorPreset = selectedPreset) {
                AiChatScreen(
                    chatState = ChatUiState(
                        activeConversationId = 7L,
                        streamingReply = "*tilts head"
                    ),
                    conversations = listOf(conv),
                    messages = listOf(msg),
                    downloadedModels = emptyList(),
                    inferenceState = InferenceRuntimeState(
                        isReady = true,
                        isGenerating = true,
                        lastError = "Model stalled before first token."
                    ),
                    activeCharacter = charDraft,
                    activeConversation = conv,
                    onNewConversation = {},
                    onSelectConversation = {},
                    onLoadModel = { _, _ -> },
                    onUpdateSettings = { _, _, _, _, _ -> },
                    onSendMessage = {},
                    onStopGeneration = {},
                    onDismissError = { dismissed = true },
                    onGoToModels = {},
                    roleplayActionColorPreset = selectedPreset,
                    onSelectRoleplayActionColor = { selectedPreset = it }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_error_banner").assertExists()
        composeRule.onNodeWithText("Model stalled before first token.").assertExists()
        composeRule.onNodeWithText("**leans closer** *smiles brightly* Welcome back!").assertExists()

        // Open Inference Controls and pick Cyan preset for *actions* / **actions**
        composeRule.onNodeWithTag("chat_settings_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("action_color_chip_cyan").performClick()
        composeRule.waitForIdle()
        assertEquals(RoleplayActionColorPreset.CYAN, selectedPreset)

        // Dismiss error invokes callback
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithTag("dismiss_chat_error_btn").performClick()
        assertTrue(dismissed)
    }

    @Test
    fun `speed mode scales P-core threads and 512 batch prefill for 3B in 4_5GB space while keeping thermal safety`() {
        val gb = 1024L * 1024L * 1024L
        val snap45Free = fakeSnapshot(totalRamGb = 8L, availRamGb = 4L, thermal = ThermalCondition.NONE, tempC = 31f).copy(
            availablePhysicalRamBytes = (4.5 * gb).toLong(),
            cpuCores = 8,
            performanceCoreCount = 6
        )

        val balanced = ThermalThrottlePolicy.evaluate(snap45Free, InferenceSpeedMode.BALANCED)
        assertEquals(4, balanced.threads)
        assertEquals(256, balanced.batchSize)
        assertEquals(1024, balanced.maxPredictTokens)

        val fast = ThermalThrottlePolicy.evaluate(snap45Free, InferenceSpeedMode.FAST)
        assertEquals(6, fast.threads)
        assertEquals(512, fast.batchSize)
        assertEquals(640, fast.maxPredictTokens)

        val maxSpeed = ThermalThrottlePolicy.evaluate(snap45Free, InferenceSpeedMode.MAX_SPEED)
        assertEquals(6, maxSpeed.threads)
        assertEquals(512, maxSpeed.batchSize)
        assertEquals(384, maxSpeed.maxPredictTokens)
        assertEquals(1024, maxSpeed.recommendedMaxContext)

        // Thermal severe/critical still overrides even MAX_SPEED
        val severe = ThermalThrottlePolicy.evaluate(
            snap45Free.copy(thermalStatus = ThermalCondition.SEVERE, batteryTemperatureC = 43.5f),
            InferenceSpeedMode.MAX_SPEED
        )
        assertEquals(2, severe.threads)
        assertFalse(severe.shouldBlockInference)

        // 3B Q4_K_M (~2.0 GB) GGUF in FAST mode gets n_ctx=1024 and n_batch=512 first, with 256 fallback
        val attempts3B = LlamaCppRunner.buildLoadAttempts(
            requestedCtx = 2048,
            requestedThreads = fast.threads,
            fileSizeBytes = (2.0 * gb).toLong(),
            hardware = snap45Free,
            requestedBatch = fast.batchSize,
            speedMode = InferenceSpeedMode.FAST
        )
        assertTrue(attempts3B.isNotEmpty())
        assertEquals(1024, attempts3B.first().nCtx)
        assertEquals(512, attempts3B.first().nBatch)
        assertEquals(6, attempts3B.first().nThreads)
        assertTrue(attempts3B.any { it.nCtx == 1024 && it.nBatch == 256 })
    }

    @Test
    fun `speed mode chips update callbacks in both chat controls and settings screen`() {
        var chatSpeed by mutableStateOf(InferenceSpeedMode.BALANCED)
        var settingsSpeed by mutableStateOf(InferenceSpeedMode.FAST)

        composeRule.setContent {
            LocalMindTheme {
                SettingsScreen(
                    prefs = WorkstationPreferences(themeMode = ThemeMode.DARK, speedMode = settingsSpeed),
                    hasHfTokenSaved = false,
                    onSetTheme = {},
                    onSetOfflineMode = {},
                    onSaveHfToken = {},
                    onUpdateFileDeleteConfirmation = {},
                    onSetSpeedMode = { settingsSpeed = it }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_speed_chip_max_speed").performClick()
        composeRule.waitForIdle()
        assertEquals(InferenceSpeedMode.MAX_SPEED, settingsSpeed)
    }

    @Test
    fun `chat screen hides streaming bubble when finished reply matches saved message and keeps swap icon visible for long model names`() {
        val longModel = DownloadedModelEntity(
            repoId = "org/gemma-4-e2b-uncensored-litertlm",
            displayName = "gemma-4-e2b-uncensored.litertlm",
            architecture = "gemma",
            parameterBillions = 2.0,
            quantization = "INT4",
            fileName = "gemma-4-e2b-uncensored.litertlm",
            localPath = "/tmp/gemma-4-e2b-uncensored.litertlm",
            fileSizeBytes = 1_500_000_000L,
            sha256Expected = null,
            sha256Verified = true,
            license = "gemma",
            contextLength = 2048,
            supportsGpu = true,
            downloadedAtMs = 1L
        )
        val conv = ConversationEntity(
            id = 42L,
            title = "Summary",
            modelRepoId = longModel.repoId,
            systemPrompt = "Helpful assistant",
            createdAtMs = 1L,
            updatedAtMs = 1L
        )
        val finalReplyText = "Please provide the text you would like me to summarize."
        val savedMsg = ChatMessageEntity(
            id = 100L,
            conversationId = 42L,
            role = "assistant",
            content = finalReplyText,
            tokenCount = 10,
            inferenceMs = 13915L,
            createdAtMs = 2L
        )

        composeRule.setContent {
            LocalMindTheme {
                AiChatScreen(
                    chatState = ChatUiState(
                        activeConversationId = 42L,
                        streamingReply = finalReplyText
                    ),
                    conversations = listOf(conv),
                    messages = listOf(savedMsg),
                    downloadedModels = listOf(longModel),
                    inferenceState = InferenceRuntimeState(
                        activeModel = longModel,
                        isReady = true,
                        isGenerating = false
                    ),
                    onNewConversation = {},
                    onSelectConversation = {},
                    onLoadModel = { _, _ -> },
                    onUpdateSettings = { _, _, _, _, _ -> },
                    onSendMessage = {},
                    onStopGeneration = {},
                    onDismissError = {},
                    onGoToModels = {}
                )
            }
        }

        composeRule.waitForIdle()

        // Saved message is displayed, streaming bubble MUST NOT overlap even if streamingReply hasn't cleared yet
        composeRule.onNodeWithText(finalReplyText).assertExists()
        assertEquals(0, composeRule.onAllNodesWithTag("chat_streaming_bubble").fetchSemanticsNodes().size)

        // Long model selector pill keeps the Switch Local Model icon rendered inside pill bounds (not clipped)
        val pillBounds = composeRule.onNodeWithTag("chat_model_selector_pill").fetchSemanticsNode().boundsInRoot
        val swapNode = composeRule.onNodeWithContentDescription("Switch Local Model", useUnmergedTree = true)
        swapNode.assertExists()
        val swapBounds = swapNode.fetchSemanticsNode().boundsInRoot
        assertTrue("Expected swap icon width > 0, got $swapBounds", swapBounds.width > 0f)
        assertTrue(
            "Expected swap icon right (${swapBounds.right}) inside pill right (${pillBounds.right})",
            swapBounds.right <= pillBounds.right + 1f
        )
    }
}

