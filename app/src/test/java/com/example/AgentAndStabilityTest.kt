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
import com.example.huggingface.ModelDownloadWorker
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

            val validModel = File(dir, "valid.litertlm").apply {
                outputStream().use { out ->
                    val chunk = ByteArray(64 * 1024) { 0x5A }
                    repeat(18) { out.write(chunk) } // > 1 MB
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
}
