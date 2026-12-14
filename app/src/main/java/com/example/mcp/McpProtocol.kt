package com.example.mcp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
data class McpToolParamSchema(
    val name: String,
    val type: String,
    val description: String,
    val required: Boolean = true
)

@Serializable
data class McpToolDescriptor(
    val name: String,
    val serverId: String,
    val description: String,
    val parameters: List<McpToolParamSchema>,
    val requiresUserConfirmation: Boolean = false
)

data class McpToolCallResult(
    val success: Boolean,
    val output: String,
    val isError: Boolean = !success,
    val requiresConfirmationPrompt: String? = null
)

interface LocalMcpServer {
    val serverId: String
    val displayName: String
    val description: String
    val preferredPort: Int
    val tools: List<McpToolDescriptor>

    suspend fun callTool(
        toolName: String,
        arguments: Map<String, String>,
        confirmed: Boolean = false
    ): McpToolCallResult
}

/**
 * Reliable in-process JSON-RPC 2.0 MCP transport.
 * Avoids Android cleartext localhost restrictions, port collisions, socket startup races,
 * and background network policies while preserving full JSON-RPC 2.0 protocol framing,
 * per-session token validation, and structured Room audit logging.
 */
class InProcessMcpTransport(
    private val server: LocalMcpServer,
    private val onLog: (level: String, message: String) -> Unit,
    private val dispatchCall: suspend (toolName: String, args: Map<String, String>, confirmed: Boolean) -> McpToolCallResult
) {
    private val running = AtomicBoolean(false)
    private val sessionNonce: String = UUID.randomUUID().toString()
    private val json = Json { ignoreUnknownKeys = true }

    val endpointUrl: String
        get() = if (running.get()) "in-process://${server.serverId}" else "stopped"

    val isRunning: Boolean get() = running.get()

    fun start(): String {
        if (!running.getAndSet(true)) {
            onLog("INFO", "Started ${server.displayName} via $endpointUrl")
        }
        return endpointUrl
    }

    fun stop() {
        if (running.getAndSet(false)) {
            onLog("INFO", "Stopped ${server.displayName}")
        }
    }

    fun authToken(): String = sessionNonce

    suspend fun handleJsonRpc(token: String, body: String): String {
        if (!running.get()) {
            return """{"jsonrpc":"2.0","error":{"code":-32002,"message":"Server ${server.serverId} is stopped"}}"""
        }
        if (token != sessionNonce) {
            return """{"jsonrpc":"2.0","error":{"code":-32001,"message":"Unauthorized MCP token"}}"""
        }
        return try {
            val obj = json.parseToJsonElement(body) as JsonObject
            val id = obj["id"] ?: JsonPrimitive(1)
            val method = (obj["method"] as? JsonPrimitive)?.content.orEmpty()
            val params = obj["params"] as? JsonObject

            when (method) {
                "ping" -> buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("result", buildJsonObject {
                        put("status", "ok")
                        put("serverId", server.serverId)
                        put("transport", "in-process")
                    })
                }.toString()

                "tools/list" -> buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("result", buildJsonObject {
                        put("tools", json.encodeToJsonElement(
                            kotlinx.serialization.builtins.ListSerializer(McpToolDescriptor.serializer()),
                            server.tools
                        ))
                    })
                }.toString()

                "tools/call" -> {
                    val toolName = (params?.get("name") as? JsonPrimitive)?.content.orEmpty()
                    val confirmed = (params?.get("confirmed") as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
                    val argsObj = params?.get("arguments") as? JsonObject
                    val argsMap = argsObj?.mapValues { (_, v) ->
                        (v as? JsonPrimitive)?.content ?: v.toString()
                    }.orEmpty()

                    onLog("INFO", "JSON-RPC tools/call -> $toolName")
                    val res = runCatching {
                        dispatchCall(toolName, argsMap, confirmed)
                    }.getOrElse { err ->
                        onLog("ERROR", "Tool $toolName failed: ${err.message}")
                        McpToolCallResult(false, "Tool execution error: ${err.message}")
                    }
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id)
                        put("result", buildJsonObject {
                            put("success", res.success)
                            put("isError", res.isError)
                            put("output", res.output)
                            res.requiresConfirmationPrompt?.let { put("requiresConfirmationPrompt", it) }
                        })
                    }.toString()
                }

                else -> """{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"Method not found: $method"}}"""
            }
        } catch (e: Exception) {
            onLog("ERROR", "Malformed MCP request: ${e.message}")
            """{"jsonrpc":"2.0","error":{"code":-32700,"message":"Parse error: ${e.message}"}}"""
        }
    }
}

/**
 * Legacy localhost-only (127.0.0.1) HTTP/JSON-RPC 2.0 MCP Server wrapper.
 * Strictly binds to InetAddress.getLoopbackAddress() (never 0.0.0.0) and requires
 * a per-session bearer token so external network hosts or apps cannot invoke tools.
 */
