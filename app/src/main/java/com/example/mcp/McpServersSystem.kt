package com.example.mcp

import com.example.data.local.DownloadedModelDao
import com.example.documents.PdfDocumentEngine
import com.example.documents.WorkspaceFileManager
import com.example.gmail.GmailApiClient
import com.example.gmail.GmailOAuthManager
import com.example.hardware.DeviceHardwareDetector
import com.example.hardware.ModelCompatibilityManager
import com.example.inference.LiteRtLmInferenceEngine
import java.io.File

class CodeMcpServer(
    private val workspace: WorkspaceFileManager,
    private val pythonRuntime: EmbeddedPythonRuntime,
    private val requireRunConfirmation: () -> Boolean
) : LocalMcpServer {
    override val serverId = "code_mcp"
    override val displayName = "Code & Python MCP"
    override val description = "Create/edit code files and run sandboxed Python scripts in a restricted environment."
    override val preferredPort = 8766

    override val tools = listOf(
        McpToolDescriptor(
            name = "code_create_file",
            serverId = serverId,
            description = "Create a source code or Python script file inside workspace/scripts.",
            parameters = listOf(
                McpToolParamSchema("path", "string", "Relative file path, e.g. scripts/analyze.py"),
                McpToolParamSchema("code", "string", "Source code content")
            )
        ),
        McpToolDescriptor(
            name = "code_read_file",
            serverId = serverId,
            description = "Read a code file from the workspace.",
            parameters = listOf(McpToolParamSchema("path", "string", "Relative file path"))
        ),
        McpToolDescriptor(
            name = "code_edit_file",
            serverId = serverId,
            description = "Edit a code file by replacing a substring.",
            parameters = listOf(
                McpToolParamSchema("path", "string", "Relative file path"),
                McpToolParamSchema("find", "string", "Substring to replace"),
                McpToolParamSchema("replace", "string", "New code")
            )
        ),
        McpToolDescriptor(
            name = "code_run_python",
            serverId = serverId,
            description = "Execute a Python script inside the restricted embedded Python runtime (requires user confirmation).",
            parameters = listOf(
                McpToolParamSchema("script", "string", "Inline Python code OR relative path if path_is_file=true"),
                McpToolParamSchema("path_is_file", "boolean", "Whether script is a workspace file path", required = false)
            ),
            requiresUserConfirmation = true
        )
    )

    override suspend fun callTool(
        toolName: String,
        arguments: Map<String, String>,
        confirmed: Boolean
    ): McpToolCallResult = try {
        when (toolName) {
            "code_create_file" -> {
                val path = arguments["path"] ?: "scripts/main.py"
                val code = arguments["code"].orEmpty()
                val info = workspace.writeText(path, code)
                McpToolCallResult(true, "Saved code file ${info.relativePath} (${info.sizeBytes} bytes)")
            }
            "code_read_file" -> {
                val path = arguments["path"] ?: return McpToolCallResult(false, "Missing 'path'")
                McpToolCallResult(true, workspace.readText(path))
            }
            "code_edit_file" -> {
                val path = arguments["path"] ?: return McpToolCallResult(false, "Missing 'path'")
                val find = arguments["find"] ?: return McpToolCallResult(false, "Missing 'find'")
                val replace = arguments["replace"].orEmpty()
                val info = workspace.editReplace(path, find, replace)
                McpToolCallResult(true, "Updated code file ${info.relativePath}")
            }
            "code_run_python" -> {
                val raw = arguments["script"] ?: return McpToolCallResult(false, "Missing 'script'")
                val isFile = arguments["path_is_file"]?.toBooleanStrictOrNull() ?: false
                val codeToRun = if (isFile) workspace.readText(raw) else raw
                if (requireRunConfirmation() && !confirmed) {
                    return McpToolCallResult(
                        success = false,
                        output = "Approval required before executing Python script.",
                        isError = false,
                        requiresConfirmationPrompt = "Approve running restricted Python script?\n\n${codeToRun.take(400)}"
                    )
                }
                val res = pythonRuntime.execute(codeToRun)
                if (res.success) {
                    val out = buildString {
                        if (res.stdout.isNotBlank()) appendLine(res.stdout)
                        if (!res.returnValue.isNullOrBlank() && res.returnValue != "None") {
                            appendLine("Return: ${res.returnValue}")
                        }
                        append("[Executed in ${res.executionMs} ms]")
                    }
                    McpToolCallResult(true, out.trim())
                } else {
                    McpToolCallResult(false, "Python execution error: ${res.error}\n${res.stdout}".trim())
                }
            }
            else -> McpToolCallResult(false, "Unknown tool: $toolName")
        }
    } catch (e: Exception) {
        McpToolCallResult(false, "Code MCP error: ${e.message}")
    }
}

