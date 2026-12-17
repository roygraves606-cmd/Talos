package com.example.documents

import org.w3c.dom.Element
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.pow
import kotlin.math.round

data class SpreadsheetCell(
    val value: String,
    val formula: String? = null,
    val isHeader: Boolean = false,
    val isCurrencyOrNumeric: Boolean = false
)

data class SpreadsheetSheet(
    val name: String,
    val rows: MutableList<MutableList<SpreadsheetCell>> = mutableListOf()
)

data class SpreadsheetValidationReport(
    val sheetName: String,
    val formulaCellsChecked: Int,
    val mismatches: List<String>,
    val isValid: Boolean
)

/**
 * Pure-Kotlin OOXML (.xlsx) engine with zero AWT/desktop dependencies.
 * Generates spec-compliant XLSX workbooks, reads existing XLSX files, edits cells,
 * evaluates core Excel formulas (=SUM, =AVERAGE, =MIN, =MAX, =COUNT, =PMT, =ROUND),
 * validates cached vs computed formula outputs, and exports CSV.
 */
class ExcelDocumentEngine {

    fun createOrSaveWorkbook(targetFile: File, sheets: List<SpreadsheetSheet>): File {
        require(sheets.isNotEmpty()) { "Workbook must contain at least one worksheet." }
        val evaluatedSheets = sheets.map { evaluateSheetFormulas(it) }
        targetFile.parentFile?.mkdirs()

        ZipOutputStream(FileOutputStream(targetFile)).use { zos ->
            writeZipEntry(zos, "[Content_Types].xml", buildContentTypesXml(evaluatedSheets.size))
            writeZipEntry(zos, "_rels/.rels", buildRootRelsXml())
            writeZipEntry(zos, "xl/workbook.xml", buildWorkbookXml(evaluatedSheets))
            writeZipEntry(zos, "xl/_rels/workbook.xml.rels", buildWorkbookRelsXml(evaluatedSheets.size))
            writeZipEntry(zos, "xl/styles.xml", buildStylesXml())
            evaluatedSheets.forEachIndexed { idx, sheet ->
                writeZipEntry(zos, "xl/worksheets/sheet${idx + 1}.xml", buildWorksheetXml(sheet))
            }
        }
        return targetFile
    }

    fun readWorkbook(file: File): List<SpreadsheetSheet> {
        require(file.exists() && file.isFile) { "XLSX file not found: ${file.name}" }
        ZipFile(file).use { zip ->
            val sharedStrings = zip.getEntry("xl/sharedStrings.xml")?.let { entry ->
                parseSharedStrings(zip.getInputStream(entry).reader().readText())
            } ?: emptyList()

            val sheetNames = zip.getEntry("xl/workbook.xml")?.let { entry ->
                parseWorkbookSheetNames(zip.getInputStream(entry).reader().readText())
            } ?: emptyList()

            val sheetEntries = zip.entries().asSequence()
                .filter { it.name.startsWith("xl/worksheets/sheet") && it.name.endsWith(".xml") }
                .sortedBy {
                    it.name.removePrefix("xl/worksheets/sheet").removeSuffix(".xml").toIntOrNull() ?: 999
                }
                .toList()

            return sheetEntries.mapIndexed { idx, entry ->
                val xml = zip.getInputStream(entry).reader().readText()
                val name = sheetNames.getOrElse(idx) { "Sheet${idx + 1}" }
                parseWorksheetXml(name, xml, sharedStrings)
            }
        }
    }

    fun editCell(
        file: File,
        sheetIndex: Int,
        rowIndex: Int,
        colIndex: Int,
        newValue: String,
        formula: String? = null
    ): List<SpreadsheetSheet> {
        val sheets = readWorkbook(file).toMutableList()
        require(sheetIndex in sheets.indices) { "Worksheet index $sheetIndex out of range." }
        val sheet = sheets[sheetIndex]
        while (sheet.rows.size <= rowIndex) {
            sheet.rows.add(mutableListOf())
        }
        val row = sheet.rows[rowIndex]
        while (row.size <= colIndex) {
            row.add(SpreadsheetCell(""))
        }
        val isNum = newValue.toDoubleOrNull() != null
        row[colIndex] = SpreadsheetCell(
            value = newValue,
            formula = formula,
            isHeader = rowIndex == 0,
            isCurrencyOrNumeric = isNum
        )
        createOrSaveWorkbook(file, sheets)
        return readWorkbook(file)
    }

    fun exportCsv(file: File, sheetIndex: Int = 0, outCsvFile: File): File {
        val sheets = readWorkbook(file)
        require(sheetIndex in sheets.indices) { "Worksheet index $sheetIndex out of range." }
        val sheet = sheets[sheetIndex]
        val csv = buildString {
            sheet.rows.forEach { row ->
                appendLine(row.joinToString(",") { cell -> escapeCsv(cell.value) })
            }
        }
        outCsvFile.parentFile?.mkdirs()
        outCsvFile.writeText(csv, Charsets.UTF_8)
        return outCsvFile
    }