class LoopbackMcpHttpEndpoint(
    private val server: LocalMcpServer,
    private val onLog: (level: String, message: String) -> Unit,
    private val dispatchCall: suspend (toolName: String, args: Map<String, String>, confirmed: Boolean) -> McpToolCallResult
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    private val sessionNonce: String = UUID.randomUUID().toString()
    private val json = Json { ignoreUnknownKeys = true }

    var actualPort: Int = -1
        private set

    val endpointUrl: String
        get() = if (actualPort > 0) "http://127.0.0.1:$actualPort/mcp" else "stopped"

    val isRunning: Boolean get() = running.get()

    fun start(): Int {
        if (running.get() && actualPort > 0) return actualPort
        val loopback = InetAddress.getLoopbackAddress()
        val socket = try {
            ServerSocket(server.preferredPort, 16, loopback)
        } catch (_: Exception) {
            ServerSocket(0, 16, loopback)
        }
        serverSocket = socket
        actualPort = socket.localPort
        running.set(true)
        onLog("INFO", "Bound ${server.displayName} strictly to $endpointUrl")

        executor.execute {
            while (running.get()) {
                try {
                    val client = socket.accept()
                    executor.execute { handleClient(client) }
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }
        return actualPort
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        actualPort = -1
        onLog("INFO", "Stopped ${server.displayName}")
    }

    fun authToken(): String = sessionNonce

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10_000
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))

            val requestLine = reader.readLine() ?: return
            val headers = mutableMapOf<String, String>()
            while (true) {
                val hdrLine = reader.readLine() ?: break
                if (hdrLine.isEmpty()) break
                val idx = hdrLine.indexOf(':')
                if (idx > 0) {
                    headers[hdrLine.substring(0, idx).trim().lowercase()] = hdrLine.substring(idx + 1).trim()
                }
            }

            // Validate localhost origin & session token
            val token = headers["x-localmind-mcp-token"]
            if (token != sessionNonce) {
                writeHttp(writer, 401, """{"jsonrpc":"2.0","error":{"code":-32001,"message":"Unauthorized MCP token"}}""")
                return
            }

            val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
            val bodyChars = CharArray(contentLen)
            var totalRead = 0
            while (totalRead < contentLen) {
                val r = reader.read(bodyChars, totalRead, contentLen - totalRead)
                if (r == -1) break
                totalRead += r
            }
            val body = String(bodyChars, 0, totalRead)

            val responseJson = if (requestLine.startsWith("POST")) {
                processJsonRpc(body)
            } else {
                """{"jsonrpc":"2.0","error":{"code":-32600,"message":"Use POST JSON-RPC 2.0"}}"""
            }
            writeHttp(writer, 200, responseJson)
        }
    }

    private fun processJsonRpc(body: String): String {
        return try {
            val obj = json.parseToJsonElement(body) as JsonObject
            val id = obj["id"] ?: JsonPrimitive(1)
            val method = (obj["method"] as? JsonPrimitive)?.content.orEmpty()
            val params = obj["params"] as? JsonObject

            when (method) {
                "ping" -> buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("result", buildJsonObject {
                        put("status", "ok")
                        put("serverId", server.serverId)
                    })
                }.toString()

                "tools/list" -> buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("result", buildJsonObject {
                        put("tools", json.encodeToJsonElement(
                            kotlinx.serialization.builtins.ListSerializer(McpToolDescriptor.serializer()),
                            server.tools
                        ))
                    })
                }.toString()

                "tools/call" -> {
                    val toolName = (params?.get("name") as? JsonPrimitive)?.content.orEmpty()
                    val confirmed = (params?.get("confirmed") as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
                    val argsObj = params?.get("arguments") as? JsonObject
                    val argsMap = argsObj?.mapValues { (_, v) ->
                        (v as? JsonPrimitive)?.content ?: v.toString()
                    }.orEmpty()

                    onLog("INFO", "JSON-RPC tools/call -> $toolName")
                    val res = kotlinx.coroutines.runBlocking {
                        runCatching {
                            dispatchCall(toolName, argsMap, confirmed)
                        }.getOrElse { err ->
                            McpToolCallResult(false, "Tool execution error: ${err.message}")
                        }
                    }
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", id)
                        put("result", buildJsonObject {
                            put("success", res.success)
                            put("isError", res.isError)
                            put("output", res.output)
                            res.requiresConfirmationPrompt?.let { put("requiresConfirmationPrompt", it) }
                        })
                    }.toString()
                }

                else -> """{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"Method not found: $method"}}"""
            }
        } catch (e: Exception) {
            onLog("ERROR", "Malformed MCP request: ${e.message}")
            """{"jsonrpc":"2.0","error":{"code":-32700,"message":"Parse error: ${e.message}"}}"""
        }
    }

    private fun writeHttp(writer: BufferedWriter, code: Int, jsonBody: String) {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        writer.write("HTTP/1.1 $code OK\r\n")
        writer.write("Content-Type: application/json; charset=utf-8\r\n")
        writer.write("Content-Length: ${bytes.size}\r\n")
        writer.write("Connection: close\r\n\r\n")
        writer.write(jsonBody)
        writer.flush()
    }
}
