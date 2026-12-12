package com.example.documents

import org.w3c.dom.Element
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

sealed interface WordBlock {
    data class Heading(val text: String, val level: Int = 1) : WordBlock
    data class Paragraph(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val colorHex: String? = null
    ) : WordBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : WordBlock
}

/**
 * Pure-Kotlin OOXML (.docx) generator and reader/editor.
 * Supports headings, formatted paragraphs, tables, and editing paragraphs in existing DOCX files.
 */
class WordDocumentEngine {

    fun createDocx(targetFile: File, title: String, blocks: List<WordBlock>): File {
        targetFile.parentFile?.mkdirs()
        val allBlocks = buildList {
            if (title.isNotBlank()) add(WordBlock.Heading(title, level = 1))
            addAll(blocks)
        }

        ZipOutputStream(FileOutputStream(targetFile)).use { zos ->
            writeEntry(zos, "[Content_Types].xml", CONTENT_TYPES_XML)
            writeEntry(zos, "_rels/.rels", ROOT_RELS_XML)
            writeEntry(zos, "word/_rels/document.xml.rels", DOC_RELS_XML)
            writeEntry(zos, "word/styles.xml", STYLES_XML)
            writeEntry(zos, "word/document.xml", buildDocumentXml(allBlocks))
        }
        return targetFile
    }

    fun readParagraphs(docxFile: File): List<String> {
        require(docxFile.exists() && docxFile.isFile) { "DOCX not found: ${docxFile.name}" }
        ZipFile(docxFile).use { zip ->
            val docEntry = zip.getEntry("word/document.xml")
                ?: throw IllegalStateException("Invalid DOCX archive: missing word/document.xml")
            val xml = zip.getInputStream(docEntry).reader().readText()
            val doc = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
            }.newDocumentBuilder().parse(xml.byteInputStream())
            val paragraphs = mutableListOf<String>()
            val pNodes = doc.getElementsByTagNameNS("*", "p")
            for (i in 0 until pNodes.length) {
                val pEl = pNodes.item(i) as? Element ?: continue
                val tNodes = pEl.getElementsByTagNameNS("*", "t")
                val sb = StringBuilder()
                for (j in 0 until tNodes.length) {
                    sb.append(tNodes.item(j).textContent.orEmpty())
                }
                val text = sb.toString().trim()
                if (text.isNotEmpty()) paragraphs += text
            }
            return paragraphs
        }
    }

    fun appendOrEditDocx(
        docxFile: File,
        appendBlocks: List<WordBlock> = emptyList(),
        replaceText: Pair<String, String>? = null
    ): List<String> {
        val existing = readParagraphs(docxFile).map { p ->
            if (replaceText != null) p.replace(replaceText.first, replaceText.second) else p
        }
        val blocks = existing.mapIndexed { idx, p ->
            if (idx == 0) WordBlock.Heading(p, 1) else WordBlock.Paragraph(p)
        } + appendBlocks
        createDocx(docxFile, title = "", blocks = blocks)
        return readParagraphs(docxFile)
    }

    private fun buildDocumentXml(blocks: List<WordBlock>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>""")
        for (block in blocks) {
            when (block) {
                is WordBlock.Heading -> {
                    val style = if (block.level <= 1) "Heading1" else "Heading2"
                    val size = if (block.level <= 1) "34" else "26"
                    append("""<w:p><w:pPr><w:pStyle w:val="$style"/><w:spacing w:before="180" w:after="100"/></w:pPr>""")
                    append("""<w:r><w:rPr><w:b/><w:color w:val="0B2545"/><w:sz w:val="$size"/></w:rPr>""")
                    append("""<w:t xml:space="preserve">${xmlEscape(block.text)}</w:t></w:r></w:p>""")
                }
                is WordBlock.Paragraph -> {
                    append("""<w:p><w:pPr><w:spacing w:after="120"/></w:pPr><w:r><w:rPr>""")
                    if (block.bold) append("""<w:b/>""")
                    if (block.italic) append("""<w:i/>""")
                    block.colorHex?.let { append("""<w:color w:val="${it.removePrefix("#")}"/>""") }
                    append("""<w:sz w:val="22"/></w:rPr><w:t xml:space="preserve">${xmlEscape(block.text)}</w:t></w:r></w:p>""")
                }
                is WordBlock.Table -> {
                    append("""<w:tbl><w:tblPr><w:tblBorders>""")
                    listOf("top", "left", "bottom", "right", "insideH", "insideV").forEach { edge ->
                        append("""<w:$edge w:val="single" w:sz="6" w:space="0" w:color="CBD5E1"/>""")
                    }
                    append("""</w:tblBorders></w:tblPr>""")
                    // Header row
                    append("""<w:tr>""")
                    block.headers.forEach { header ->
                        append("""<w:tc><w:tcPr><w:shd w:val="clear" w:color="auto" w:fill="0B2545"/></w:tcPr>""")
                        append("""<w:p><w:r><w:rPr><w:b/><w:color w:val="FFFFFF"/><w:sz w:val="20"/></w:rPr><w:t xml:space="preserve">${xmlEscape(header)}</w:t></w:r></w:p></w:tc>""")
                    }
                    append("""</w:tr>""")
                    // Data rows
                    block.rows.forEachIndexed { rIdx, row ->
                        val fill = if (rIdx % 2 == 1) "F1F5F9" else "FFFFFF"
                        append("""<w:tr>""")
                        block.headers.indices.forEach { cIdx ->
                            val cellText = row.getOrNull(cIdx).orEmpty()
                            append("""<w:tc><w:tcPr><w:shd w:val="clear" w:color="auto" w:fill="$fill"/></w:tcPr>""")
                            append("""<w:p><w:r><w:rPr><w:sz w:val="20"/></w:rPr><w:t xml:space="preserve">${xmlEscape(cellText)}</w:t></w:r></w:p></w:tc>""")
                        }
                        append("""</w:tr>""")
                    }
                    append("""</w:tbl><w:p/>""")
                }
            }
        }
        append("""<w:sectPr/></w:body></w:document>""")
    }

    private fun writeEntry(zos: ZipOutputStream, path: String, content: String) {
        zos.putNextEntry(ZipEntry(path))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    private fun xmlEscape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    companion object {
        private const val CONTENT_TYPES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
<Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
</Types>"""

        private const val ROOT_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""

        private const val DOC_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"""

        private const val STYLES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style>
<w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/></w:style>
<w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/></w:style>
</w:styles>"""
    }
}