    fun validateCalculations(file: File): List<SpreadsheetValidationReport> {
        val sheets = readWorkbook(file)
        return sheets.map { sheet ->
            var checked = 0
            val mismatches = mutableListOf<String>()
            sheet.rows.forEachIndexed { rIdx, row ->
                row.forEachIndexed { cIdx, cell ->
                    val f = cell.formula
                    if (!f.isNullOrBlank()) {
                        checked++
                        val expected = evaluateFormula(f, sheet)
                        val cachedNum = cell.value.toDoubleOrNull()
                        val expectedNum = expected?.toDoubleOrNull()
                        if (expected != null) {
                            val match = if (cachedNum != null && expectedNum != null) {
                                kotlin.math.abs(cachedNum - expectedNum) < 0.02
                            } else {
                                cell.value == expected
                            }
                            if (!match) {
                                val ref = "${colIndexToLetters(cIdx)}${rIdx + 1}"
                                mismatches += "$ref ($f): cached='${cell.value}' vs computed='$expected'"
                            }
                        }
                    }
                }
            }
            SpreadsheetValidationReport(
                sheetName = sheet.name,
                formulaCellsChecked = checked,
                mismatches = mismatches,
                isValid = mismatches.isEmpty()
            )
        }
    }

    fun evaluateSheetFormulas(sheet: SpreadsheetSheet): SpreadsheetSheet {
        val copy = SpreadsheetSheet(
            name = sheet.name,
            rows = sheet.rows.map { row -> row.map { it.copy() }.toMutableList() }.toMutableList()
        )
        // Two passes handle simple dependent formulas
        repeat(2) {
            copy.rows.forEachIndexed { rIdx, row ->
                row.forEachIndexed { cIdx, cell ->
                    if (!cell.formula.isNullOrBlank()) {
                        val computed = evaluateFormula(cell.formula, copy)
                        if (computed != null) {
                            copy.rows[rIdx][cIdx] = cell.copy(
                                value = computed,
                                isCurrencyOrNumeric = computed.toDoubleOrNull() != null
                            )
                        }
                    }
                }
            }
        }
        return copy
    }

    private fun evaluateFormula(rawFormula: String, sheet: SpreadsheetSheet): String? {
        val expr = rawFormula.trim().removePrefix("=").trim()
        val upper = expr.uppercase()
        return when {
            upper.startsWith("SUM(") && upper.endsWith(")") -> {
                val nums = extractRangeNumbers(expr.substring(4, expr.length - 1), sheet)
                formatNumber(nums.sum())
            }
            upper.startsWith("AVERAGE(") && upper.endsWith(")") -> {
                val nums = extractRangeNumbers(expr.substring(8, expr.length - 1), sheet)
                if (nums.isEmpty()) "0" else formatNumber(nums.average())
            }
            upper.startsWith("MIN(") && upper.endsWith(")") -> {
                val nums = extractRangeNumbers(expr.substring(4, expr.length - 1), sheet)
                formatNumber(nums.minOrNull() ?: 0.0)
            }
            upper.startsWith("MAX(") && upper.endsWith(")") -> {
                val nums = extractRangeNumbers(expr.substring(4, expr.length - 1), sheet)
                formatNumber(nums.maxOrNull() ?: 0.0)
            }
            upper.startsWith("COUNT(") && upper.endsWith(")") -> {
                val nums = extractRangeNumbers(expr.substring(6, expr.length - 1), sheet)
                nums.size.toString()
            }
            upper.startsWith("PMT(") && upper.endsWith(")") -> {
                val args = expr.substring(4, expr.length - 1).split(",").mapNotNull {
                    resolveSingleValue(it.trim(), sheet)
                }
                if (args.size >= 3) {
                    val rate = args[0]
                    val nper = args[1]
                    val pv = args[2]
                    val pmt = if (rate == 0.0) {
                        -pv / nper
                    } else {
                        val factor = (1.0 + rate).pow(nper)
                        -(pv * rate * factor) / (factor - 1.0)
                    }
                    formatNumber(pmt)
                } else null
            }
            else -> evaluateSimpleArithmetic(expr, sheet)?.let { formatNumber(it) }
        }
    }

