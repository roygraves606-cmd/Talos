package com.example.mcp

import com.example.documents.DocumentTemplateEngine
import com.example.documents.DocumentTemplateType
import com.example.documents.ExcelDocumentEngine
import com.example.documents.PdfDocumentEngine
import com.example.documents.PdfSection
import com.example.documents.PdfTableBlock
import com.example.documents.PowerPointDocumentEngine
import com.example.documents.PresentationSlide
import com.example.documents.PresentationTheme
import com.example.documents.SlideTable
import com.example.documents.SpreadsheetCell
import com.example.documents.SpreadsheetSheet
import com.example.documents.WordBlock
import com.example.documents.WordDocumentEngine
import com.example.documents.WorkspaceFileManager
import org.json.JSONArray
import org.json.JSONObject

class FileSystemMcpServer(
    private val workspace: WorkspaceFileManager,
    private val requireDeleteConfirmation: () -> Boolean
) : LocalMcpServer {
    override val serverId = "filesystem_mcp"
    override val displayName = "File System MCP"
    override val description = "Workspace-confined file & folder operations with delete confirmation."
    override val preferredPort = 8761

    override val tools = listOf(
        McpToolDescriptor(
            name = "fs_list",
            serverId = serverId,
            description = "List files and folders inside the LocalMind workspace.",
            parameters = listOf(
                McpToolParamSchema("path", "string", "Relative folder path (empty for root)", required = false),
                McpToolParamSchema("recursive", "boolean", "List recursively", required = false)
            )
        ),
        McpToolDescriptor(
            name = "fs_read",
            serverId = serverId,
            description = "Read text content of a workspace file.",
            parameters = listOf(McpToolParamSchema("path", "string", "Relative file path"))
        ),
        McpToolDescriptor(
            name = "fs_create",
            serverId = serverId,
            description = "Create or overwrite a text file in workspace.",
            parameters = listOf(
                McpToolParamSchema("path", "string", "Relative file path"),
                McpToolParamSchema("content", "string", "File text content")
            )
        ),
        McpToolDescriptor(
            name = "fs_edit",
            serverId = serverId,
            description = "Find and replace text inside an existing workspace file.",
            parameters = listOf(
                McpToolParamSchema("path", "string", "Relative file path"),
                McpToolParamSchema("find", "string", "Exact substring to replace"),
                McpToolParamSchema("replace", "string", "Replacement text")
            )
        ),
        McpToolDescriptor(
            name = "fs_rename",
            serverId = serverId,
            description = "Rename or move a file/folder inside workspace.",
            parameters = listOf(
                McpToolParamSchema("path", "string", "Existing relative path"),
                McpToolParamSchema("new_path", "string", "New relative path")
            )
        ),
        McpToolDescriptor(
            name = "fs_delete",
            serverId = serverId,
            description = "Delete a file or folder (requires explicit user confirmation).",
            parameters = listOf(McpToolParamSchema("path", "string", "Relative path to delete")),
            requiresUserConfirmation = true
        ),
        McpToolDescriptor(
            name = "fs_search",
            serverId = serverId,
            description = "Search workspace files by name or text content.",
            parameters = listOf(McpToolParamSchema("query", "string", "Search query"))
        ),
        McpToolDescriptor(
            name = "fs_create_folder",
            serverId = serverId,
            description = "Create a folder inside workspace.",
            parameters = listOf(McpToolParamSchema("path", "string", "Relative folder path"))
        )
    )

    override suspend fun callTool(
        toolName: String,
        arguments: Map<String, String>,
        confirmed: Boolean
    ): McpToolCallResult = try {
        when (toolName) {
            "fs_list" -> {
                val path = arguments["path"].orEmpty()
                val rec = arguments["recursive"]?.toBooleanStrictOrNull() ?: false
                val items = workspace.listFiles(path, rec)
                val out = if (items.isEmpty()) "Workspace directory '$path' is empty."
                else items.joinToString("\n") {
                    if (it.isDirectory) "[DIR]  ${it.relativePath}" else "[FILE] ${it.relativePath} (${it.sizeBytes} bytes)"
                }
                McpToolCallResult(true, out)
            }
            "fs_read" -> {
                val path = arguments["path"] ?: return McpToolCallResult(false, "Missing 'path'")
                McpToolCallResult(true, workspace.readText(path))
            }
            "fs_create" -> {
                val path = arguments["path"] ?: return McpToolCallResult(false, "Missing 'path'")
                val content = arguments["content"].orEmpty()
                val info = workspace.writeText(path, content, overwrite = true)
                McpToolCallResult(true, "Created ${info.relativePath} (${info.sizeBytes} bytes)")
            }
            "fs_edit" -> {
                val path = arguments["path"] ?: return McpToolCallResult(false, "Missing 'path'")
                val find = arguments["find"] ?: return McpToolCallResult(false, "Missing 'find'")
                val replace = arguments["replace"].orEmpty()
                val info = workspace.editReplace(path, find, replace)
                McpToolCallResult(true, "Updated ${info.relativePath} (${info.sizeBytes} bytes)")
            }
            "fs_rename" -> {
                val path = arguments["path"] ?: return McpToolCallResult(false, "Missing 'path'")
                val newPath = arguments["new_path"] ?: return McpToolCallResult(false, "Missing 'new_path'")
                val info = workspace.rename(path, newPath)
                McpToolCallResult(true, "Renamed to ${info.relativePath}")
            }
            "fs_delete" -> {
                val path = arguments["path"] ?: return McpToolCallResult(false, "Missing 'path'")
                if (requireDeleteConfirmation() && !confirmed) {
                    McpToolCallResult(
                        success = false,
                        output = "Confirmation required before deleting '$path'.",
                        isError = false,
                        requiresConfirmationPrompt = "Approve deleting workspace path '$path'?"
                    )
                } else {
                    val deleted = workspace.delete(path)
                    McpToolCallResult(deleted, if (deleted) "Deleted $path" else "Path not found: $path")
                }
            }
            "fs_search" -> {
                val query = arguments["query"].orEmpty()
                val hits = workspace.searchFiles(query)
                McpToolCallResult(
                    true,
                    if (hits.isEmpty()) "No files matched '$query'." else hits.joinToString("\n") { it.relativePath }
                )
            }
            "fs_create_folder" -> {
                val path = arguments["path"] ?: return McpToolCallResult(false, "Missing 'path'")
                val info = workspace.createFolder(path)
                McpToolCallResult(true, "Created folder ${info.relativePath}")
            }
            else -> McpToolCallResult(false, "Unknown tool: $toolName")
        }
    } catch (e: Exception) {
        McpToolCallResult(false, "FileSystem MCP error: ${e.message}")
    }
}