class AndroidDeviceMcpServer(
    private val hardwareDetector: DeviceHardwareDetector,
    private val inferenceEngine: LiteRtLmInferenceEngine,
    private val modelsDir: File
) : LocalMcpServer {
    override val serverId = "device_mcp"
    override val displayName = "Android Device MCP"
    override val description = "Read hardware specs, physical RAM, battery, storage, thermal conditions, and runtime state."
    override val preferredPort = 8767

    override val tools = listOf(
        McpToolDescriptor("device_info", serverId, "Read full device hardware and inference capability snapshot.", emptyList()),
        McpToolDescriptor("device_battery", serverId, "Read battery percentage, charging state, and temperature.", emptyList()),
        McpToolDescriptor("device_memory", serverId, "Read total physical RAM, available RAM, and app RAM usage.", emptyList()),
        McpToolDescriptor("device_storage", serverId, "Read device storage capacity, free space, and downloaded model footprint.", emptyList()),
        McpToolDescriptor("device_thermal", serverId, "Read current Android thermal status.", emptyList()),
        McpToolDescriptor("device_app_state", serverId, "Read active LiteRT-LM model, backend, and generation state.", emptyList())
    )

    override suspend fun callTool(
        toolName: String,
        arguments: Map<String, String>,
        confirmed: Boolean
    ): McpToolCallResult {
        val hw = hardwareDetector.collectSnapshot(modelsDir)
        val rt = inferenceEngine.state.value
        return when (toolName) {
            "device_info" -> McpToolCallResult(
                true,
                "Device: ${hw.deviceName} | Android ${hw.androidVersion} (API ${hw.apiLevel}) | " +
                    "ABI: ${hw.cpuArchitecture} (${hw.cpuCores} cores) | GPU: ${hw.gpuRenderer} | " +
                    "Backends: ${hw.supportedBackends.joinToString { it.label }}"
            )
            "device_battery" -> McpToolCallResult(
                true,
                "Battery: ${hw.batteryLevelPercent}% | Charging: ${hw.isCharging} | Temp: ${hw.batteryTemperatureC}°C"
            )
            "device_memory" -> McpToolCallResult(
                true,
                "Physical RAM: ${ModelCompatibilityManager.formatBytes(hw.totalPhysicalRamBytes)} | " +
                    "Available: ${ModelCompatibilityManager.formatBytes(hw.availablePhysicalRamBytes)} | " +
                    "App Used: ${ModelCompatibilityManager.formatBytes(hw.appRamUsedBytes)} | LowMemFlag: ${hw.isLowMemorySystemFlag}"
            )
            "device_storage" -> McpToolCallResult(
                true,
                "Total Storage: ${ModelCompatibilityManager.formatBytes(hw.totalStorageBytes)} | " +
                    "Free: ${ModelCompatibilityManager.formatBytes(hw.freeStorageBytes)} | " +
                    "Downloaded Models: ${ModelCompatibilityManager.formatBytes(hw.downloadedModelsStorageBytes)}"
            )
            "device_thermal" -> McpToolCallResult(
                true,
                "Thermal Status: ${hw.thermalStatus.label} (Throttling Risk: ${hw.thermalStatus.isThrottlingRisk})"
            )
            "device_app_state" -> McpToolCallResult(
                true,
                "Active Model: ${rt.activeModel?.displayName ?: "None"} | Backend: ${rt.activeBackend?.label ?: "N/A"} | " +
                    "Ready: ${rt.isReady} | Generating: ${rt.isGenerating}"
            )
            else -> McpToolCallResult(false, "Unknown tool: $toolName")
        }
    }
}

