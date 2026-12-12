package com.example

import com.example.documents.ExcelDocumentEngine
import com.example.documents.PowerPointDocumentEngine
import com.example.documents.PresentationSlide
import com.example.documents.SpreadsheetCell
import com.example.documents.SpreadsheetSheet
import com.example.documents.WordBlock
import com.example.documents.WordDocumentEngine
import com.example.hardware.CompatibilityTier
import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.InferenceBackendCapability
import com.example.hardware.ModelCompatibilityManager
import com.example.hardware.ModelSpecForCompatibility
import com.example.hardware.RuntimeFormatSupport
import com.example.hardware.ThermalCondition
import com.example.huggingface.HfModelSummaryDto
import com.example.huggingface.HfSiblingDto
import com.example.huggingface.HuggingFaceCompatibilityFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

class ExampleUnitTest {

    private val compatManager = ModelCompatibilityManager()

    private fun fakeSnapshot(totalRamGb: Long, availRamGb: Long, freeStorageGb: Long = 64L): DeviceHardwareSnapshot {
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
            totalPhysicalRamBytes = totalRamGb * gb,
            availablePhysicalRamBytes = availRamGb * gb,
            appRamUsedBytes = 180L * 1024L * 1024L,
            totalStorageBytes = 128L * gb,
            freeStorageBytes = freeStorageGb * gb,
            downloadedModelsStorageBytes = 0L,
            gpuRenderer = "Adreno 750",
            gpuVendor = "Qualcomm",
            hasVulkanSupport = true,
            vulkanHardwareLevel = 1,
            hasOpenClHint = true,
            supportedBackends = listOf(InferenceBackendCapability.CPU, InferenceBackendCapability.GPU),
            thermalStatus = ThermalCondition.NONE,
            batteryLevelPercent = 85,
            isCharging = true,
            batteryTemperatureC = 31f,
            isLowMemorySystemFlag = false
        )
    }

    @Test
    fun `32B model is blocked under 40GB physical RAM`() {
        val model32b = ModelSpecForCompatibility(
            modelId = "org/model-32B-litert",
            displayName = "Model-32B",
            architecture = "Qwen",
            parameterBillions = 32.0,
            quantization = "INT4",
            weightSizeBytes = 18L * 1024 * 1024 * 1024,
            contextLength = 4096,
            runtimeFormat = RuntimeFormatSupport.LITERT_LM,
            primaryArtifactName = "model-32b.litertlm",
            requiresConversion = false,
            supportsGpuBackend = true
        )

        val report24gb = compatManager.evaluate(model32b, fakeSnapshot(totalRamGb = 24, availRamGb = 20))
        assertEquals(CompatibilityTier.RED, report24gb.tier)
        assertFalse(report24gb.canDownload)

        val report48gb = compatManager.evaluate(model32b, fakeSnapshot(totalRamGb = 48, availRamGb = 36))
        assertTrue(report48gb.tier != CompatibilityTier.RED)
        assertTrue(report48gb.canDownload)
    }

    @Test
    fun `raw GGUF model is rejected for direct LiteRT-LM execution`() {
        val ggufModel = ModelSpecForCompatibility(
            modelId = "org/llama-1b-gguf",
            displayName = "Llama-1B",
            architecture = "Llama",
            parameterBillions = 1.0,
            quantization = "Q4_K_M",
            weightSizeBytes = 750L * 1024 * 1024,
            contextLength = 4096,
            runtimeFormat = RuntimeFormatSupport.GGUF,
            primaryArtifactName = null,
            requiresConversion = true,
            supportsGpuBackend = false
        )
        val report = compatManager.evaluate(ggufModel, fakeSnapshot(totalRamGb = 8, availRamGb = 5))
        assertEquals(CompatibilityTier.RED, report.tier)
        assertFalse(report.canRunOnDevice)
    }

    @Test
    fun `huggingface filter selects non-web litertlm artifact over gguf`() {
        val filter = HuggingFaceCompatibilityFilter(compatManager)
        val dto = HfModelSummaryDto(
            id = "litert-community/Qwen3-0.6B",
            author = "litert-community",
            pipelineTag = "text-generation",
            siblings = listOf(
                HfSiblingDto("Qwen3-0.6B-web.litertlm", size = 500_000_000L),
                HfSiblingDto("Qwen3-0.6B.litertlm", size = 610_000_000L),
                HfSiblingDto("README.md", size = 4096L)
            )
        )
        val analyzed = filter.analyzeModel(dto, fakeSnapshot(8, 5))
        assertEquals("Qwen3-0.6B.litertlm", analyzed.selectedRuntimeFile?.fileName)
        assertEquals(RuntimeFormatSupport.LITERT_LM, analyzed.runtimeFormat)
        assertFalse(analyzed.requiresConversion)
        assertTrue(analyzed.compatibility?.canDownload == true)
    }

    @Test
    fun `excel word and powerpoint engines produce valid OOXML files`() {
        val tempDir = Files.createTempDirectory("localmind_doc_test").toFile()
        try {
            val excel = ExcelDocumentEngine()
            val xlsxFile = File(tempDir, "test.xlsx")
            val sheet = SpreadsheetSheet(
                "Budget",
                mutableListOf(
                    mutableListOf(SpreadsheetCell("Item", isHeader = true), SpreadsheetCell("Cost", isHeader = true)),
                    mutableListOf(SpreadsheetCell("Server"), SpreadsheetCell("120.50")),
                    mutableListOf(SpreadsheetCell("Storage"), SpreadsheetCell("79.50")),
                    mutableListOf(SpreadsheetCell("Total"), SpreadsheetCell("0", formula = "=SUM(B2:B3)"))
                )
            )
            excel.createOrSaveWorkbook(xlsxFile, listOf(sheet))
            val readBack = excel.readWorkbook(xlsxFile)
            assertEquals("200", readBack[0].rows[3][1].value)
            val validation = excel.validateCalculations(xlsxFile)
            assertTrue(validation.all { it.isValid })

            val word = WordDocumentEngine()
            val docxFile = File(tempDir, "report.docx")
            word.createDocx(docxFile, "Quarterly Summary", listOf(WordBlock.Paragraph("Verified offline report.")))
            val paras = word.readParagraphs(docxFile)
            assertTrue(paras.any { it.contains("Verified offline report.") })

            val ppt = PowerPointDocumentEngine()
            val pptxFile = File(tempDir, "deck.pptx")
            ppt.createPptx(pptxFile, listOf(PresentationSlide("Slide 1", listOf("Bullet A", "Bullet B"))))
            ZipFile(pptxFile).use { zip ->
                assertTrue(zip.getEntry("ppt/slides/slide1.xml") != null)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