class ExcelMcpServer(
    private val workspace: WorkspaceFileManager,
    private val excelEngine: ExcelDocumentEngine,
    private val templateEngine: DocumentTemplateEngine
) : LocalMcpServer {
    override val serverId = "excel_mcp"
    override val displayName = "Excel MCP"
    override val description = "XLSX creation, reading, cell editing, formulas, CSV export, and validation."
    override val preferredPort = 8762

    override val tools = listOf(
        McpToolDescriptor(
            name = "excel_create",
            serverId = serverId,
            description = "Create an XLSX spreadsheet from JSON rows (or headers + rows) with optional Excel formulas.",
            parameters = listOf(
                McpToolParamSchema("path", "string", "Output .xlsx relative path"),
                McpToolParamSchema("sheet_name", "string", "Worksheet title", required = false),
                McpToolParamSchema("rows_json", "string", "JSON 2D array of rows, e.g. [[\"Name\",\"Amount\"],[\"EMI\",500]]")
            )
        ),
        McpToolDescriptor(
            name = "excel_read",
            serverId = serverId,
            description = "Read worksheets, cells, and calculated formula totals from an XLSX file.",
            parameters = listOf(McpToolParamSchema("path", "string", "Relative .xlsx file path"))
        ),
        McpToolDescriptor(
            name = "excel_edit_cell",
            serverId = serverId,
            description = "Edit a cell value or formula in an existing XLSX file.",
            parameters = listOf(
                McpToolParamSchema("path", "string", "Relative .xlsx path"),
                McpToolParamSchema("sheet_index", "integer", "0-based worksheet index", required = false),
                McpToolParamSchema("row", "integer", "0-based row index"),
                McpToolParamSchema("col", "integer", "0-based column index"),
                McpToolParamSchema("value", "string", "New cell value"),
                McpToolParamSchema("formula", "string", "Optional Excel formula like =SUM(B2:B10)", required = false)
            )
        ),
        McpToolDescriptor(
            name = "excel_export_csv",
            serverId = serverId,
            description = "Export an XLSX worksheet to CSV.",
            parameters = listOf(
                McpToolParamSchema("xlsx_path", "string", "Input .xlsx path"),
                McpToolParamSchema("csv_path", "string", "Output .csv path"),
                McpToolParamSchema("sheet_index", "integer", "0-based worksheet index", required = false)
            )
        ),
        McpToolDescriptor(
            name = "excel_validate",
            serverId = serverId,
            description = "Validate Excel formula cells against computed values.",
            parameters = listOf(McpToolParamSchema("path", "string", "Relative .xlsx path"))
        ),
        McpToolDescriptor(
            name = "excel_generate_emi_schedule",
            serverId = serverId,
            description = "Deterministically generate a full EMI amortization XLSX workbook.",
            parameters = listOf(
                McpToolParamSchema("path", "string", "Output .xlsx path", required = false),
                McpToolParamSchema("principal", "number", "Loan principal amount"),
                McpToolParamSchema("annual_rate", "number", "Annual interest rate percentage"),
                McpToolParamSchema("months", "integer", "Tenure in months")
            )
        )
    )

    override suspend fun callTool(
        toolName: String,
        arguments: Map<String, String>,
        confirmed: Boolean
    ): McpToolCallResult = try {
        when (toolName) {
            "excel_create" -> {
                val path = arguments["path"] ?: "documents/workbook.xlsx"
                val sheetName = arguments["sheet_name"]?.ifBlank { "Sheet1" } ?: "Sheet1"
                val rowsJson = arguments["rows_json"] ?: "[[\"Item\",\"Value\"],[\"Sample\",100]]"
                val jsonArr = JSONArray(rowsJson)
                val rows = mutableListOf<MutableList<SpreadsheetCell>>()
                for (r in 0 until jsonArr.length()) {
                    val rowArr = jsonArr.getJSONArray(r)
                    val row = mutableListOf<SpreadsheetCell>()
                    for (c in 0 until rowArr.length()) {
                        val raw = rowArr.get(c)?.toString().orEmpty()
                        if (raw.startsWith("=")) {
                            row += SpreadsheetCell("0", formula = raw, isHeader = r == 0)
                        } else {
                            row += SpreadsheetCell(raw, isHeader = r == 0, isCurrencyOrNumeric = raw.toDoubleOrNull() != null)
                        }
                    }
                    rows += row
                }
                val file = workspace.resolveSafe(path)
                excelEngine.createOrSaveWorkbook(file, listOf(SpreadsheetSheet(sheetName, rows)))
                McpToolCallResult(true, "Created XLSX at $path (${file.length()} bytes)")
            }
            "excel_read" -> {
                val path = arguments["path"] ?: return McpToolCallResult(false, "Missing 'path'")
                val sheets = excelEngine.readWorkbook(workspace.resolveSafe(path))
                val out = buildString {
                    sheets.forEach { sheet ->
                        appendLine("Worksheet: ${sheet.name} (${sheet.rows.size} rows)")
                        sheet.rows.take(60).forEachIndexed { rIdx, row ->
                            appendLine("R${rIdx + 1}: " + row.joinToString(" | ") { c ->
                                if (c.formula != null) "${c.value} [${c.formula}]" else c.value
                            })
                        }
                    }
                }
                McpToolCallResult(true, out.trim())
            }
            "excel_edit_cell" -> {
                val path = arguments["path"] ?: return McpToolCallResult(false, "Missing 'path'")
                val sheetIdx = arguments["sheet_index"]?.toIntOrNull() ?: 0
                val row = arguments["row"]?.toIntOrNull() ?: return McpToolCallResult(false, "Invalid 'row'")
                val col = arguments["col"]?.toIntOrNull() ?: return McpToolCallResult(false, "Invalid 'col'")
                val valStr = arguments["value"].orEmpty()
                val formula = arguments["formula"]
                excelEngine.editCell(workspace.resolveSafe(path), sheetIdx, row, col, valStr, formula)
                McpToolCallResult(true, "Updated cell ($row,$col) in $path")
            }
            "excel_export_csv" -> {
                val xlsxPath = arguments["xlsx_path"] ?: return McpToolCallResult(false, "Missing 'xlsx_path'")
                val csvPath = arguments["csv_path"] ?: xlsxPath.replace(".xlsx", ".csv", ignoreCase = true)
                val sheetIdx = arguments["sheet_index"]?.toIntOrNull() ?: 0
                val out = excelEngine.exportCsv(workspace.resolveSafe(xlsxPath), sheetIdx, workspace.resolveSafe(csvPath))
                McpToolCallResult(true, "Exported CSV to $csvPath (${out.length()} bytes)")
            }
            "excel_validate" -> {
                val path = arguments["path"] ?: return McpToolCallResult(false, "Missing 'path'")
                val reports = excelEngine.validateCalculations(workspace.resolveSafe(path))
                val summary = reports.joinToString("\n") { r ->
                    "${r.sheetName}: checked=${r.formulaCellsChecked}, valid=${r.isValid}, issues=${r.mismatches}"
                }
                McpToolCallResult(true, summary)
            }
            "excel_generate_emi_schedule" -> {
                val path = arguments["path"]?.removePrefix("documents/")
                val outFile = templateEngine.generateFromTemplate(
                    template = DocumentTemplateType.EMI_SCHEDULE,
                    fileName = path,
                    params = mapOf(
                        "principal" to (arguments["principal"] ?: "500000"),
                        "annualRate" to (arguments["annual_rate"] ?: "9.5"),
                        "months" to (arguments["months"] ?: "12")
                    )
                )
                val rel = outFile.relativeTo(workspace.rootDir).path
                val sheets = excelEngine.readWorkbook(outFile)
                val summaryRows = sheets.getOrNull(1)?.rows.orEmpty()
                    .joinToString("\n") { r -> r.joinToString(": ") { it.value } }
                McpToolCallResult(true, "Generated EMI Schedule XLSX at $rel\n$summaryRows")
            }
            else -> McpToolCallResult(false, "Unknown tool: $toolName")
        }
    } catch (e: Exception) {
        McpToolCallResult(false, "Excel MCP error: ${e.message}")
    }
}