class SearchMcpServer(
    private val workspace: WorkspaceFileManager,
    private val modelDao: DownloadedModelDao,
    private val pdfEngine: PdfDocumentEngine
) : LocalMcpServer {
    override val serverId = "search_mcp"
    override val displayName = "Offline Search MCP"
    override val description = "Offline retrieval across local workspace files, indexed documents, and downloaded model metadata."
    override val preferredPort = 8768

    override val tools = listOf(
        McpToolDescriptor(
            name = "search_local_files",
            serverId = serverId,
            description = "Search workspace filenames and text file contents offline.",
            parameters = listOf(McpToolParamSchema("query", "string", "Search term"))
        ),
        McpToolDescriptor(
            name = "search_models_metadata",
            serverId = serverId,
            description = "Search locally downloaded models by name, architecture, or quantization.",
            parameters = listOf(McpToolParamSchema("query", "string", "Model search filter", required = false))
        ),
        McpToolDescriptor(
            name = "search_indexed_documents",
            serverId = serverId,
            description = "Search across PDF, TXT, MD, CSV, and JSON workspace documents offline.",
            parameters = listOf(McpToolParamSchema("query", "string", "Keywords to search inside documents"))
        )
    )

    override suspend fun callTool(
        toolName: String,
        arguments: Map<String, String>,
        confirmed: Boolean
    ): McpToolCallResult = try {
        val query = arguments["query"].orEmpty().trim()
        when (toolName) {
            "search_local_files" -> {
                val hits = workspace.searchFiles(query, searchContents = true)
                McpToolCallResult(
                    true,
                    if (hits.isEmpty()) "No local files matched '$query'."
                    else hits.joinToString("\n") { "${it.relativePath} (${it.sizeBytes} bytes)" }
                )
            }
            "search_models_metadata" -> {
                val models = modelDao.getAllOnce().filter {
                    query.isEmpty() ||
                        it.displayName.contains(query, true) ||
                        it.architecture.contains(query, true) ||
                        it.quantization.contains(query, true)
                }
                McpToolCallResult(
                    true,
                    if (models.isEmpty()) "No downloaded models matched '$query'."
                    else models.joinToString("\n") {
                        "${it.repoId} | ${it.architecture} | ${it.parameterBillions}B | ${it.quantization} | ${ModelCompatibilityManager.formatBytes(it.fileSizeBytes)}"
                    }
                )
            }
            "search_indexed_documents" -> {
                val files = workspace.listFiles(recursive = true).filter { !it.isDirectory }
                val matches = mutableListOf<String>()
                for (f in files) {
                    val fileObj = workspace.resolveSafe(f.relativePath)
                    val snippet = when (f.extension) {
                        "pdf" -> runCatching { pdfEngine.extractText(fileObj) }.getOrNull()
                        "txt", "md", "csv", "json", "py" -> runCatching { fileObj.readText() }.getOrNull()
                        else -> null
                    }
                    if (!snippet.isNullOrBlank() && (query.isEmpty() || snippet.contains(query, ignoreCase = true))) {
                        val idx = if (query.isEmpty()) 0 else snippet.indexOf(query, ignoreCase = true).coerceAtLeast(0)
                        val excerpt = snippet.substring(idx, (idx + 180).coerceAtMost(snippet.length)).replace("\n", " ")
                        matches += "${f.relativePath}: ...$excerpt..."
                    }
                }
                McpToolCallResult(
                    true,
                    if (matches.isEmpty()) "No indexed documents matched '$query'." else matches.joinToString("\n")
                )
            }
            else -> McpToolCallResult(false, "Unknown tool: $toolName")
        }
    } catch (e: Exception) {
        McpToolCallResult(false, "Search MCP error: ${e.message}")
    }
}

