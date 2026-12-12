package com.owlex.ai.mcp

import com.owlex.ai.AppLog
import com.owlex.ai.BuildConfig
import com.owlex.ai.linux.LinuxEnv
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** A tool a connector offers: its name, what it does, and the JSON schema of its arguments. */
data class McpTool(val name: String, val description: String, val schema: JSONObject)

/** What a tool call gave back, as text for the model and the user. */
data class McpResult(val text: String, val isError: Boolean)

class McpError(message: String) : Exception(message)

/**
 * One live connection to a connector, over either transport. It speaks MCP's JSON-RPC:
 * initialize, then tools/list and tools/call.
 */
abstract class McpConnection {
    protected val ids = AtomicInteger(1)
    var serverName: String = ""
        protected set
    abstract val alive: Boolean

    /** Sends [method] and waits for its result (or throws [McpError]). */
    abstract suspend fun request(method: String, params: JSONObject = JSONObject(), timeoutMs: Long = 60_000): JSONObject
    abstract suspend fun notify(method: String, params: JSONObject = JSONObject())
    abstract fun close()

    suspend fun initialize(timeoutMs: Long) {
        val result = request(
            "initialize",
            JSONObject()
                .put("protocolVersion", PROTOCOL)
                .put("capabilities", JSONObject().put("roots", JSONObject().put("listChanged", false)))
                .put("clientInfo", JSONObject().put("name", "OwlexAi").put("version", BuildConfig.VERSION_NAME)),
            timeoutMs
        )
        serverName = result.optJSONObject("serverInfo")?.optString("name").orEmpty()
        notify("notifications/initialized")
    }

    suspend fun listTools(): List<McpTool> {
        val out = mutableListOf<McpTool>()
        var cursor: String? = null
        do {
            val params = JSONObject().apply { cursor?.let { put("cursor", it) } }
            val r = request("tools/list", params)
            val tools = r.optJSONArray("tools") ?: JSONArray()
            for (i in 0 until tools.length()) {
                val t = tools.getJSONObject(i)
                out += McpTool(t.getString("name"), t.optString("description"), t.optJSONObject("inputSchema") ?: JSONObject())
            }
            cursor = r.optString("nextCursor").ifEmpty { null }
        } while (cursor != null && out.size < 500)
        return out
    }

    suspend fun callTool(name: String, arguments: JSONObject): McpResult {
        val r = request("tools/call", JSONObject().put("name", name).put("arguments", arguments), 180_000)
        val parts = mutableListOf<String>()
        r.optJSONArray("content")?.let { content ->
            for (i in 0 until content.length()) {
                val c = content.getJSONObject(i)
                when (c.optString("type")) {
                    "text" -> parts += c.optString("text")
                    "image" -> parts += "[picture: ${c.optString("mimeType")}]"
                    "audio" -> parts += "[audio: ${c.optString("mimeType")}]"
                    "resource" -> c.optJSONObject("resource")?.let { res -> parts += res.optString("text").ifEmpty { res.optString("uri") } }
                    "resource_link" -> parts += "${c.optString("name")}: ${c.optString("uri")}"
                    else -> parts += c.toString()
                }
            }
        }
        if (parts.isEmpty()) r.optJSONObject("structuredContent")?.let { parts += it.toString(2) }
        return McpResult(parts.joinToString("\n").ifBlank { "(no output)" }, r.optBoolean("isError"))
    }

    /** What a server asks of the app: answered so it does not wait. */
    protected fun answerFor(message: JSONObject): JSONObject? {
        if (!message.has("method") || !message.has("id")) return null
        val reply = JSONObject().put("jsonrpc", "2.0").put("id", message.get("id"))
        return when (message.getString("method")) {
            "ping" -> reply.put("result", JSONObject())
            "roots/list" -> reply.put("result", JSONObject().put("roots", JSONArray().put(JSONObject().put("uri", "file:///root").put("name", "root"))))
            else -> reply.put("error", JSONObject().put("code", -32601).put("message", "Not supported by OwlexAi"))
        }
    }

    companion object {
        const val PROTOCOL = "2025-06-18"

        fun resultOf(message: JSONObject): JSONObject {
            message.optJSONObject("error")?.let { e -> throw McpError(e.optString("message").ifEmpty { e.toString() }) }
            return message.optJSONObject("result") ?: JSONObject()
        }
    }
}

/** A remote connector over HTTP: each message is a POST; replies come as JSON or as an event stream. */
class HttpMcp(private val url: String, private val headers: Map<String, String>) : McpConnection() {
    private var session: String? = null
    private var initialized = false
    override val alive: Boolean get() = initialized

