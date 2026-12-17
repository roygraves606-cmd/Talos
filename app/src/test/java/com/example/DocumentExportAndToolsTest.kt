package com.example

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.WorkstationPreferences
import com.example.documents.ExcelDocumentEngine
import com.example.documents.OpenFileOutcome
import com.example.documents.PdfDocumentEngine
import com.example.documents.PdfSection
import com.example.documents.PowerPointDocumentEngine
import com.example.documents.PresentationSlide
import com.example.documents.SpreadsheetCell
import com.example.documents.SpreadsheetSheet
import com.example.documents.WordBlock
import com.example.documents.WordDocumentEngine
import com.example.documents.WorkspaceDownloadHelper
import com.example.documents.WorkspaceFileInfo
import com.example.ui.screens.FilesScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.LocalMindTheme
import org.junit.Assert.assertEquals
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
class DocumentExportAndToolsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `workspace download helper resolves office and pdf mime types and prioritizes deliverables`() {
        assertEquals("application/pdf", WorkspaceDownloadHelper.mimeTypeForFileName("report.pdf"))
        assertEquals(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            WorkspaceDownloadHelper.mimeTypeForFileName("summary.docx")
        )
        assertEquals(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            WorkspaceDownloadHelper.mimeTypeForFileName("budget.xlsx")
        )
        assertEquals(
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            WorkspaceDownloadHelper.mimeTypeForFileName("deck.pptx")
        )
        assertEquals("text/csv", WorkspaceDownloadHelper.mimeTypeForFileName("data.csv"))

