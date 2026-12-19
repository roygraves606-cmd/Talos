package com.example

import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.InferenceBackendCapability
import com.example.hardware.ModelCompatibilityManager
import com.example.hardware.ThermalCondition
import com.example.huggingface.HfGgufMetadataDto
import com.example.huggingface.HfLfsDto
import com.example.huggingface.HfModelSummaryDto
import com.example.huggingface.HfSiblingDto
import com.example.huggingface.HuggingFaceCompatibilityFilter
import com.example.inference.GgufMetadataReader
import com.example.inference.InferenceSpeedMode
import com.example.inference.LlamaCppRunner
import com.example.speech.models.HuggingFaceTtsRepository
import com.example.speech.models.TtsArtifactRole
import com.example.speech.providers.OnnxModelConfigParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VisionAndSupertonicRegressionTest {

    @Test
    fun `GgufMetadataReader parses GGUF v3 header and rejects unsupported lfm3 architecture`() {
        val lfm3Header = buildSyntheticGgufHeader(
            architecture = "lfm3",
            modelName = "LFM3-VL-2B",
            contextLength = 32768
        )
        val parsedLfm3 = GgufMetadataReader.read(ByteArrayInputStream(lfm3Header))
        assertNotNull(parsedLfm3)
        assertEquals(3, parsedLfm3!!.version)
        assertEquals("lfm3", parsedLfm3.architecture)
        assertEquals("LFM3-VL-2B", parsedLfm3.modelName)
        assertEquals(32768, parsedLfm3.contextLength)

        val lfm3Error = GgufMetadataReader.checkRuntimeArchitectureSupport(parsedLfm3.architecture, "LFM3-VL-2B-GGUF")
        assertNotNull(lfm3Error)
        assertTrue(lfm3Error!!.contains("lfm3", ignoreCase = true))

        val lfm2Header = buildSyntheticGgufHeader(
            architecture = "lfm2",
            modelName = "LFM2-VL-1.6B",
            contextLength = 32768
        )
        val parsedLfm2 = GgufMetadataReader.read(ByteArrayInputStream(lfm2Header))
        assertNotNull(parsedLfm2)
        assertNull(GgufMetadataReader.checkRuntimeArchitectureSupport(parsedLfm2!!.architecture, "LFM2-VL-1.6B"))
    }

    @Test
    fun `HuggingFaceCompatibilityFilter keeps files free of mmproj while tracking companionMmprojFiles`() {
        val hw = samplePhoneHardware()
        val filter = HuggingFaceCompatibilityFilter(ModelCompatibilityManager())

        val qwenVlDto = HfModelSummaryDto(
            id = "Qwen/Qwen2.5-VL-3B-Instruct-GGUF",
            pipelineTag = "image-text-to-text",
            tags = listOf("gguf", "qwen2vl", "vision"),
            siblings = listOf(
                HfSiblingDto(
                    rfilename = "Qwen2.5-VL-3B-Instruct-Q4_K_M.gguf",
                    size = 1_900_000_000L,
                    lfs = HfLfsDto(size = 1_900_000_000L)
                ),
                HfSiblingDto(
                    rfilename = "mmproj-model-f16.gguf",
                    size = 620_000_000L,
                    lfs = HfLfsDto(size = 620_000_000L)
                )
            ),
            gguf = HfGgufMetadataDto(total = 3_000_000_000L, architecture = "qwen2vl", contextLength = 32768)
        )

        val analyzed = filter.analyzeModel(qwenVlDto, hw)
        assertTrue(analyzed.isSupportedForDevice)
        assertFalse(analyzed.files.any { it.fileName.contains("mmproj", ignoreCase = true) })
        assertEquals(1, analyzed.companionMmprojFiles.size)
        assertEquals("mmproj-model-f16.gguf", analyzed.selectedMmprojFile?.fileName)

        val lfm3Dto = HfModelSummaryDto(
            id = "LiquidAI/LFM3-VL-2B-GGUF",
            pipelineTag = "image-text-to-text",
            tags = listOf("gguf", "lfm3", "vision"),
            siblings = listOf(
                HfSiblingDto(
                    rfilename = "LFM3-VL-2B-Q4_K_M.gguf",
                    size = 1_048_000_000L,
                    lfs = HfLfsDto(size = 1_048_000_000L)
                )
            ),
            gguf = HfGgufMetadataDto(total = 2_000_000_000L, architecture = "lfm3", contextLength = 32768)
        )
        val analyzedLfm3 = filter.analyzeModel(lfm3Dto, hw)
        assertFalse(analyzedLfm3.isSupportedForDevice)
        assertTrue(analyzedLfm3.unsupportedReason.orEmpty().contains("lfm3", ignoreCase = true))
    }

    @Test
    fun `LlamaCppRunner VL buildLoadAttempts starts at 2048 when mmproj is active`() {
        val hw = samplePhoneHardware()
        val vlAttempts = LlamaCppRunner.buildLoadAttempts(
            requestedCtx = 2048,
            requestedThreads = 4,
            fileSizeBytes = 1_900_000_000L,
            hardware = hw,
            requestedBatch = 512,
            speedMode = InferenceSpeedMode.MAX_SPEED,
            hasMmproj = true
        )
        assertTrue(vlAttempts.isNotEmpty())
        assertEquals(2048, vlAttempts.first().nCtx)
        assertTrue(vlAttempts.any { it.nCtx == 1024 })
    }

    @Test
    fun `Supertonic artifact roles and directory config parsing work end to end`() {
        assertEquals(TtsArtifactRole.CONFIG, HuggingFaceTtsRepository.classifyArtifactRole("tts.json"))
        assertEquals(TtsArtifactRole.TOKENIZER, HuggingFaceTtsRepository.classifyArtifactRole("unicode_indexer.json"))
        assertEquals(TtsArtifactRole.VOICE_DATA, HuggingFaceTtsRepository.classifyArtifactRole("voice_styles/F1.json"))
        assertEquals(TtsArtifactRole.ONNX_MODEL, HuggingFaceTtsRepository.classifyArtifactRole("onnx/vector_estimator.onnx"))

        val dir = createTempDirectory("supertonic_test").toFile()
        try {
            val onnxDir = File(dir, "onnx").apply { mkdirs() }
            listOf(
                "duration_predictor.onnx",
                "text_encoder.onnx",
                "vector_estimator.onnx",
                "vocoder.onnx"
            ).forEach { File(onnxDir, it).writeBytes(byteArrayOf(1, 2, 3, 4)) }

            val incomplete = OnnxModelConfigParser.parseDirectory(dir)
            assertTrue(incomplete.isIncompleteSupertonicPack)
            assertNull(incomplete.supertonic)

            File(dir, "tts.json").writeText(
                """
                {
                  "ae": { "sample_rate": 44100, "base_chunk_size": 512 },
                  "ttl": { "chunk_compress_factor": 6, "latent_dim": 24 },
                  "dp": { "latent_dim": 8 }
                }
                """.trimIndent()
            )
            File(dir, "unicode_indexer.json").writeText(
                (0..127).joinToString(prefix = "[", postfix = "]") { cp -> cp.toString() }
            )
            val stylesDir = File(dir, "voice_styles").apply { mkdirs() }
            val stylePayload = """
                {
                  "style_ttl": { "dims": [1, 2, 2], "data": [[[0.1, 0.2], [0.3, 0.4]]] },
                  "style_dp": { "dims": [1, 1, 2], "data": [[[0.5, 0.6]]] }
                }
            """.trimIndent()
            File(stylesDir, "F1.json").writeText(stylePayload)
            File(stylesDir, "M1.json").writeText(stylePayload)

            val complete = OnnxModelConfigParser.parseDirectory(dir)
            assertFalse(complete.isIncompleteSupertonicPack)
            assertNotNull(complete.supertonic)
            assertEquals(44100, complete.sampleRateHz)
            assertEquals(3072, complete.supertonic!!.chunkSize)
            assertEquals(listOf("F1", "M1"), complete.speakers.map { it.id })

            val indexer = OnnxModelConfigParser.loadSupertonicUnicodeIndexer(File(complete.supertonic.unicodeIndexerPath))
            val encoded = OnnxModelConfigParser.encodeSupertonicText("Hello", indexer, "en-US")
            val decodedChars = encoded.map { it.toInt().toChar() }.joinToString("")
            assertEquals("<en>Hello.</en>", decodedChars)

            val (ttl, dp) = OnnxModelConfigParser.loadSupertonicVoiceStyle(File(stylesDir, "F1.json"))
            assertEquals(4, ttl.data.size)
            assertEquals(2, dp.data.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun buildSyntheticGgufHeader(
        architecture: String,
        modelName: String,
        contextLength: Int
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun putIntLE(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun putLongLE(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        fun putGgufStr(s: String) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            putLongLE(bytes.size.toLong())
            out.write(bytes)
        }

        putIntLE(0x46554747) // GGUF
        putIntLE(3) // version 3
        putLongLE(0L) // tensor count
        putLongLE(3L) // kv count

        putGgufStr("general.architecture")
        putIntLE(8) // STRING
        putGgufStr(architecture)

        putGgufStr("general.name")
        putIntLE(8) // STRING
        putGgufStr(modelName)

        putGgufStr("$architecture.context_length")
        putIntLE(4) // UINT32
        putIntLE(contextLength)

        return out.toByteArray()
    }

    private fun samplePhoneHardware(): DeviceHardwareSnapshot {
        val gb = 1024L * 1024L * 1024L
        return DeviceHardwareSnapshot(
            manufacturer = "TestOEM",
            model = "WorkstationPhone",
            deviceName = "TestOEM WorkstationPhone",
            androidVersion = "15",
            apiLevel = 35,
            cpuArchitecture = "arm64-v8a",
            supportedAbis = listOf("arm64-v8a"),
            cpuCores = 8,
            totalPhysicalRamBytes = 6L * gb,
            availablePhysicalRamBytes = 4L * gb,
            appRamUsedBytes = 180L * 1024L * 1024L,
            totalStorageBytes = 128L * gb,
            freeStorageBytes = 40L * gb,
            downloadedModelsStorageBytes = 0L,
            gpuRenderer = "Adreno 750",
            gpuVendor = "Qualcomm",
            hasVulkanSupport = true,
            vulkanHardwareLevel = 1,
            hasOpenClHint = true,
            supportedBackends = listOf(InferenceBackendCapability.CPU, InferenceBackendCapability.GPU),
            thermalStatus = ThermalCondition.NONE,
            batteryLevelPercent = 85,
            isCharging = false,
            batteryTemperatureC = 31f,
            isLowMemorySystemFlag = false
        )
    }
}
