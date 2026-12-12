package com.example.documents

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class PresentationTheme(
    val bgHex: String,
    val titleHex: String,
    val bodyHex: String,
    val accentHex: String
) {
    MIDNIGHT_TECH("0B132B", "00D4FF", "EAF1FF", "2EF2AA"),
    EXECUTIVE_LIGHT("F8FAFC", "0B2545", "1E293B", "006B8F"),
    EMERALD_CLEAN("071E18", "2EF2AA", "E6FAF2", "00D4FF")
}

data class SlideTable(
    val headers: List<String>,
    val rows: List<List<String>>
)

data class PresentationSlide(
    val title: String,
    val bullets: List<String> = emptyList(),
    val table: SlideTable? = null,
    val imageFile: File? = null
)

/**
 * Pure-Kotlin OOXML (.pptx) presentation generator.
 * Creates multi-slide PowerPoint decks with themes, text bullets, structured tables, and images.
 */
class PowerPointDocumentEngine {

    fun createPptx(
        targetFile: File,
        slides: List<PresentationSlide>,
        theme: PresentationTheme = PresentationTheme.MIDNIGHT_TECH
    ): File {
        require(slides.isNotEmpty()) { "Presentation must contain at least one slide." }
        targetFile.parentFile?.mkdirs()

        val mediaItems = mutableListOf<Pair<String, ByteArray>>()
        val slideImageRefs = mutableMapOf<Int, String>()
        slides.forEachIndexed { idx, slide ->
            val img = slide.imageFile
            if (img != null && img.exists() && img.isFile) {
                val ext = img.extension.lowercase().let { if (it == "png") "png" else "jpeg" }
                val mediaName = "image${mediaItems.size + 1}.$ext"
                mediaItems += mediaName to img.readBytes()
                slideImageRefs[idx] = mediaName
            }
        }

        ZipOutputStream(FileOutputStream(targetFile)).use { zos ->
            writeEntry(zos, "[Content_Types].xml", buildContentTypesXml(slides.size, mediaItems))
            writeEntry(zos, "_rels/.rels", ROOT_RELS_XML)
            writeEntry(zos, "ppt/presentation.xml", buildPresentationXml(slides.size))
            writeEntry(zos, "ppt/_rels/presentation.xml.rels", buildPresentationRelsXml(slides.size))
            writeEntry(zos, "ppt/slideLayouts/slideLayout1.xml", SLIDE_LAYOUT_XML)
            writeEntry(zos, "ppt/slideLayouts/_rels/slideLayout1.xml.rels", SLIDE_LAYOUT_RELS_XML)
            writeEntry(zos, "ppt/slideMasters/slideMaster1.xml", SLIDE_MASTER_XML)
            writeEntry(zos, "ppt/slideMasters/_rels/slideMaster1.xml.rels", SLIDE_MASTER_RELS_XML)

            mediaItems.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry("ppt/media/$name"))
                zos.write(bytes)
                zos.closeEntry()
            }