        val ranked = listOf("notes.txt", "sheet.xlsx", "report.pdf", "brief.docx")
            .sortedBy { WorkspaceDownloadHelper.documentOpenPriority(it) }
        assertEquals(listOf("report.pdf", "brief.docx", "sheet.xlsx", "notes.txt"), ranked)
    }

    @Test
    fun `downloadToDeviceDownloads copies pdf excel and docx deliverables cleanly and openExportedFile builds ACTION_VIEW intent`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = Files.createTempDirectory("doc_export_test").toFile()
        try {
            val pdfBytes = "%PDF-1.4\n%LocalMind Test PDF\n%%EOF".toByteArray()
            val pdfFile = File(tempDir, "quarterly_report.pdf").apply { writeBytes(pdfBytes) }

            val exportRes = WorkspaceDownloadHelper.downloadToDeviceDownloads(
                context = context,
                sourceFile = pdfFile,
                relativePath = "documents/quarterly_report.pdf"
            )
            assertTrue("Download export should succeed: ${exportRes.exceptionOrNull()?.message}", exportRes.isSuccess)
            val exported = exportRes.getOrThrow()
            assertEquals("quarterly_report.pdf", exported.fileName)
            assertEquals("application/pdf", exported.mimeType)
            assertTrue(exported.displayLocation.startsWith("Downloads/LocalMind/"))
            assertEquals(pdfBytes.size.toLong(), exported.sizeBytes)

            var launchedIntent: Intent? = null
            val openRes = WorkspaceDownloadHelper.openExportedFile(
                context = context,
                uri = exported.uri,
                mimeType = exported.mimeType,
                fileName = exported.fileName,
                fallbackFile = pdfFile,
                launcher = { _, intent -> launchedIntent = intent }
            )
            assertEquals(OpenFileOutcome.OPENED, openRes.outcome)
            assertNotNull(launchedIntent)
            assertEquals(Intent.ACTION_VIEW, launchedIntent?.action)
            assertEquals("application/pdf", launchedIntent?.type)
            assertTrue(((launchedIntent?.flags ?: 0) and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

            val missingViewerRes = WorkspaceDownloadHelper.openExportedFile(
                context = context,
                uri = exported.uri,
                mimeType = exported.mimeType,
                fileName = exported.fileName,
                fallbackFile = null,
                launcher = { _, _ -> throw ActivityNotFoundException("No viewer") }
            )
            assertEquals(OpenFileOutcome.NO_VIEWER_APP, missingViewerRes.outcome)
            assertTrue(missingViewerRes.message.orEmpty().contains(".pdf"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `files screen renders Download and Open buttons without any MCP or Agent UI`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pdfItem = WorkspaceFileInfo(
            relativePath = "documents/audit_report.pdf",
            name = "audit_report.pdf",
            isDirectory = false,
            sizeBytes = 24_576L,
            lastModifiedMs = 1_700_000_000_000L,
            extension = "pdf"
        )

        var fileDownloaded: WorkspaceFileInfo? = null
        var fileOpened: WorkspaceFileInfo? = null

        composeRule.setContent {
            LocalMindTheme {
                FilesScreen(
                    files = listOf(pdfItem),
                    filePreview = null,
                    requireDeleteConfirmation = true,
                    resolveFile = { File(context.filesDir, it) },
                    onRefresh = {},
                    onGenerateTemplate = {},
                    onPreviewFile = {},
                    onClosePreview = {},
                    onDeleteFile = {},
                    onDownloadFile = { fileDownloaded = it },
                    onOpenFile = { fileOpened = it }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("file_download_btn_audit_report.pdf").performClick()
        assertEquals(pdfItem, fileDownloaded)
        composeRule.onNodeWithTag("file_open_btn_audit_report.pdf").performClick()
        assertEquals(pdfItem, fileOpened)
        assertEquals(0, composeRule.onAllNodesWithText("MCP", ignoreCase = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Agent", ignoreCase = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `settings screen excludes agent, python, and gmail oauth controls`() {
        composeRule.setContent {
            LocalMindTheme {
                SettingsScreen(
                    prefs = WorkstationPreferences(),
                    hasHfTokenSaved = false,
                    onSetTheme = {},
                    onSetOfflineMode = {},
                    onSaveHfToken = {},
                    onUpdateFileDeleteConfirmation = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_screen").assertExists()
        assertEquals(0, composeRule.onAllNodesWithText("Agent", substring = true, ignoreCase = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Python", substring = true, ignoreCase = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Gmail", substring = true, ignoreCase = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("MCP", substring = true, ignoreCase = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `content detection and downloadToDeviceDownloads repair missing or wrong office and pdf extensions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = Files.createTempDirectory("doc_format_repair_test").toFile()
        try {
            val pdfEngine = PdfDocumentEngine(context)
            val wordEngine = WordDocumentEngine()
            val excelEngine = ExcelDocumentEngine()
            val pptEngine = PowerPointDocumentEngine()

            val misnamedPdf = pdfEngine.createPdf(
                targetFile = File(tempDir, "summary_no_ext"),
                title = "Audit Summary",
                sections = listOf(PdfSection(heading = "Overview", paragraphs = listOf("Verified output.")))
            )
            val misnamedDocx = wordEngine.createDocx(
                targetFile = File(tempDir, "memo.txt"),
                title = "Memo",
                blocks = listOf(WordBlock.Paragraph("Quarterly update."))
            )
            val misnamedXlsx = excelEngine.createOrSaveWorkbook(
                targetFile = File(tempDir, "budget.xls"),
                sheets = listOf(
                    SpreadsheetSheet(
                        "Sheet1",
                        mutableListOf(
                            mutableListOf(SpreadsheetCell("Item", isHeader = true), SpreadsheetCell("Cost", isHeader = true)),
                            mutableListOf(SpreadsheetCell("Compute"), SpreadsheetCell("12.50", isCurrencyOrNumeric = true))
                        )
                    )
                )
            )
            val misnamedPptx = pptEngine.createPptx(
                targetFile = File(tempDir, "slides.zip"),
                slides = listOf(PresentationSlide(title = "Roadmap", bullets = listOf("Offline execution")))
            )

            assertEquals("pdf", WorkspaceDownloadHelper.detectActualExtensionFromContent(misnamedPdf))
            assertEquals("docx", WorkspaceDownloadHelper.detectActualExtensionFromContent(misnamedDocx))
            assertEquals("xlsx", WorkspaceDownloadHelper.detectActualExtensionFromContent(misnamedXlsx))
            assertEquals("pptx", WorkspaceDownloadHelper.detectActualExtensionFromContent(misnamedPptx))

            val pdfExport = WorkspaceDownloadHelper.downloadToDeviceDownloads(context, misnamedPdf).getOrThrow()
            val docxExport = WorkspaceDownloadHelper.downloadToDeviceDownloads(context, misnamedDocx).getOrThrow()
            val xlsxExport = WorkspaceDownloadHelper.downloadToDeviceDownloads(context, misnamedXlsx).getOrThrow()
            val pptxExport = WorkspaceDownloadHelper.downloadToDeviceDownloads(context, misnamedPptx).getOrThrow()

            assertEquals("summary_no_ext.pdf", pdfExport.fileName)
            assertEquals("application/pdf", pdfExport.mimeType)

            assertEquals("memo.docx", docxExport.fileName)
            assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", docxExport.mimeType)

            assertEquals("budget.xlsx", xlsxExport.fileName)
            assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsxExport.mimeType)

            assertEquals("slides.pptx", pptxExport.fileName)
            assertEquals("application/vnd.openxmlformats-officedocument.presentationml.presentation", pptxExport.mimeType)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
