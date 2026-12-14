package com.example.mcp

import com.example.data.local.McpServerConfigEntity
import com.example.data.local.McpServerDao
import com.example.data.local.McpServerLogEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

data class McpServerRuntimeStatus(
    val serverId: String,
    val displayName: String,
    val description: String,
    val enabled: Boolean,
    val isRunning: Boolean,
    val endpointUrl: String,
    val tools: List<McpToolDescriptor>
)

data class McpStartupReport(
    val readyServerIds: List<String>,
    val readyTools: List<McpToolDescriptor>,
    val warnings: List<String>
)

/**
 * Manages all built-in local MCP servers using an in-process JSON-RPC 2.0 transport,
 * persists enable/disable state and execution logs in Room, and isolates per-server
 * startup failures so one disabled or failing server never blocks the rest.
 */
class LocalMcpServerManager(
    private val servers: List<LocalMcpServer>,
    private val mcpDao: McpServerDao
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
    private val json = Json { ignoreUnknownKeys = true }

    private val transports = ConcurrentHashMap<String, InProcessMcpTransport>()
    private val enabledMap = ConcurrentHashMap<String, Boolean>()
    private val userOverriddenServers = ConcurrentHashMap.newKeySet<String>()

    private val _statuses = MutableStateFlow<List<McpServerRuntimeStatus>>(emptyList())
    val statuses: StateFlow<List<McpServerRuntimeStatus>> = _statuses.asStateFlow()

    val logsFlow: Flow<List<McpServerLogEntity>> = mcpDao.observeLogs()

    init {
        servers.forEach { server ->
            enabledMap[server.serverId] = true
            transports[server.serverId] = InProcessMcpTransport(
                server = server,
                onLog = { level, msg -> appendLog(server.serverId, level, msg) },
                dispatchCall = { toolName, args, confirmed ->
                    server.callTool(toolName, args, confirmed)
                }
            )
        }
        publishStatuses()
        scope.launch {
            try {
                val saved = mcpDao.getConfigsOnce().associateBy { it.serverId }
                servers.forEach { srv ->
                    val cfg = saved[srv.serverId]
                    val alreadyOverridden = userOverriddenServers.contains(srv.serverId)
                    if (cfg == null) {
                        val effectiveEnabled = enabledMap[srv.serverId] ?: true
                        mcpDao.upsertConfig(
                            McpServerConfigEntity(
                                serverId = srv.serverId,
                                displayName = srv.displayName,
                                enabled = effectiveEnabled,
                                preferredPort = srv.preferredPort,
                                description = srv.description
                            )
                        )
                        if (!alreadyOverridden) {
                            enabledMap[srv.serverId] = effectiveEnabled
                        }
                    } else if (!alreadyOverridden) {
                        enabledMap[srv.serverId] = cfg.enabled
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                publishStatuses()
            }
        }
    }

    suspend fun startServer(serverId: String): Result<String> = withContext(Dispatchers.IO) {
        val transport = transports[serverId]
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown MCP server: $serverId"))
        if (enabledMap[serverId] != true) {
            return@withContext Result.failure(
                IllegalStateException("$serverId is disabled in MCP Tools settings.")
            )
        }
        return@withContext try {
            val url = transport.start()
            val healthy = pingTransport(transport)
            publishStatuses()
            if (healthy) {
                Result.success(url)
            } else {
                appendLog(serverId, "ERROR", "In-process MCP health ping returned unexpected response.")
                Result.failure(IllegalStateException("$serverId failed in-process health ping."))
            }
        } catch (e: Exception) {
            appendLog(serverId, "ERROR", "Startup failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun stopServer(serverId: String) = withContext(Dispatchers.IO) {
        transports[serverId]?.stop()
        publishStatuses()
    }

    suspend fun setServerEnabled(serverId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        userOverriddenServers.add(serverId)
        enabledMap[serverId] = enabled
        val srv = servers.firstOrNull { it.serverId == serverId }
        if (srv != null) {
            mcpDao.upsertConfig(
                McpServerConfigEntity(
                    serverId = srv.serverId,
                    displayName = srv.displayName,
                    enabled = enabled,
                    preferredPort = srv.preferredPort,
                    description = srv.description
                )
            )
        } else {
            mcpDao.setEnabled(serverId, enabled)
        }
        if (!enabled) {
            transports[serverId]?.stop()
        } else {
            runCatching { transports[serverId]?.start() }
        }
        appendLog(serverId, "INFO", if (enabled) "Server enabled" else "Server disabled by user")
        publishStatuses()
    }

    /**
     * Starts all requested MCP servers with strict failure isolation:
     * if one server is disabled or throws during startup, we record a warning and
     * continue starting the remaining servers instead of aborting the agent task.
     */
    suspend fun startRequiredServersWithReport(requiredIds: Set<String>): Result<McpStartupReport> =
        withContext(Dispatchers.IO) {
            val readyIds = mutableListOf<String>()
            val readyTools = mutableListOf<McpToolDescriptor>()
            val warnings = mutableListOf<String>()

            for (id in requiredIds) {
                val server = servers.firstOrNull { it.serverId == id }
                if (server == null) {
                    val warn = "Skipped unknown MCP server '$id'."
                    warnings += warn
                    appendLog(id, "WARN", warn)
                    continue
                }
                if (enabledMap[id] != true) {
                    val warn = "Skipped disabled MCP server '${server.displayName}' ($id)."
                    warnings += warn
                    appendLog(id, "WARN", warn)
                    continue
                }
                val started = startServer(id)
                if (started.isFailure) {
                    val reason = started.exceptionOrNull()?.message ?: "Startup error"
                    val warn = "MCP server '${server.displayName}' unavailable: $reason"
                    warnings += warn
                    appendLog(id, "WARN", warn)
                    continue
                }
                readyIds += id
                readyTools += server.tools
            }

            if (readyIds.isEmpty()) {
                val summary = if (warnings.isNotEmpty()) {
                    warnings.joinToString(" ")
                } else {
                    "No local MCP servers are enabled. Enable at least one server in MCP Tools."
                }
                return@withContext Result.failure(IllegalStateException(summary))
            }

            Result.success(
                McpStartupReport(
                    readyServerIds = readyIds,
                    readyTools = readyTools,
                    warnings = warnings
                )
            )
        }

    suspend fun startRequiredServers(requiredIds: Set<String>): Result<List<McpToolDescriptor>> {
        return startRequiredServersWithReport(requiredIds).map { it.readyTools }
    }

    suspend fun callToolViaLoopbackMcp(
        toolName: String,
        arguments: Map<String, String>,
        confirmed: Boolean = false
    ): McpToolCallResult = withContext(Dispatchers.IO) {
        val server = servers.firstOrNull { s -> s.tools.any { it.name == toolName } }
            ?: return@withContext McpToolCallResult(false, "No MCP server provides tool '$toolName'.")

        if (enabledMap[server.serverId] != true) {
            return@withContext McpToolCallResult(false, "Server '${server.displayName}' is disabled.")
        }
        val transport = transports[server.serverId]
            ?: return@withContext McpToolCallResult(false, "Transport missing for ${server.serverId}.")
        if (!transport.isRunning) {
            val startRes = startServer(server.serverId)
            if (startRes.isFailure) {
                return@withContext McpToolCallResult(
                    false,
                    "Could not start ${server.displayName}: ${startRes.exceptionOrNull()?.message}"
                )
            }
        }

        val rpcPayload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", System.currentTimeMillis())
            put("method", "tools/call")
            put("params", buildJsonObject {
                put("name", toolName)
                put("confirmed", confirmed)
                put("arguments", buildJsonObject {
                    arguments.forEach { (k, v) -> put(k, v) }
                })
            })
        }.toString()

        return@withContext try {
            val raw = transport.handleJsonRpc(transport.authToken(), rpcPayload)
            val obj = json.parseToJsonElement(raw) as JsonObject
            val resultObj = obj["result"] as? JsonObject
                ?: run {
                    val errMsg = ((obj["error"] as? JsonObject)?.get("message") as? JsonPrimitive)?.content
                        ?: "Invalid MCP RPC response: $raw"
                    return@withContext McpToolCallResult(false, errMsg)
                }
            val success = (resultObj["success"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
            val isError = (resultObj["isError"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: !success
            val output = (resultObj["output"] as? JsonPrimitive)?.content.orEmpty()
            val confirmPrompt = (resultObj["requiresConfirmationPrompt"] as? JsonPrimitive)?.content
            McpToolCallResult(success, output, isError, confirmPrompt)
        } catch (e: Exception) {
            appendLog(server.serverId, "ERROR", "In-process MCP call failed ($toolName): ${e.message}")
            McpToolCallResult(false, "Local MCP call failed: ${e.message}")
        }
    }

    fun getAllToolDescriptors(): List<McpToolDescriptor> = servers.flatMap { it.tools }

    suspend fun clearLogs() = withContext(Dispatchers.IO) { mcpDao.clearLogs() }

    private suspend fun pingTransport(transport: InProcessMcpTransport): Boolean {
        return try {
            val raw = transport.handleJsonRpc(
                token = transport.authToken(),
                body = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""
            )
            val obj = json.parseToJsonElement(raw) as JsonObject
            val res = obj["result"] as? JsonObject
            (res?.get("status") as? JsonPrimitive)?.content == "ok"
        } catch (_: Exception) {
            false
        }
    }

    private fun appendLog(serverId: String, level: String, message: String) {
        scope.launch {
            runCatching {
                mcpDao.insertLog(McpServerLogEntity(serverId = serverId, level = level, message = message))
            }
        }
    }

    private fun publishStatuses() {
        _statuses.value = servers.map { srv ->
            val transport = transports[srv.serverId]
            McpServerRuntimeStatus(
                serverId = srv.serverId,
                displayName = srv.displayName,
                description = srv.description,
                enabled = enabledMap[srv.serverId] ?: true,
                isRunning = transport?.isRunning ?: false,
                endpointUrl = transport?.endpointUrl ?: "stopped",
                tools = srv.tools
            )
        }
    }

    fun stopAll() {
        transports.values.forEach { it.stop() }
        publishStatuses()
    }
}