class PdfMcpServer(
    private val workspace: WorkspaceFileManager,
    private val pdfEngine: PdfDocumentEngine
) : LocalMcpServer {
    override val serverId = "pdf_mcp"
    override val displayName = "PDF MCP"
    override val description = "Create formatted PDF reports/tables, extract PDF text, merge PDFs, add headers/footers."
    override val preferredPort = 8763

    override val tools = listOf(
        McpToolDescriptor(
            name = "pdf_create",
            serverId = serverId,
            description = "Create a formatted PDF with title, paragraphs, optional table, header, and footer.",
            parameters = listOf(
                McpToolParamSchema("path", "string", "Output .pdf path"),
                McpToolParamSchema("title", "string", "Document title"),
                McpToolParamSchema("body", "string", "Body text paragraphs"),
                McpToolParamSchema("table_json", "string", "Optional JSON 2D table array", required = false)
            )
        ),
        McpToolDescriptor(
            name = "pdf_read",
            serverId = serverId,
            description = "Read and extract text from a PDF file in workspace.",
            parameters = listOf(McpToolParamSchema("path", "string", "Relative .pdf path"))
        ),
        McpToolDescriptor(
            name = "pdf_merge",
            serverId = serverId,
            description = "Merge multiple workspace PDFs into one output PDF.",
            parameters = listOf(
                McpToolParamSchema("input_paths_csv", "string", "Comma-separated relative PDF paths"),
                McpToolParamSchema("output_path", "string", "Merged output .pdf path")
            )
        ),
        McpToolDescriptor(
            name = "pdf_add_header_footer",
            serverId = serverId,
            description = "Stamp header and footer text on every page of an existing PDF.",
            parameters = listOf(
                McpToolParamSchema("input_path", "string", "Source .pdf path"),
                McpToolParamSchema("output_path", "string", "Target .pdf path"),
                McpToolParamSchema("header", "string", "Header text"),
                McpToolParamSchema("footer", "string", "Footer text")
            )
        )
    )

    override suspend fun callTool(
        toolName: String,
        arguments: Map<String, String>,
        confirmed: Boolean
    ): McpToolCallResult = try {
        when (toolName) {
            "pdf_create" -> {
                val path = arguments["path"] ?: "documents/report.pdf"
                val title = arguments["title"] ?: "LocalMind Report"
                val body = arguments["body"].orEmpty()
                val tableBlock = arguments["table_json"]?.takeIf { it.isNotBlank() }?.let { raw ->
                    val arr = JSONArray(raw)
                    if (arr.length() > 0) {
                        val headerArr = arr.getJSONArray(0)
                        val headers = (0 until headerArr.length()).map { headerArr.getString(it) }
                        val rows = (1 until arr.length()).map { r ->
                            val rArr = arr.getJSONArray(r)
                            (0 until rArr.length()).map { c -> rArr.get(c)?.toString().orEmpty() }
                        }
                        PdfTableBlock(headers, rows)
                    } else null
                }
                val out = pdfEngine.createPdf(
                    targetFile = workspace.resolveSafe(path),
                    title = title,
                    sections = listOf(
                        PdfSection(
                            heading = "Report Details",
                            paragraphs = body.split("\n").filter { it.isNotBlank() },
                            table = tableBlock
                        )
                    )
                )
                McpToolCallResult(true, "Created PDF at $path (${out.length()} bytes)")
            }
            "pdf_read" -> {
                val path = arguments["path"] ?: return McpToolCallResult(false, "Missing 'path'")
                val text = pdfEngine.extractText(workspace.resolveSafe(path))
                McpToolCallResult(true, text.ifBlank { "(No extractable text found in PDF)" })
            }
            "pdf_merge" -> {
                val inputs = arguments["input_paths_csv"]?.split(",")?.map { workspace.resolveSafe(it.trim()) }
                    ?: return McpToolCallResult(false, "Missing 'input_paths_csv'")
                val outPath = arguments["output_path"] ?: "documents/merged.pdf"
                val out = pdfEngine.mergePdfs(inputs, workspace.resolveSafe(outPath))
                McpToolCallResult(true, "Merged ${inputs.size} PDFs into $outPath (${out.length()} bytes)")
            }
            "pdf_add_header_footer" -> {
                val inPath = arguments["input_path"] ?: return McpToolCallResult(false, "Missing 'input_path'")
                val outPath = arguments["output_path"] ?: inPath
                val header = arguments["header"].orEmpty()
                val footer = arguments["footer"].orEmpty()
                val out = pdfEngine.addHeaderFooterToPdf(
                    workspace.resolveSafe(inPath),
                    workspace.resolveSafe(outPath),
                    header,
                    footer
                )
                McpToolCallResult(true, "Stamped header/footer onto $outPath (${out.length()} bytes)")
            }
            else -> McpToolCallResult(false, "Unknown tool: $toolName")
        }
    } catch (e: Exception) {
        McpToolCallResult(false, "PDF MCP error: ${e.message}")
    }
}

