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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class McpServerRuntimeStatus(
    val serverId: String,
    val displayName: String,
    val description: String,
    val enabled: Boolean,
    val isRunning: Boolean,
    val endpointUrl: String,
    val tools: List<McpToolDescriptor>
)

/**
 * Manages all 9 built-in localhost-only MCP servers, persists enable/disable state
 * and execution logs in Room, and exposes an authentic JSON-RPC 2.0 loopback McpClient.
 */
class LocalMcpServerManager(
    private val servers: List<LocalMcpServer>,
    private val mcpDao: McpServerDao
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
    private val json = Json { ignoreUnknownKeys = true }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val endpoints = mutableMapOf<String, LoopbackMcpHttpEndpoint>()
    private val enabledMap = mutableMapOf<String, Boolean>()

    private val _statuses = MutableStateFlow<List<McpServerRuntimeStatus>>(emptyList())
    val statuses: StateFlow<List<McpServerRuntimeStatus>> = _statuses.asStateFlow()

    val logsFlow: Flow<List<McpServerLogEntity>> = mcpDao.observeLogs()

    init {
        servers.forEach { server ->
            enabledMap[server.serverId] = true
            endpoints[server.serverId] = LoopbackMcpHttpEndpoint(
                server = server,
                onLog = { level, msg -> appendLog(server.serverId, level, msg) },
                dispatchCall = { toolName, args, confirmed ->
                    server.callTool(toolName, args, confirmed)
                }
            )
        }
        scope.launch {
            try {
                val saved = mcpDao.getConfigsOnce().associateBy { it.serverId }
                servers.forEach { srv ->
                    val cfg = saved[srv.serverId]
                    if (cfg == null) {
                        mcpDao.upsertConfig(
                            McpServerConfigEntity(
                                serverId = srv.serverId,
                                displayName = srv.displayName,
                                enabled = true,
                                preferredPort = srv.preferredPort,
                                description = srv.description
                            )
                        )
                        enabledMap[srv.serverId] = true
                    } else {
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
        val ep = endpoints[serverId]
            ?: return@withContext Result.failure(IllegalArgumentException("Unknown MCP server: $serverId"))
        if (enabledMap[serverId] != true) {
            return@withContext Result.failure(
                IllegalStateException("${serverId} is disabled in MCP Tools settings.")
            )
        }
        return@withContext try {
            ep.start()
            val healthy = pingEndpoint(ep)
            publishStatuses()
            if (healthy) {
                Result.success(ep.endpointUrl)
            } else {
                Result.failure(IllegalStateException("$serverId failed localhost health ping."))
            }
        } catch (e: Exception) {
            appendLog(serverId, "ERROR", "Startup failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun stopServer(serverId: String) = withContext(Dispatchers.IO) {
        endpoints[serverId]?.stop()
        publishStatuses()
    }

    suspend fun setServerEnabled(serverId: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        enabledMap[serverId] = enabled
        mcpDao.setEnabled(serverId, enabled)
        if (!enabled) {
            endpoints[serverId]?.stop()
        } else {
            runCatching { endpoints[serverId]?.start() }
        }
        appendLog(serverId, "INFO", if (enabled) "Server enabled" else "Server disabled by user")
        publishStatuses()
    }

    suspend fun startRequiredServers(requiredIds: Set<String>): Result<List<McpToolDescriptor>> =
        withContext(Dispatchers.IO) {
            val readyTools = mutableListOf<McpToolDescriptor>()
            for (id in requiredIds) {
                if (enabledMap[id] != true) {
                    return@withContext Result.failure(
                        IllegalStateException("Required local MCP server '$id' is disabled. Enable it in MCP Tools.")
                    )
                }
                val started = startServer(id)
                if (started.isFailure) {
                    return@withContext Result.failure(
                        started.exceptionOrNull() ?: IllegalStateException("Failed to start $id")
                    )
                }
                val server = servers.first { it.serverId == id }
                readyTools += server.tools
            }
            Result.success(readyTools)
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
        val ep = endpoints[server.serverId]
            ?: return@withContext McpToolCallResult(false, "Endpoint missing for ${server.serverId}.")
        if (!ep.isRunning) {
            val startRes = startServer(server.serverId)
            if (startRes.isFailure) {
                return@withContext McpToolCallResult(false, "Could not start ${server.displayName}: ${startRes.exceptionOrNull()?.message}")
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
            val req = Request.Builder()
                .url(ep.endpointUrl)
                .addHeader("X-LocalMind-MCP-Token", ep.authToken())
                .post(rpcPayload.toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val obj = json.parseToJsonElement(raw) as JsonObject
                val resultObj = obj["result"] as? JsonObject
                    ?: return@withContext McpToolCallResult(false, "Invalid MCP RPC response: $raw")
                val success = (resultObj["success"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
                val isError = (resultObj["isError"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: !success
                val output = (resultObj["output"] as? JsonPrimitive)?.content.orEmpty()
                val confirmPrompt = (resultObj["requiresConfirmationPrompt"] as? JsonPrimitive)?.content
                McpToolCallResult(success, output, isError, confirmPrompt)
            }
        } catch (e: Exception) {
            appendLog(server.serverId, "ERROR", "RPC call failed ($toolName): ${e.message}")
            McpToolCallResult(false, "Localhost MCP call failed: ${e.message}")
        }
    }

    fun getAllToolDescriptors(): List<McpToolDescriptor> = servers.flatMap { it.tools }

    suspend fun clearLogs() = withContext(Dispatchers.IO) { mcpDao.clearLogs() }

    private fun pingEndpoint(ep: LoopbackMcpHttpEndpoint): Boolean {
        return try {
            val req = Request.Builder()
                .url(ep.endpointUrl)
                .addHeader("X-LocalMind-MCP-Token", ep.authToken())
                .post("""{"jsonrpc":"2.0","id":1,"method":"ping"}""".toRequestBody("application/json".toMediaType()))
                .build()
            httpClient.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    private fun appendLog(serverId: String, level: String, message: String) {
        scope.launch {
            mcpDao.insertLog(McpServerLogEntity(serverId = serverId, level = level, message = message))
        }
    }

    private fun publishStatuses() {
        _statuses.value = servers.map { srv ->
            val ep = endpoints[srv.serverId]
            McpServerRuntimeStatus(
                serverId = srv.serverId,
                displayName = srv.displayName,
                description = srv.description,
                enabled = enabledMap[srv.serverId] ?: true,
                isRunning = ep?.isRunning ?: false,
                endpointUrl = ep?.endpointUrl ?: "stopped",
                tools = srv.tools
            )
        }
    }

    fun stopAll() {
        endpoints.values.forEach { it.stop() }
        publishStatuses()
    }
}
