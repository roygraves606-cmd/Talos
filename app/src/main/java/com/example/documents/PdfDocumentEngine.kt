package com.example.documents

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.FileOutputStream

data class PdfTableBlock(
    val headers: List<String>,
    val rows: List<List<String>>
)

data class PdfSection(
    val heading: String? = null,
    val paragraphs: List<String> = emptyList(),
    val table: PdfTableBlock? = null
)

/**
 * Combines Android's native PdfDocument for crisp multi-page report/table creation
 * with PDFBox-Android for reading, text extraction, merging, header/footer stamping,
 * and portable PDF creation fallback when native Skia PDF JNI is unavailable.
 */
class PdfDocumentEngine(private val context: Context) {

    @Volatile
    private var pdfBoxInitialized = false

    private fun ensurePdfBox() {
        if (!pdfBoxInitialized) {
            synchronized(this) {
                if (!pdfBoxInitialized) {
                    runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
                    pdfBoxInitialized = true
                }
            }
        }
    }

    fun createPdf(
        targetFile: File,
        title: String,
        subtitle: String? = null,
        headerText: String = "LocalMind AI Workstation",
        footerPrefix: String = "Generated locally on-device",
        sections: List<PdfSection>
    ): File {
        targetFile.parentFile?.mkdirs()
        val nativeResult = runCatching {
            createPdfWithAndroidNative(
                targetFile = targetFile,
                title = title,
                subtitle = subtitle,
                headerText = headerText,
                footerPrefix = footerPrefix,
                sections = sections
            )
        }
        if (nativeResult.isSuccess) return targetFile

        return createPdfWithPdfBox(
            targetFile = targetFile,
            title = title,
            subtitle = subtitle,
            headerText = headerText,
            footerPrefix = footerPrefix,
            sections = sections
        )
    }