class WordMcpServer(
    private val workspace: WorkspaceFileManager,
    private val wordEngine: WordDocumentEngine,
    private val templateEngine: DocumentTemplateEngine
) : LocalMcpServer {
    override val serverId = "word_mcp"
    override val displayName = "Word MCP"
    override val description = "Create, read, edit, and format DOCX Word reports and tables."
    override val preferredPort = 8764

    override val tools = listOf(
        McpToolDescriptor(
            name = "word_create",
            serverId = serverId,
            description = "Create a formatted DOCX document with headings, paragraphs, and optional table.",
            parameters = listOf(
                McpToolParamSchema("path", "string", "Output .docx path"),
                McpToolParamSchema("title", "string", "Document title"),
                McpToolParamSchema("body", "string", "Document body text")
            )
        ),
        McpToolDescriptor(
            name = "word_read",
            serverId = serverId,
            description = "Read paragraphs from an existing DOCX file.",
            parameters = listOf(McpToolParamSchema("path", "string", "Relative .docx path"))
        ),
        McpToolDescriptor(
            name = "word_edit_append",
            serverId = serverId,
            description = "Append a paragraph or replace text inside an existing DOCX file.",
            parameters = listOf(
                McpToolParamSchema("path", "string", "Relative .docx path"),
                McpToolParamSchema("append_text", "string", "Paragraph text to append", required = false),
                McpToolParamSchema("find", "string", "Optional text to replace", required = false),
                McpToolParamSchema("replace", "string", "Replacement text", required = false)
            )
        ),
        McpToolDescriptor(
            name = "word_generate_report",
            serverId = serverId,
            description = "Generate a structured business report or formal letter DOCX.",
            parameters = listOf(
                McpToolParamSchema("template", "string", "BUSINESS_REPORT or PROFESSIONAL_LETTER"),
                McpToolParamSchema("title", "string", "Report title or letter subject"),
                McpToolParamSchema("summary", "string", "Main body summary")
            )
        )
    )

    override suspend fun callTool(
        toolName: String,
        arguments: Map<String, String>,
        confirmed: Boolean
    ): McpToolCallResult = try {
        when (toolName) {
            "word_create" -> {
                val path = arguments["path"] ?: "documents/document.docx"
                val title = arguments["title"] ?: "LocalMind Document"
                val body = arguments["body"].orEmpty()
                val blocks = body.split("\n").filter { it.isNotBlank() }.map { line ->
                    if (line.startsWith("## ")) WordBlock.Heading(line.removePrefix("## "), 2)
                    else WordBlock.Paragraph(line)
                }
                val file = wordEngine.createDocx(workspace.resolveSafe(path), title, blocks)
                McpToolCallResult(true, "Created DOCX at $path (${file.length()} bytes)")
            }
            "word_read" -> {
                val path = arguments["path"] ?: return McpToolCallResult(false, "Missing 'path'")
                val paras = wordEngine.readParagraphs(workspace.resolveSafe(path))
                McpToolCallResult(true, paras.joinToString("\n\n"))
            }
            "word_edit_append" -> {
                val path = arguments["path"] ?: return McpToolCallResult(false, "Missing 'path'")
                val append = arguments["append_text"]?.takeIf { it.isNotBlank() }?.let {
                    listOf(WordBlock.Paragraph(it))
                } ?: emptyList()
                val find = arguments["find"]
                val replace = arguments["replace"]
                val pair = if (!find.isNullOrBlank() && replace != null) find to replace else null
                val updated = wordEngine.appendOrEditDocx(workspace.resolveSafe(path), append, pair)
                McpToolCallResult(true, "Updated DOCX ($path). Paragraphs: ${updated.size}")
            }
            "word_generate_report" -> {
                val tName = arguments["template"]?.uppercase() ?: "BUSINESS_REPORT"
                val type = if (tName == "PROFESSIONAL_LETTER") DocumentTemplateType.PROFESSIONAL_LETTER else DocumentTemplateType.BUSINESS_REPORT
                val file = templateEngine.generateFromTemplate(
                    template = type,
                    params = mapOf(
                        "title" to (arguments["title"] ?: "Business Report"),
                        "subject" to (arguments["title"] ?: "Status Update"),
                        "summary" to (arguments["summary"] ?: "Generated locally."),
                        "body" to (arguments["summary"] ?: "Generated locally.")
                    )
                )
                McpToolCallResult(true, "Generated ${file.relativeTo(workspace.rootDir).path}")
            }
            else -> McpToolCallResult(false, "Unknown tool: $toolName")
        }
    } catch (e: Exception) {
        McpToolCallResult(false, "Word MCP error: ${e.message}")
    }
}