class GmailMcpServer(
    private val oauthManager: GmailOAuthManager,
    private val gmailApi: GmailApiClient,
    private val workspace: WorkspaceFileManager,
    private val getClientId: () -> String,
    private val isOfflineMode: () -> Boolean
) : LocalMcpServer {
    override val serverId = "gmail_mcp"
    override val displayName = "Gmail MCP"
    override val description = "Local MCP server calling Gmail API via OAuth 2.0 PKCE. Drafts freely; sending requires explicit confirmation."
    override val preferredPort = 8769

    override val tools = listOf(
        McpToolDescriptor(
            name = "gmail_search",
            serverId = serverId,
            description = "Search Gmail messages matching a query.",
            parameters = listOf(
                McpToolParamSchema("query", "string", "Gmail search query, e.g. from:finance subject:EMI"),
                McpToolParamSchema("max_results", "integer", "Max messages (1-20)", required = false)
            )
        ),
        McpToolDescriptor(
            name = "gmail_read",
            serverId = serverId,
            description = "Read a specific Gmail message by ID.",
            parameters = listOf(McpToolParamSchema("message_id", "string", "Gmail message ID"))
        ),
        McpToolDescriptor(
            name = "gmail_thread",
            serverId = serverId,
            description = "Retrieve all messages in a Gmail conversation thread.",
            parameters = listOf(McpToolParamSchema("thread_id", "string", "Gmail thread ID"))
        ),
        McpToolDescriptor(
            name = "gmail_create_draft",
            serverId = serverId,
            description = "Create a Gmail draft (optionally attaching a workspace PDF/Office file) without sending.",
            parameters = listOf(
                McpToolParamSchema("to", "string", "Recipient email address"),
                McpToolParamSchema("subject", "string", "Email subject"),
                McpToolParamSchema("body", "string", "Email body"),
                McpToolParamSchema("attachment_path", "string", "Optional relative workspace file path", required = false)
            )
        ),
        McpToolDescriptor(
            name = "gmail_edit_draft",
            serverId = serverId,
            description = "Edit an existing Gmail draft.",
            parameters = listOf(
                McpToolParamSchema("draft_id", "string", "Draft ID"),
                McpToolParamSchema("to", "string", "Recipient email"),
                McpToolParamSchema("subject", "string", "Subject"),
                McpToolParamSchema("body", "string", "Updated body"),
                McpToolParamSchema("attachment_path", "string", "Optional workspace attachment", required = false)
            )
        ),
        McpToolDescriptor(
            name = "gmail_list_drafts",
            serverId = serverId,
            description = "List recent Gmail drafts.",
            parameters = listOf(McpToolParamSchema("max_results", "integer", "Max drafts", required = false))
        ),
        McpToolDescriptor(
            name = "gmail_send_email",
            serverId = serverId,
            description = "Send a Gmail draft or email. ALWAYS requires explicit user confirmation.",
            parameters = listOf(
                McpToolParamSchema("draft_id", "string", "Existing Draft ID to send", required = false),
                McpToolParamSchema("to", "string", "Recipient email (if not using draft_id)", required = false),
                McpToolParamSchema("subject", "string", "Email subject", required = false),
                McpToolParamSchema("body", "string", "Complete email body", required = false),
                McpToolParamSchema("attachment_path", "string", "Optional attachment path", required = false)
            ),
            requiresUserConfirmation = true
        )
    )

    override suspend fun callTool(
        toolName: String,
        arguments: Map<String, String>,
        confirmed: Boolean
    ): McpToolCallResult {
        if (isOfflineMode()) {
            return McpToolCallResult(false, "Offline Mode is active. Gmail API calls are blocked until Offline Mode is disabled in Settings.")
        }
        val clientId = getClientId().trim()
        if (clientId.isBlank()) {
            return McpToolCallResult(
                false,
                "Gmail OAuth Client ID is not configured. Open Settings -> Gmail MCP to add your Google OAuth Client ID and authorize Gmail."
            )
        }
        val token = oauthManager.getValidAccessToken(clientId)
            ?: return McpToolCallResult(
                false,
                "Gmail is not connected yet. Open Settings -> Gmail MCP and tap Authorize Gmail."
            )

        return try {
            when (toolName) {
                "gmail_search" -> {
                    val q = arguments["query"].orEmpty()
                    val max = arguments["max_results"]?.toIntOrNull() ?: 8
                    val msgs = gmailApi.searchMessages(token, q, max)
                    val out = if (msgs.isEmpty()) "No Gmail messages found."
                    else msgs.joinToString("\n---\n") {
                        "ID: ${it.id} | Thread: ${it.threadId}\nFrom: ${it.from}\nSubject: ${it.subject}\nSnippet: ${it.snippet}"
                    }
                    McpToolCallResult(true, out)
                }
                "gmail_read" -> {
                    val id = arguments["message_id"] ?: return McpToolCallResult(false, "Missing 'message_id'")
                    val m = gmailApi.getMessage(token, id)
                    McpToolCallResult(true, "From: ${m.from}\nDate: ${m.date}\nSubject: ${m.subject}\n\n${m.body.ifBlank { m.snippet }}")
                }
                "gmail_thread" -> {
                    val tid = arguments["thread_id"] ?: return McpToolCallResult(false, "Missing 'thread_id'")
                    val list = gmailApi.getThread(token, tid)
                    McpToolCallResult(
                        true,
                        list.joinToString("\n===\n") { "${it.from} (${it.date}):\n${it.body.ifBlank { it.snippet }}" }
                    )
                }
                "gmail_create_draft" -> {
                    val to = arguments["to"] ?: return McpToolCallResult(false, "Missing 'to'")
                    val subject = arguments["subject"].orEmpty()
                    val body = arguments["body"].orEmpty()
                    val att = arguments["attachment_path"]?.takeIf { it.isNotBlank() }?.let { workspace.resolveSafe(it) }
                    val draft = gmailApi.createDraft(token, to, subject, body, att)
                    McpToolCallResult(
                        true,
                        "Gmail Draft Saved (ID: ${draft.draftId})\nTo: ${draft.to}\nSubject: ${draft.subject}\nAttachment: ${draft.attachmentName ?: "None"}\n\n${draft.body}"
                    )
                }
                "gmail_edit_draft" -> {
                    val did = arguments["draft_id"] ?: return McpToolCallResult(false, "Missing 'draft_id'")
                    val to = arguments["to"].orEmpty()
                    val subject = arguments["subject"].orEmpty()
                    val body = arguments["body"].orEmpty()
                    val att = arguments["attachment_path"]?.takeIf { it.isNotBlank() }?.let { workspace.resolveSafe(it) }
                    val draft = gmailApi.updateDraft(token, did, to, subject, body, att)
                    McpToolCallResult(true, "Updated Draft ${draft.draftId} -> To: ${draft.to}, Subject: ${draft.subject}")
                }
                "gmail_list_drafts" -> {
                    val max = arguments["max_results"]?.toIntOrNull() ?: 10
                    val drafts = gmailApi.listDrafts(token, max)
                    McpToolCallResult(
                        true,
                        if (drafts.isEmpty()) "No drafts found."
                        else drafts.joinToString("\n---\n") { "Draft ID: ${it.draftId}\nTo: ${it.to}\nSubject: ${it.subject}" }
                    )
                }
                "gmail_send_email" -> {
                    val draftId = arguments["draft_id"]?.takeIf { it.isNotBlank() }
                    val to = arguments["to"].orEmpty()
                    val subject = arguments["subject"].orEmpty()
                    val body = arguments["body"].orEmpty()
                    val attPath = arguments["attachment_path"]?.takeIf { it.isNotBlank() }
                    if (!confirmed) {
                        val preview = buildString {
                            appendLine("Confirm sending email via Gmail?")
                            if (draftId != null) appendLine("Draft ID: $draftId")
                            if (to.isNotBlank()) appendLine("Recipient: $to")
                            if (subject.isNotBlank()) appendLine("Subject: $subject")
                            if (attPath != null) appendLine("Attachment: $attPath")
                            if (body.isNotBlank()) appendLine("\nMessage:\n$body")
                        }
                        return McpToolCallResult(
                            success = false,
                            output = "Awaiting explicit user confirmation before sending email.",
                            isError = false,
                            requiresConfirmationPrompt = preview.trim()
                        )
                    }
                    val sentId = if (draftId != null) {
                        gmailApi.sendDraft(token, draftId)
                    } else {
                        val att = attPath?.let { workspace.resolveSafe(it) }
                        gmailApi.sendMessage(token, to, subject, body, att)
                    }
                    McpToolCallResult(true, "Email sent successfully (Gmail Message ID: $sentId).")
                }
                else -> McpToolCallResult(false, "Unknown tool: $toolName")
            }
        } catch (e: Exception) {
            McpToolCallResult(false, "Gmail MCP error: ${e.message}")
        }
    }
}
