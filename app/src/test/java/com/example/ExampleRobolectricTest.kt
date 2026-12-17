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
import org.junit.Assert.assertEquals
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
}