    private fun createPdfWithAndroidNative(
        targetFile: File,
        title: String,
        subtitle: String?,
        headerText: String,
        footerPrefix: String,
        sections: List<PdfSection>
    ): File {
        val doc = PdfDocument()
        try {
            val pageWidth = 595 // A4 points
            val pageHeight = 842
            val margin = 44f
            val contentWidth = pageWidth - margin * 2

            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(11, 37, 69)
                textSize = 20f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(75, 95, 125)
                textSize = 11.5f
            }
            val headingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(0, 107, 143)
                textSize = 14f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(25, 35, 52)
                textSize = 10.5f
            }
            val headerFooterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(110, 125, 148)
                textSize = 8.5f
            }
            val tableHeaderBg = Paint().apply { color = Color.rgb(11, 37, 69) }
            val tableHeaderText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 9.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val tableAltBg = Paint().apply { color = Color.rgb(241, 245, 252) }
            val tableBorderPaint = Paint().apply {
                color = Color.rgb(205, 215, 232)
                style = Paint.Style.STROKE
                strokeWidth = 0.8f
            }

            var pageNum = 1
            var pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum).create()
            var page = doc.startPage(pageInfo)
            var canvas: Canvas = page.canvas
            var y = margin + 18f

            fun drawHeaderAndFooter(c: Canvas, pNum: Int) {
                c.drawText(headerText, margin, 26f, headerFooterPaint)
                c.drawLine(margin, 32f, pageWidth - margin, 32f, tableBorderPaint)
                c.drawLine(margin, pageHeight - 36f, pageWidth - margin, pageHeight - 36f, tableBorderPaint)
                c.drawText(footerPrefix, margin, pageHeight - 20f, headerFooterPaint)
                c.drawText("Page $pNum", pageWidth - margin - 38f, pageHeight - 20f, headerFooterPaint)
            }

            fun startNewPage() {
                doc.finishPage(page)
                pageNum++
                pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum).create()
                page = doc.startPage(pageInfo)
                canvas = page.canvas
                drawHeaderAndFooter(canvas, pageNum)
                y = margin + 18f
            }

            fun ensureSpace(needed: Float) {
                if (y + needed > pageHeight - 54f) {
                    startNewPage()
                }
            }

            drawHeaderAndFooter(canvas, pageNum)
            canvas.drawText(title, margin, y, titlePaint)
            y += 20f
            if (!subtitle.isNullOrBlank()) {
                canvas.drawText(subtitle, margin, y, subtitlePaint)
                y += 18f
            }
            y += 8f

            for (section in sections) {
                if (!section.heading.isNullOrBlank()) {
                    ensureSpace(26f)
                    canvas.drawText(section.heading, margin, y, headingPaint)
                    y += 18f
                }
                for (para in section.paragraphs) {
                    val lines = wrapText(para, bodyPaint, contentWidth)
                    for (line in lines) {
                        ensureSpace(15f)
                        canvas.drawText(line, margin, y, bodyPaint)
                        y += 14.5f
                    }
                    y += 6f
                }
                section.table?.let { table ->
                    val cols = table.headers.size.coerceAtLeast(1)
                    val colW = contentWidth / cols
                    val rowH = 22f

                    fun drawTableHeader() {
                        ensureSpace(rowH + 4f)
                        canvas.drawRect(margin, y, margin + contentWidth, y + rowH, tableHeaderBg)
                        table.headers.forEachIndexed { idx, h ->
                            val cellText = ellipsize(h, tableHeaderText, colW - 8f)
                            canvas.drawText(cellText, margin + idx * colW + 4f, y + 14.5f, tableHeaderText)
                        }
                        y += rowH
                    }

                    drawTableHeader()
                    table.rows.forEachIndexed { rIdx, row ->
                        if (y + rowH > pageHeight - 54f) {
                            startNewPage()
                            drawTableHeader()
                        }
                        if (rIdx % 2 == 1) {
                            canvas.drawRect(margin, y, margin + contentWidth, y + rowH, tableAltBg)
                        }
                        canvas.drawRect(margin, y, margin + contentWidth, y + rowH, tableBorderPaint)
                        for (cIdx in 0 until cols) {
                            val txt = row.getOrNull(cIdx).orEmpty()
                            val clipped = ellipsize(txt, bodyPaint, colW - 8f)
                            canvas.drawText(clipped, margin + cIdx * colW + 4f, y + 14.5f, bodyPaint)
                        }
                        y += rowH
                    }
                    y += 12f
                }
            }

            doc.finishPage(page)
            FileOutputStream(targetFile).use { fos -> doc.writeTo(fos) }
            return targetFile
        } finally {
            runCatching { doc.close() }
        }
    }

    private fun createPdfWithPdfBox(
        targetFile: File,
        title: String,
        subtitle: String?,
        headerText: String,
        footerPrefix: String,
        sections: List<PdfSection>
    ): File {
        ensurePdfBox()
        val margin = 44f
        val pageWidth = PDRectangle.A4.width
        val pageHeight = PDRectangle.A4.height
        val usableWidth = pageWidth - margin * 2

        PDDocument().use { doc ->
            var pageNum = 1
            var page = PDPage(PDRectangle.A4).also { doc.addPage(it) }
            var cs = PDPageContentStream(doc, page)
            var y = pageHeight - margin - 20f

            fun safePdfText(s: String): String = buildString {
                for (ch in s) {
                    append(if (ch.code in 32..126) ch else ' ')
                }
            }

            fun drawHeaderFooter(pNum: Int) {
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 8.5f)
                cs.newLineAtOffset(margin, pageHeight - 26f)
                cs.showText(safePdfText(headerText))
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 8.5f)
                cs.newLineAtOffset(margin, 22f)
                cs.showText(safePdfText("$footerPrefix  |  Page $pNum"))
                cs.endText()
            }

            fun nextPage() {
                cs.close()
                pageNum++
                page = PDPage(PDRectangle.A4).also { doc.addPage(it) }
                cs = PDPageContentStream(doc, page)
                drawHeaderFooter(pageNum)
                y = pageHeight - margin - 20f
            }

            fun ensureSpace(needed: Float) {
                if (y - needed < 52f) nextPage()
            }

            fun drawLine(text: String, font: PDType1Font, size: Float, leading: Float) {
                ensureSpace(leading)
                cs.beginText()
                cs.setFont(font, size)
                cs.newLineAtOffset(margin, y)
                cs.showText(safePdfText(text))
                cs.endText()
                y -= leading
            }

            drawHeaderFooter(pageNum)
            drawLine(title, PDType1Font.HELVETICA_BOLD, 18f, 24f)
            if (!subtitle.isNullOrBlank()) {
                drawLine(subtitle, PDType1Font.HELVETICA, 11f, 18f)
            }
            y -= 6f

            for (section in sections) {
                if (!section.heading.isNullOrBlank()) {
                    drawLine(section.heading, PDType1Font.HELVETICA_BOLD, 13f, 20f)
                }
                for (para in section.paragraphs) {
                    val approxCharsPerLine = (usableWidth / 5.6f).toInt().coerceAtLeast(30)
                    para.split("\n").forEach { raw ->
                        var remaining = raw.trim()
                        if (remaining.isEmpty()) {
                            y -= 8f
                        } else {
                            while (remaining.isNotEmpty()) {
                                val chunk = if (remaining.length <= approxCharsPerLine) {
                                    remaining.also { remaining = "" }
                                } else {
                                    val splitAt = remaining.lastIndexOf(' ', approxCharsPerLine)
                                        .takeIf { it > 10 } ?: approxCharsPerLine
                                    val part = remaining.substring(0, splitAt)
                                    remaining = remaining.substring(splitAt).trimStart()
                                    part
                                }
                                drawLine(chunk, PDType1Font.HELVETICA, 10.5f, 14.5f)
                            }
                        }
                    }
                    y -= 4f
                }
                section.table?.let { table ->
                    val colCount = table.headers.size.coerceAtLeast(1)
                    val colChars = (85 / colCount).coerceAtLeast(10)
                    val headerRow = table.headers.joinToString(" | ") { it.take(colChars).padEnd(colChars) }
                    drawLine(headerRow, PDType1Font.COURIER_BOLD, 8.5f, 14f)
                    table.rows.forEach { row ->
                        val line = (0 until colCount).joinToString(" | ") { idx ->
                            row.getOrNull(idx).orEmpty().take(colChars).padEnd(colChars)
                        }
                        drawLine(line, PDType1Font.COURIER, 8.5f, 13f)
                    }
                    y -= 8f
                }
            }
            cs.close()
            doc.save(targetFile)
        }
        return targetFile
    }

    fun extractText(pdfFile: File): String {
        require(pdfFile.exists() && pdfFile.isFile) { "PDF not found: ${pdfFile.name}" }
        ensurePdfBox()
        return PDDocument.load(pdfFile).use { doc ->
            PDFTextStripper().getText(doc).trim()
        }
    }

    fun mergePdfs(inputFiles: List<File>, outputFile: File): File {
        require(inputFiles.isNotEmpty()) { "Provide at least one PDF to merge." }
        ensurePdfBox()
        outputFile.parentFile?.mkdirs()
        val merger = PDFMergerUtility()
        merger.destinationFileName = outputFile.absolutePath
        inputFiles.forEach { f ->
            require(f.exists() && f.isFile) { "Missing PDF file: ${f.name}" }
            merger.addSource(f)
        }
        merger.mergeDocuments(null)
        return outputFile
    }

    fun addHeaderFooterToPdf(
        inputFile: File,
        outputFile: File,
        headerText: String,
        footerText: String
    ): File {
        require(inputFile.exists() && inputFile.isFile) { "PDF not found: ${inputFile.name}" }
        ensurePdfBox()
        outputFile.parentFile?.mkdirs()
        PDDocument.load(inputFile).use { doc ->
            val total = doc.numberOfPages
            for (i in 0 until total) {
                val page = doc.getPage(i)
                val box = page.mediaBox
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    cs.setFont(PDType1Font.HELVETICA, 9f)
                    if (headerText.isNotBlank()) {
                        cs.beginText()
                        cs.newLineAtOffset(40f, box.height - 26f)
                        cs.showText(headerText)
                        cs.endText()
                    }
                    val fullFooter = "$footerText  |  Page ${i + 1} of $total"
                    cs.beginText()
                    cs.newLineAtOffset(40f, 20f)
                    cs.showText(fullFooter)
                    cs.endText()
                }
            }
            doc.save(outputFile)
        }
        return outputFile
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float): List<String> {
        val out = mutableListOf<String>()
        for (rawLine in text.split("\n")) {
            val words = rawLine.split(" ")
            var line = ""
            for (word in words) {
                val test = if (line.isEmpty()) word else "$line $word"
                if (paint.measureText(test) <= maxWidth) {
                    line = test
                } else {
                    if (line.isNotEmpty()) out += line
                    line = word
                }
            }
            out += line
        }
        return out
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var trimmed = text
        while (trimmed.isNotEmpty() && paint.measureText("$trimmed...") > maxWidth) {
            trimmed = trimmed.dropLast(1)
        }
        return if (trimmed.isEmpty()) text.take(3) else "$trimmed..."
    }
}