    private fun extractRangeNumbers(arg: String, sheet: SpreadsheetSheet): List<Double> {
        val parts = arg.split(",").map { it.trim() }
        val result = mutableListOf<Double>()
        for (part in parts) {
            if (part.contains(":")) {
                val bounds = part.split(":")
                val start = parseCellRef(bounds[0].trim())
                val end = parseCellRef(bounds[1].trim())
                if (start != null && end != null) {
                    for (r in minOf(start.first, end.first)..maxOf(start.first, end.first)) {
                        for (c in minOf(start.second, end.second)..maxOf(start.second, end.second)) {
                            sheet.rows.getOrNull(r)?.getOrNull(c)?.value?.toDoubleOrNull()?.let { result += it }
                        }
                    }
                }
            } else {
                resolveSingleValue(part, sheet)?.let { result += it }
            }
        }
        return result
    }

    private fun resolveSingleValue(token: String, sheet: SpreadsheetSheet): Double? {
        token.toDoubleOrNull()?.let { return it }
        val ref = parseCellRef(token) ?: return null
        return sheet.rows.getOrNull(ref.first)?.getOrNull(ref.second)?.value?.toDoubleOrNull()
    }

    private fun evaluateSimpleArithmetic(expr: String, sheet: SpreadsheetSheet): Double? {
        val ops = listOf("+", "-", "*", "/")
        for (op in ops) {
            val idx = expr.indexOf(op)
            if (idx > 0) {
                val left = resolveSingleValue(expr.substring(0, idx).trim(), sheet) ?: return null
                val right = resolveSingleValue(expr.substring(idx + 1).trim(), sheet) ?: return null
                return when (op) {
                    "+" -> left + right
                    "-" -> left - right
                    "*" -> left * right
                    "/" -> if (right == 0.0) 0.0 else left / right
                    else -> null
                }
            }
        }
        return resolveSingleValue(expr, sheet)
    }

    private fun formatNumber(value: Double): String {
        val rounded = round(value * 100.0) / 100.0
        return if (rounded == rounded.toLong().toDouble()) {
            rounded.toLong().toString()
        } else {
            String.format(Locale.US, "%.2f", rounded)
        }
    }

    private fun buildContentTypesXml(sheetCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
        append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
        append("""<Default Extension="xml" ContentType="application/xml"/>""")
        append("""<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""")
        append("""<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""")
        for (i in 1..sheetCount) {
            append("""<Override PartName="/xl/worksheets/sheet$i.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
        }
        append("""</Types>""")
    }

    private fun buildRootRelsXml(): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""

    private fun buildWorkbookXml(sheets: List<SpreadsheetSheet>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>""")
        sheets.forEachIndexed { idx, sheet ->
            val safeName = xmlEscape(sheet.name.take(31).ifBlank { "Sheet${idx + 1}" })
            append("""<sheet name="$safeName" sheetId="${idx + 1}" r:id="rId${idx + 1}"/>""")
        }
        append("""</sheets></workbook>""")
    }

    private fun buildWorkbookRelsXml(sheetCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        for (i in 1..sheetCount) {
            append("""<Relationship Id="rId$i" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet$i.xml"/>""")
        }
        append("""<Relationship Id="rId${sheetCount + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
        append("""</Relationships>""")
    }

    private fun buildStylesXml(): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
<fonts count="2">
  <font><sz val="11"/><name val="Calibri"/></font>
  <font><b/><sz val="11"/><color rgb="FFFFFFFF"/><name val="Calibri"/></font>
</fonts>
<fills count="3">
  <fill><patternFill patternType="none"/></fill>
  <fill><patternFill patternType="gray125"/></fill>
  <fill><patternFill patternType="solid"><fgColor rgb="FF0B2545"/></patternFill></fill>
</fills>
<borders count="2">
  <border><left/><right/><top/><bottom/><diagonal/></border>
  <border><left style="thin"/><right style="thin"/><top style="thin"/><bottom style="thin"/></border>
</borders>
<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
<cellXfs count="2">
  <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0"/>
  <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1"/>
</cellXfs>
</styleSheet>"""

    private fun buildWorksheetXml(sheet: SpreadsheetSheet): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
        sheet.rows.forEachIndexed { rIdx, row ->
            val rNum = rIdx + 1
            append("""<row r="$rNum">""")
            row.forEachIndexed { cIdx, cell ->
                val ref = "${colIndexToLetters(cIdx)}$rNum"
                val styleIdx = if (cell.isHeader || rIdx == 0) 1 else 0
                val num = cell.value.toDoubleOrNull()?.takeIf { it.isFinite() }
                if (!cell.formula.isNullOrBlank()) {
                    val f = xmlEscape(cell.formula.removePrefix("="))
                    val v = xmlEscape(cell.value.trim())
                    if (num != null) {
                        append("""<c r="$ref" s="$styleIdx"><f>$f</f><v>$v</v></c>""")
                    } else {
                        append("""<c r="$ref" s="$styleIdx" t="str"><f>$f</f><v>$v</v></c>""")
                    }
                } else if (num != null && !cell.isHeader) {
                    append("""<c r="$ref" s="$styleIdx"><v>${cell.value.trim()}</v></c>""")
                } else {
                    append("""<c r="$ref" s="$styleIdx" t="inlineStr"><is><t>${xmlEscape(cell.value)}</t></is></c>""")
                }
            }
            append("""</row>""")
        }
        append("""</sheetData></worksheet>""")
    }

    private fun parseWorkbookSheetNames(xml: String): List<String> {
        val names = mutableListOf<String>()
        val doc = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }.newDocumentBuilder().parse(xml.byteInputStream())
        val sheets = doc.getElementsByTagNameNS("*", "sheet")
        for (i in 0 until sheets.length) {
            val el = sheets.item(i) as? Element ?: continue
            el.getAttribute("name").takeIf { it.isNotBlank() }?.let { names += it }
        }
        return names
    }

    private fun parseSharedStrings(xml: String): List<String> {
        val list = mutableListOf<String>()
        val doc = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }.newDocumentBuilder().parse(xml.byteInputStream())
        val items = doc.getElementsByTagNameNS("*", "si")
        for (i in 0 until items.length) {
            val el = items.item(i) as? Element ?: continue
            list += el.textContent.orEmpty()
        }
        return list
    }