    override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject = withContext(Dispatchers.IO) {
        val id = ids.getAndIncrement()
        val body = JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params)
        val reply = post(body, id, timeoutMs) ?: throw McpError("$method: no answer")
        if (method == "initialize") initialized = true
        resultOf(reply)
    }

    override suspend fun notify(method: String, params: JSONObject) {
        withContext(Dispatchers.IO) { runCatching { post(JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params), null, 30_000) } }
    }

    private fun post(body: JSONObject, id: Int?, timeoutMs: Long): JSONObject? {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20_000
            readTimeout = timeoutMs.toInt()
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json, text/event-stream")
            setRequestProperty("User-Agent", "OwlexAi/${BuildConfig.VERSION_NAME}")
            session?.let { setRequestProperty("Mcp-Session-Id", it) }
            if (initialized) setRequestProperty("MCP-Protocol-Version", PROTOCOL)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            c.getHeaderField("Mcp-Session-Id")?.let { session = it }
            if (code == 202 || code == 204) return null
            if (code !in 200..299) {
                val text = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty().take(300)
                throw McpError(
                    when (code) {
                        401 -> "The key was refused (401). Check it in the connector's settings."
                        403 -> "Not allowed (403). The key may lack a permission."
                        404 -> "Not found at this address (404)."
                        else -> "HTTP $code${if (text.isNotBlank()) ": $text" else ""}"
                    }
                )
            }
            val type = c.contentType.orEmpty()
            return if (type.startsWith("text/event-stream")) {
                // Events until the one that answers this request.
                c.inputStream.bufferedReader().use { reader ->
                    val data = StringBuilder()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.startsWith("data:")) data.append(line.removePrefix("data:").trim())
                        else if (line.isEmpty() && data.isNotEmpty()) {
                            val message = runCatching { JSONObject(data.toString()) }.getOrNull()
                            data.setLength(0)
                            if (message != null && id != null && message.opt("id")?.toString() == id.toString() && !message.has("method")) return message
                        }
                    }
                    null
                }
            } else {
                val text = c.inputStream.bufferedReader().readText().trim()
                if (text.isEmpty()) null
                else if (text.startsWith("[")) {
                    val all = JSONArray(text)
                    (0 until all.length()).map { all.getJSONObject(it) }.firstOrNull { it.opt("id")?.toString() == id?.toString() }
                } else JSONObject(text)
            }
        } finally {
            c.disconnect()
        }
    }

    override fun close() {
        initialized = false
        val s = session ?: return
        session = null
        // Ends the session on the server, quietly.
        Thread {
            runCatching {
                (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "DELETE"
                    connectTimeout = 5_000
                    setRequestProperty("Mcp-Session-Id", s)
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                }.let { it.responseCode; it.disconnect() }
            }
        }.start()
    }
}

/** A local connector: a program inside a Linux, one JSON message a line on stdin and stdout. */
class StdioMcp(
    private val env: LinuxEnv.Env, private val command: String, private val vars: Map<String, String>, private val tag: String,
    /** Each line the program writes to stderr (download progress, logs), for the install view. */
    private val onLog: (String) -> Unit = {}
) : McpConnection() {
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val errors = StringBuffer()
    override val alive: Boolean get() = process?.isAlive == true

    fun start() {
        val exports = vars.entries.joinToString("") { (k, v) -> "export $k=${quote(v)}; " }
        val line = "export PATH=/root/.local/bin:\$PATH; $exports exec $command"
        val p = ProcessBuilder(LinuxEnv.prootArgs(env, listOf(LinuxEnv.shellOf(env), "-lc", line), term = "dumb"))
            .also { it.environment().putAll(LinuxEnv.hostEnv()) }
            .start()
        process = p
        writer = p.outputStream.bufferedWriter()
        Thread({
            runCatching {
                p.inputStream.bufferedReader().forEachLine { text ->
                    val message = runCatching { JSONObject(text) }.getOrNull() ?: return@forEachLine
                    answerFor(message)?.let { send(it) }
                    val id = message.opt("id")?.toString()
                    if (id != null && !message.has("method")) waiting.remove(id)?.complete(message)
                }
            }
            val reason = errors.toString().trim().lines().takeLast(6).joinToString("\n").ifEmpty { "it stopped" }
            waiting.values.forEach { it.completeExceptionally(McpError(reason)) }
            waiting.clear()
        }, "mcp-$tag-out").start()
        Thread({
            runCatching {
                p.errorStream.bufferedReader().forEachLine { text ->
                    if (errors.length > 8000) errors.delete(0, 4000)
                    errors.append(text).append('\n')
                    onLog(text)
                }
            }
        }, "mcp-$tag-err").start()
    }

    private fun send(message: JSONObject) {
        synchronized(this) {
            val w = writer ?: throw McpError("not started")
            w.write(message.toString())
            w.write("\n")
            w.flush()
        }
    }

    override suspend fun request(method: String, params: JSONObject, timeoutMs: Long): JSONObject {
        val id = ids.getAndIncrement()
        val answer = CompletableDeferred<JSONObject>()
        waiting[id.toString()] = answer
        withContext(Dispatchers.IO) {
            runCatching { send(JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params)) }
                .onFailure { waiting.remove(id.toString()); throw McpError("Could not reach the program: ${it.message}") }
        }
        val reply = try {
            withTimeout(timeoutMs) { answer.await() }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            waiting.remove(id.toString())
            throw McpError("$method took too long${lastError()}")
        }
        return resultOf(reply)
    }

    override suspend fun notify(method: String, params: JSONObject) {
        withContext(Dispatchers.IO) { runCatching { send(JSONObject().put("jsonrpc", "2.0").put("method", method).put("params", params)) } }
    }

    fun lastError(): String = errors.toString().trim().lines().lastOrNull { it.isNotBlank() }?.let { ": ${it.take(200)}" } ?: ""

    override fun close() {
        runCatching { writer?.close() }
        process?.destroy()
        process = null
        AppLog.i("Mcp", "$tag stopped")
    }

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
