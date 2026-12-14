package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.documents.DocumentTemplateEngine
import com.example.documents.DocumentTemplateType
import com.example.documents.ExcelDocumentEngine
import com.example.documents.PdfDocumentEngine
import com.example.documents.PowerPointDocumentEngine
import com.example.documents.WordDocumentEngine
import com.example.documents.WorkspaceFileManager
import com.example.hardware.DeviceHardwareDetector
import com.example.mcp.AndroidDeviceMcpServer
import com.example.mcp.EmbeddedPythonRuntime
import com.example.mcp.LocalMcpServerManager
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `app name matches LocalMind AI`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("LocalMind AI", context.getString(R.string.app_name))
    }

    @Test
    fun `workspace enforces path traversal confinement`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val workspace = WorkspaceFileManager(context)
        var blocked = false
        try {
            workspace.resolveSafe("../../etc/passwd")
        } catch (_: SecurityException) {
            blocked = true
        }
        assertTrue("Path traversal must throw SecurityException", blocked)
    }

    @Test
    fun `deterministic templates generate real EMI xlsx and invoice pdf`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val workspace = WorkspaceFileManager(context)
        val excel = ExcelDocumentEngine()
        val pdf = PdfDocumentEngine(context)
        val word = WordDocumentEngine()
        val ppt = PowerPointDocumentEngine()
        val templates = DocumentTemplateEngine(workspace, excel, pdf, word, ppt)

        val emiFile = templates.generateFromTemplate(
            DocumentTemplateType.EMI_SCHEDULE,
            fileName = "test_emi.xlsx",
            params = mapOf("principal" to "120000", "annualRate" to "12.0", "months" to "12")
        )
        assertTrue(emiFile.exists() && emiFile.length() > 0)
        val validation = excel.validateCalculations(emiFile)
        assertTrue(validation.all { it.isValid })

        val invoiceFile = templates.generateFromTemplate(
            DocumentTemplateType.INVOICE,
            fileName = "test_invoice.pdf"
        )
        assertTrue(invoiceFile.exists() && invoiceFile.length() > 0)
    }

    @Test
    fun `embedded python runtime executes math safely and blocks disallowed imports`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val workspace = WorkspaceFileManager(context)
        val py = EmbeddedPythonRuntime(workspace)

        val ok = py.execute(
            """
            import math
            vals = [10, 20, 30]
            total = sum(vals)
            print(f"Total={total}, Sqrt={round(math.sqrt(total), 2)}")
            """.trimIndent()
        )
        assertTrue(ok.success)
        assertTrue(ok.stdout.contains("Total=60"))

        val blocked = py.execute("import subprocess\nprint('bad')")
        assertFalse(blocked.success)
        assertTrue(blocked.error?.contains("Restricted sandbox") == true)
    }

    @Test
    fun `all 9 document templates generate real non-empty files`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as LocalMindApplication
        for (template in DocumentTemplateType.entries) {
            val file = app.templateEngine.generateFromTemplate(
                template = template,
                fileName = "verify_${template.name.lowercase()}.${template.defaultExtension}"
            )
            assertTrue("${template.label} must exist and be non-empty", file.exists() && file.length() > 0)
        }
    }

    @Test
    fun `in-process mcp transport serves tool calls, enforces session auth token, and enforces confirmation gates`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as LocalMindApplication

        val res = app.mcpServerManager.callToolViaLoopbackMcp("device_memory", emptyMap())
        assertTrue(res.success)
        assertTrue(res.output.contains("Physical RAM:"))
        val deviceStatus = app.mcpServerManager.statuses.value.first { it.serverId == "device_mcp" }
        assertEquals("in-process://device_mcp", deviceStatus.endpointUrl)

        // Unauthorized JSON-RPC request with wrong session token must be rejected with -32001
        val deviceServer = AndroidDeviceMcpServer(
            hardwareDetector = app.hardwareDetector,
            inferenceEngine = app.inferenceEngine,
            modelsDir = context.filesDir
        )
        val transport = com.example.mcp.InProcessMcpTransport(
            server = deviceServer,
            onLog = { _, _ -> },
            dispatchCall = { tool, args, confirmed -> deviceServer.callTool(tool, args, confirmed) }
        )
        transport.start()
        val unauthResp = transport.handleJsonRpc("wrong-token", """{"jsonrpc":"2.0","id":1,"method":"ping"}""")
        assertTrue("Expected -32001 unauthorized error, got: $unauthResp", unauthResp.contains("-32001"))
        val authResp = transport.handleJsonRpc(transport.authToken(), """{"jsonrpc":"2.0","id":1,"method":"ping"}""")
        assertTrue("Expected ok ping response, got: $authResp", authResp.contains(""""status":"ok""""))

        // Code execution requires confirmation first, then executes when confirmed=true
        val gated = app.mcpServerManager.callToolViaLoopbackMcp(
            "code_run_python",
            mapOf("script" to "print(6 * 7)"),
            confirmed = false
        )
        assertFalse(gated.success)
        assertTrue(gated.requiresConfirmationPrompt != null)

        val approved = app.mcpServerManager.callToolViaLoopbackMcp(
            "code_run_python",
            mapOf("script" to "print(6 * 7)"),
            confirmed = true
        )
        assertTrue(approved.success)
        assertTrue(approved.output.contains("42"))
    }

    @Test
    fun `gmail mcp directs user to configure oauth in settings`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context.applicationContext as LocalMindApplication

        app.preferencesRepository.setGmailOAuthClientId("")
        val unconfigured = app.mcpServerManager.callToolViaLoopbackMcp("gmail_list_drafts", emptyMap())
        assertFalse(unconfigured.success)
        assertTrue(unconfigured.output.contains("Settings -> Gmail MCP"))

        app.preferencesRepository.setGmailOAuthClientId("12345-test.apps.googleusercontent.com")
        // Give collector a moment to propagate preference update
        kotlinx.coroutines.delay(100)
        val needAuth = app.mcpServerManager.callToolViaLoopbackMcp("gmail_list_drafts", emptyMap())
        assertFalse(needAuth.success)
        assertTrue(needAuth.output.contains("Authorize Gmail"))
    }
}