            slides.forEachIndexed { idx, slide ->
                val num = idx + 1
                val imgName = slideImageRefs[idx]
                writeEntry(zos, "ppt/slides/slide$num.xml", buildSlideXml(slide, theme, imgName != null))
                writeEntry(zos, "ppt/slides/_rels/slide$num.xml.rels", buildSlideRelsXml(imgName))
            }
        }
        return targetFile
    }

    private fun buildContentTypesXml(slideCount: Int, media: List<Pair<String, ByteArray>>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
        append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
        append("""<Default Extension="xml" ContentType="application/xml"/>""")
        if (media.any { it.first.endsWith(".png") }) {
            append("""<Default Extension="png" ContentType="image/png"/>""")
        }
        if (media.any { it.first.endsWith(".jpeg") }) {
            append("""<Default Extension="jpeg" ContentType="image/jpeg"/>""")
        }
        append("""<Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>""")
        append("""<Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>""")
        append("""<Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>""")
        for (i in 1..slideCount) {
            append("""<Override PartName="/ppt/slides/slide$i.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>""")
        }
        append("""</Types>""")
    }

    private fun buildPresentationXml(slideCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">""")
        append("""<p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rIdMaster"/></p:sldMasterIdLst><p:sldIdLst>""")
        for (i in 1..slideCount) {
            append("""<p:sldId id="${255 + i}" r:id="rId$i"/>""")
        }
        append("""</p:sldIdLst><p:sldSz cx="12192000" cy="6858000" type="screen16x9"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>""")
    }

    private fun buildPresentationRelsXml(slideCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        append("""<Relationship Id="rIdMaster" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>""")
        for (i in 1..slideCount) {
            append("""<Relationship Id="rId$i" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide$i.xml"/>""")
        }
        append("""</Relationships>""")
    }

    private fun buildSlideRelsXml(mediaName: String?): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        append("""<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>""")
        if (mediaName != null) {
            append("""<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/$mediaName"/>""")
        }
        append("""</Relationships>""")
    }

    private fun buildSlideXml(slide: PresentationSlide, theme: PresentationTheme, hasImage: Boolean): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">""")
        append("""<p:cSld><p:bg><p:bgPr><a:solidFill><a:srgbClr val="${theme.bgHex}"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>""")
        append("""<p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>""")

        // Title Shape
        append("""<p:sp><p:nvSpPr><p:cNvPr id="2" name="Title"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>""")
        append("""<p:spPr><a:xfrm><a:off x="685800" y="457200"/><a:ext cx="10820400" cy="914400"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr>""")
        append("""<p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr lang="en-US" sz="3200" b="1"><a:solidFill><a:srgbClr val="${theme.titleHex}"/></a:solidFill></a:rPr><a:t>${xmlEscape(slide.title)}</a:t></a:r></a:p></p:txBody></p:sp>""")

        // Bullets Body Shape
        val bodyWidth = if (hasImage) 6400800 else 10820400
        val bodyHeight = if (slide.table != null) 2200000 else 4500000
        if (slide.bullets.isNotEmpty()) {
            append("""<p:sp><p:nvSpPr><p:cNvPr id="3" name="Bullets"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>""")
            append("""<p:spPr><a:xfrm><a:off x="685800" y="1524000"/><a:ext cx="$bodyWidth" cy="$bodyHeight"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr>""")
            append("""<p:txBody><a:bodyPr wrap="square"/><a:lstStyle/>""")
            slide.bullets.forEach { bullet ->
                append("""<a:p><a:pPr marL="342900" indent="-228600"><a:buChar char="•"/></a:pPr><a:r><a:rPr lang="en-US" sz="2000"><a:solidFill><a:srgbClr val="${theme.bodyHex}"/></a:solidFill></a:rPr><a:t>${xmlEscape(bullet)}</a:t></a:r></a:p>""")
            }
            append("""</p:txBody></p:sp>""")
        }

        // Optional Image
        if (hasImage) {
            append("""<p:pic><p:nvPicPr><p:cNvPr id="4" name="SlideImage"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr>""")
            append("""<p:blipFill><a:blip r:embed="rId2"/><a:stretch><a:fillRect/></a:stretch></p:blipFill>""")
            append("""<p:spPr><a:xfrm><a:off x="7400000" y="1524000"/><a:ext cx="4100000" cy="3000000"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic>""")
        }

        // Optional Table
        slide.table?.let { tbl ->
            val tblY = if (slide.bullets.isNotEmpty()) 3850000 else 1600000
            val cols = tbl.headers.size.coerceAtLeast(1)
            val colW = 10820400 / cols
            append("""<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="5" name="Table"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>""")
            append("""<p:xfrm><a:off x="685800" y="$tblY"/><a:ext cx="10820400" cy="2400000"/></p:xfrm>""")
            append("""<a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/table"><a:tbl><a:tblPr/><a:tblGrid>""")
            repeat(cols) { append("""<a:gridCol w="$colW"/>""") }
            append("""</a:tblGrid>""")
            append("""<a:tr h="370840">""")
            tbl.headers.forEach { h ->
                append("""<a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr lang="en-US" sz="1400" b="1"><a:solidFill><a:srgbClr val="0B132B"/></a:solidFill></a:rPr><a:t>${xmlEscape(h)}</a:t></a:r></a:p></a:txBody><a:tcPr><a:solidFill><a:srgbClr val="${theme.accentHex}"/></a:solidFill></a:tcPr></a:tc>""")
            }
            append("""</a:tr>""")
            tbl.rows.forEach { row ->
                append("""<a:tr h="340000">""")
                for (c in 0 until cols) {
                    val v = row.getOrNull(c).orEmpty()
                    append("""<a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr lang="en-US" sz="1300"><a:solidFill><a:srgbClr val="${theme.bodyHex}"/></a:solidFill></a:rPr><a:t>${xmlEscape(v)}</a:t></a:r></a:p></a:txBody><a:tcPr><a:solidFill><a:srgbClr val="17233E"/></a:solidFill></a:tcPr></a:tc>""")
                }
                append("""</a:tr>""")
            }
            append("""</a:tbl></a:graphicData></a:graphic></p:graphicFrame>""")
        }

        append("""</p:spTree></p:cSld></p:sld>""")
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
        private const val ROOT_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
</Relationships>"""

        private const val SLIDE_LAYOUT_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" type="blank">
<p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld></p:sldLayout>"""

        private const val SLIDE_LAYOUT_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
</Relationships>"""

        private const val SLIDE_MASTER_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldMaster xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
<p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/></p:spTree></p:cSld>
<p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst></p:sldMaster>"""

        private const val SLIDE_MASTER_RELS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
</Relationships>"""
    }
}