class PowerPointMcpServer(
    private val workspace: WorkspaceFileManager,
    private val pptEngine: PowerPointDocumentEngine
) : LocalMcpServer {
    override val serverId = "powerpoint_mcp"
    override val displayName = "PowerPoint MCP"
    override val description = "Create themed PPTX slide decks with bullets, tables, and workspace images."
    override val preferredPort = 8765

    override val tools = listOf(
        McpToolDescriptor(
            name = "pptx_create",
            serverId = serverId,
            description = "Create a PPTX presentation from JSON slide definitions.",
            parameters = listOf(
                McpToolParamSchema("path", "string", "Output .pptx path"),
                McpToolParamSchema("theme", "string", "MIDNIGHT_TECH, EXECUTIVE_LIGHT, or EMERALD_CLEAN", required = false),
                McpToolParamSchema("slides_json", "string", "JSON array of {title, bullets:[], image_path?}")
            )
        )
    )

    override suspend fun callTool(
        toolName: String,
        arguments: Map<String, String>,
        confirmed: Boolean
    ): McpToolCallResult = try {
        when (toolName) {
            "pptx_create" -> {
                val path = arguments["path"] ?: "documents/presentation.pptx"
                val theme = runCatching {
                    PresentationTheme.valueOf(arguments["theme"]?.uppercase() ?: "MIDNIGHT_TECH")
                }.getOrDefault(PresentationTheme.MIDNIGHT_TECH)
                val slidesRaw = arguments["slides_json"]
                    ?: """[{"title":"LocalMind AI Presentation","bullets":["Offline Inference","Local MCP Tools","Deterministic Reports"]}]"""
                val arr = JSONArray(slidesRaw)
                val slides = (0 until arr.length()).map { i ->
                    val obj = arr.getJSONObject(i)
                    val title = obj.optString("title", "Slide ${i + 1}")
                    val bArr = obj.optJSONArray("bullets") ?: JSONArray()
                    val bullets = (0 until bArr.length()).map { bArr.getString(it) }
                    val imgPath = obj.optString("image_path", "").takeIf { it.isNotBlank() }
                    val imgFile = imgPath?.let { workspace.resolveSafe(it) }
                    val tableObj = obj.optJSONObject("table")
                    val slideTable = tableObj?.let { t ->
                        val hArr = t.optJSONArray("headers") ?: JSONArray()
                        val rArr = t.optJSONArray("rows") ?: JSONArray()
                        SlideTable(
                            headers = (0 until hArr.length()).map { hArr.getString(it) },
                            rows = (0 until rArr.length()).map { r ->
                                val row = rArr.getJSONArray(r)
                                (0 until row.length()).map { c -> row.get(c).toString() }
                            }
                        )
                    }
                    PresentationSlide(title, bullets, slideTable, imgFile)
                }
                val file = pptEngine.createPptx(workspace.resolveSafe(path), slides, theme)
                McpToolCallResult(true, "Created PPTX at $path (${slides.size} slides, ${file.length()} bytes)")
            }
            else -> McpToolCallResult(false, "Unknown tool: $toolName")
        }
    } catch (e: Exception) {
        McpToolCallResult(false, "PowerPoint MCP error: ${e.message}")
    }
}