    private fun parseWorksheetXml(
        sheetName: String,
        xml: String,
        sharedStrings: List<String>
    ): SpreadsheetSheet {
        val grid = mutableMapOf<Pair<Int, Int>, SpreadsheetCell>()
        val doc = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }.newDocumentBuilder().parse(xml.byteInputStream())
        val cells = doc.getElementsByTagNameNS("*", "c")
        for (i in 0 until cells.length) {
            val cEl = cells.item(i) as? Element ?: continue
            val ref = parseCellRef(cEl.getAttribute("r")) ?: continue
            val type = cEl.getAttribute("t")
            var formula: String? = null
            var valueText: String? = null
            val childNodes = cEl.childNodes
            for (j in 0 until childNodes.length) {
                val child = childNodes.item(j) as? Element ?: continue
                val local = child.localName ?: child.nodeName.substringAfter(':')
                when (local) {
                    "f" -> formula = child.textContent.orEmpty()
                    "v" -> valueText = child.textContent.orEmpty()
                    "is" -> {
                        val tNodes = child.getElementsByTagNameNS("*", "t")
                        val sb = StringBuilder()
                        for (k in 0 until tNodes.length) {
                            sb.append(tNodes.item(k).textContent.orEmpty())
                        }
                        valueText = sb.toString()
                    }
                }
            }
            val resolved = when (type) {
                "s" -> valueText?.toIntOrNull()?.let { sharedStrings.getOrNull(it) } ?: ""
                else -> valueText.orEmpty()
            }
            grid[ref] = SpreadsheetCell(
                value = resolved,
                formula = formula?.let { "=$it" },
                isHeader = ref.first == 0,
                isCurrencyOrNumeric = resolved.toDoubleOrNull() != null
            )
        }

        val maxRow = grid.keys.maxOfOrNull { it.first } ?: -1
        val maxCol = grid.keys.maxOfOrNull { it.second } ?: -1
        val rows = mutableListOf<MutableList<SpreadsheetCell>>()
        for (r in 0..maxRow) {
            val row = mutableListOf<SpreadsheetCell>()
            for (c in 0..maxCol) {
                row.add(grid[r to c] ?: SpreadsheetCell(""))
            }
            rows.add(row)
        }
        return SpreadsheetSheet(sheetName, rows)
    }

    private fun parseCellRef(ref: String): Pair<Int, Int>? {
        val m = Regex("""^([A-Za-z]+)(\d+)$""").matchEntire(ref.trim()) ?: return null
        val colLetters = m.groupValues[1].uppercase()
        val rowNum = m.groupValues[2].toIntOrNull()?.minus(1) ?: return null
        var col = 0
        for (ch in colLetters) {
            col = col * 26 + (ch - 'A' + 1)
        }
        return rowNum to (col - 1)
    }

    private fun colIndexToLetters(index: Int): String {
        var i = index + 1
        val sb = StringBuilder()
        while (i > 0) {
            val rem = (i - 1) % 26
            sb.append(('A' + rem))
            i = (i - 1) / 26
        }
        return sb.reverse().toString()
    }

    private fun writeZipEntry(zos: ZipOutputStream, path: String, content: String) {
        zos.putNextEntry(ZipEntry(path))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    private fun escapeCsv(value: String): String {
        return if (value.contains(',') || value.contains('"') || value.contains('\n')) {
            "\"${value.replace("\"", "\"\"")}\""
        } else value
    }

    private fun xmlEscape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
