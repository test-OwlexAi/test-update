package com.owlex.ai.mcp

import android.content.Context
import com.owlex.ai.AppLog
import com.owlex.ai.linux.LinuxEnv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * A connector the user added: where it is (an address, or a program to run in Linux), the
 * keys it needs, and where it is on: every plain chat ([CHATS]) and/or chosen projects
 * ("project-<id>").
 */
data class McpServer(
    val id: String,
    val name: String,
    val brand: String,
    val url: String? = null,
    val command: String? = null,
    val runtime: McpCatalog.Runtime? = null,
    /** Values of the catalog's fields, or of a custom connector's key. Kept on this phone. */
    val values: Map<String, String> = emptyMap(),
    val enabledIn: Set<String> = emptySet(),
    /** A custom connector's own header, e.g. "Authorization". */
    val header: String? = null,
    val prefix: String = ""
) {
    val local: Boolean get() = command != null
    val catalog: McpCatalog.Entry? get() = McpCatalog.byId(id)
}

/**
 * The user's connectors (MCP servers): kept in the app's private files, connected when a
 * chat needs them, their tools offered to Owly, their use counted per day.
 */
object Mcp {
    private const val TAG = "Mcp"
    /** Where a connector is on in every chat outside projects. */
    const val CHATS = "chats"

    sealed interface Status {
        data object Off : Status
        data class Connecting(val line: String) : Status
        data class Ready(val tools: List<McpTool>) : Status
        data class Failed(val reason: String) : Status
    }

    /** Calls of one connector today. */
    data class Usage(val calls: Int = 0, val errors: Int = 0, val chars: Long = 0, val last: Long = 0)

    private lateinit var app: Context
    private val file: File get() = File(app.filesDir, "connectors.json")

    private val _servers = MutableStateFlow<List<McpServer>>(emptyList())
    val servers: StateFlow<List<McpServer>> = _servers.asStateFlow()

    private val _status = MutableStateFlow<Map<String, Status>>(emptyMap())
    /** Of each connection: "<id>" for remote ones, "<id>@<linux>" for local ones. */
    val status: StateFlow<Map<String, Status>> = _status.asStateFlow()

    private val _usage = MutableStateFlow<Map<String, Usage>>(emptyMap())
    val usage: StateFlow<Map<String, Usage>> = _usage.asStateFlow()

    private val connections = ConcurrentHashMap<String, McpConnection>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    fun init(context: Context) {
        app = context.applicationContext
        _servers.value = runCatching { read() }.getOrElse { AppLog.w(TAG, "Could not read connectors: ${it.message}"); emptyList() }
        _usage.value = readUsage()
        _broken.value = readBroken()
        connectAll()
    }

    /**
     * Connects every connector that is on somewhere, one after another, so they are ready
     * when a chat needs them: local ones in the Linux in use. A failure shows in the drawer.
     */
    fun connectAll() {
        checks.launch {
            val linux = LinuxEnv.selectedDistro()?.let(LinuxEnv::envOf)?.takeIf { it.rootfs.isDirectory }
            // A Linux installed before the tools came with it gets them now, once.
            if (linux != null) runCatching { prepareRuntimes(linux) }
            for (s in _servers.value.filter { it.enabledIn.isNotEmpty() }) {
                if (s.local && linux == null) continue
                runCatching { connect(s, if (s.local) linux else null) }
            }
            val failed = _servers.value.count { statusOf(it) is Status.Failed }
            AppLog.i(TAG, "Connected at start: ${_servers.value.size - failed} ready, $failed failed")
        }
    }

    /**
     * Starts the connectors on in [scope] in [env] in the background, without waiting: a
     * project's Linux runs its own copies, started when the project is opened so they are
     * ready by the first message.
     */
    fun warmUp(scope: String, env: LinuxEnv.Env?) {
        val servers = enabledFor(scope).filter { s -> (_status.value[keyOf(s, env)].let { it !is Status.Ready && it !is Status.Connecting && it !is Status.Failed }) && !(s.local && env == null) }
        if (servers.isEmpty()) return
        AppLog.i(TAG, "Starting ${servers.joinToString { it.name }} for $scope in ${env?.key ?: "no Linux"} ahead of use")
        servers.forEach { s -> checks.launch { runCatching { connect(s, if (s.local) env else null) } } }
    }

    /**
     * Installs what local connectors run on (Node.js 20+, uv) in [env] if missing, so a
     * connector added later starts in seconds. [onLine] hears which one is being installed.
     */
    suspend fun prepareRuntimes(env: LinuxEnv.Env, onLine: (String) -> Unit = {}) {
        // Node.js, then uv, then python3 (made from uv's own Python).
        for (runtime in McpCatalog.Runtime.values()) {
            if (shell(env, McpCatalog.checkOf(runtime), 30)) continue
            onLine("Installing ${runtime.label} for connectors")
            val started = System.currentTimeMillis()
            val tail = ArrayDeque<String>()
            shell(env, McpCatalog.setupOf(runtime), 900, tail = tail)
            val ok = shell(env, McpCatalog.checkOf(runtime), 30)
            AppLog.log(if (ok) "I" else "W", TAG, "${runtime.label} ${if (ok) "installed" else "could not be installed"} in ${env.key} in ${System.currentTimeMillis() - started} ms" +
                if (ok) "" else ": " + synchronized(tail) { tail.joinToString(" | ") }.take(600))
        }
    }

    /** One line of what [command] prints in [env], or null when it fails. */
    suspend fun output(env: LinuxEnv.Env, command: String, seconds: Long = 30): String? {
        val tail = ArrayDeque<String>()
        if (!shell(env, command, seconds, tail = tail)) return null
        return synchronized(tail) { tail.lastOrNull() }
    }

    /** The version of [runtime] in [env], or null when it is not there. */
    suspend fun versionOf(env: LinuxEnv.Env, runtime: McpCatalog.Runtime): String? =
        if (!shell(env, McpCatalog.checkOf(runtime), 30)) null else output(env, McpCatalog.versionOf(runtime))?.removePrefix("Python ")?.removePrefix("uv ")?.substringBefore(" (")

    suspend fun chromiumVersion(env: LinuxEnv.Env): String? =
        if (!shell(env, McpCatalog.CHROMIUM_CHECK, 150)) null else output(env, McpCatalog.CHROMIUM_VERSION)

    /** Installs [runtime] again from the start in [env]. True when it works afterwards. */
    suspend fun reinstall(env: LinuxEnv.Env, runtime: McpCatalog.Runtime, onLine: (String) -> Unit = {}): Boolean {
        AppLog.i(TAG, "Reinstalling ${runtime.label} in ${env.key}")
        shell(env, McpCatalog.removeOf(runtime), 60)
        val tail = ArrayDeque<String>()
        shell(env, McpCatalog.setupOf(runtime), 900, tail = tail, onLine = onLine)
        val ok = shell(env, McpCatalog.checkOf(runtime), 30)
        AppLog.log(if (ok) "I" else "W", TAG, "${runtime.label} ${if (ok) "reinstalled" else "could not be reinstalled"} in ${env.key}" +
            if (ok) "" else ": " + synchronized(tail) { tail.joinToString(" | ") }.take(600))
        return ok
    }

    /** What Chromium says when it does not start, for the log. */
    private suspend fun chromiumWhy(env: LinuxEnv.Env): String {
        val tail = ArrayDeque<String>()
        shell(env, McpCatalog.CHROMIUM_WHY, 150, tail = tail)
        return "; Chromium says: " + synchronized(tail) { tail.toList().takeLast(8).joinToString(" | ") }.take(800)
    }

    suspend fun installChromium(env: LinuxEnv.Env, onLine: (String) -> Unit = {}): Boolean {
        AppLog.i(TAG, "Installing Chromium in ${env.key}")
        val tail = ArrayDeque<String>()
        shell(env, McpCatalog.CHROMIUM_SETUP, 1800, tail = tail, onLine = onLine)
        val ok = shell(env, McpCatalog.CHROMIUM_CHECK, 150)
        AppLog.log(if (ok) "I" else "W", TAG, "Chromium ${if (ok) "installed" else "could not be installed"} in ${env.key}" +
            if (ok) "" else ": " + synchronized(tail) { tail.joinToString(" | ") }.take(600) + chromiumWhy(env))
        return ok
    }

    /** Runs [command] in [env] for the user (Linux settings), its lines to [onLine]. True when it ends with 0. */
    suspend fun runFor(env: LinuxEnv.Env, command: String, seconds: Long, onLine: (String) -> Unit): Boolean =
        shell(env, command, seconds, onLine = onLine)

    /** Some connector could not connect: the drawer shows a warning. */
    val anyFailed: kotlinx.coroutines.flow.Flow<Boolean> = _status.map { all ->
        all.any { (k, v) -> v is Status.Failed && k.substringBefore('@') !in _broken.value && _servers.value.any { it.id == k.substringBefore('@') && it.enabledIn.isNotEmpty() } }
    }

    /** How many connectors are connected now (anywhere), for the drawer. */
    val connectedCount: kotlinx.coroutines.flow.Flow<Int> = _status.map { all ->
        all.filterValues { it is Status.Ready }.keys.map { it.substringBefore('@') }.distinct().size
    }

    // ---- The list ----

    fun add(server: McpServer) {
        _servers.update { list -> list.filter { it.id != server.id } + server }
        save()
        AppLog.i(TAG, "Added ${server.name}${if (server.local) " (runs in Linux)" else ""}")
    }

    fun update(id: String, change: (McpServer) -> McpServer) {
        _servers.update { list -> list.map { if (it.id == id) change(it) else it } }
        save()
        disconnect(id)
    }

    fun remove(id: String) {
        disconnect(id)
        _servers.update { list -> list.filter { it.id != id } }
        if (id in _broken.value) { brokenPrefs.edit().remove(id).remove("$id|was").apply(); _broken.update { it - id } }
        save()
        AppLog.i(TAG, "Removed $id")
    }

    fun setEnabled(id: String, scope: String, on: Boolean) {
        // Turned on by hand: it gets another chance.
        if (on && id in _broken.value) { brokenPrefs.edit().remove(id).remove("$id|was").apply(); _broken.update { it - id } }
        _servers.update { list -> list.map { if (it.id == id) it.copy(enabledIn = if (on) it.enabledIn + scope else it.enabledIn - scope) else it } }
        save()
    }

    /**
     * Adds the catalog's [entry] (one that needs no key) and turns it on in [scope]; if it
     * was added already, it is only turned on there.
     */
    fun addFromCatalog(entry: McpCatalog.Entry, scope: String) {
        val had = byId(entry.id)
        if (had != null) setEnabled(entry.id, scope, true)
        else add(McpServer(entry.id, entry.name, entry.brand, entry.url, entry.command, entry.runtime, emptyMap(), setOf(scope)))
    }

    fun byId(id: String): McpServer? = _servers.value.firstOrNull { it.id == id }

    fun enabledFor(scope: String): List<McpServer> = _servers.value.filter { scope in it.enabledIn }

    /** The key a connection goes by: local programs run once per Linux. */
    fun keyOf(server: McpServer, env: LinuxEnv.Env?): String = if (server.local) "${server.id}@${env?.key ?: "-"}" else server.id

    /** The newest status of [server] in any Linux. */
    fun statusOf(server: McpServer): Status {
        val all = _status.value
        return all[server.id] ?: all.entries.filter { it.key.startsWith(server.id + "@") }.map { it.value }
            .let { s -> s.firstOrNull { it is Status.Ready } ?: s.firstOrNull { it is Status.Connecting } ?: s.firstOrNull() } ?: Status.Off
    }

    private fun setStatus(key: String, s: Status) = _status.update { it + (key to s) }

    /** Where [server] could not connect (a Linux, or online) and why; null when nowhere. */
    fun failureOf(server: McpServer): Pair<String, String>? = _status.value.entries
        .firstOrNull { (k, v) -> v is Status.Failed && (k == server.id || k.startsWith(server.id + "@")) }
        ?.let { (k, v) ->
            val where = k.substringAfter('@', "").let { w -> if (w.startsWith("project-")) "a project's Linux" else w.ifEmpty { "online" } }
            where to (v as Status.Failed).reason
        }

    private val _console = MutableStateFlow<Map<String, String>>(emptyMap())
    /**
     * What each connector's install and start printed, by its id: shown read-only, like a
     * terminal, while it installs. Keys never appear here: only the commands and their output.
     */
    val console: StateFlow<Map<String, String>> = _console.asStateFlow()

    private fun consoleLine(id: String, text: String) = _console.update { all ->
        val next = (all[id].orEmpty() + text.replace("\r", "\n") + "\n").let { if (it.length > 24_000) it.takeLast(20_000) else it }
        all + (id to next)
    }

    // ---- Connecting ----

    /**
     * The live connection of [server] (in [env] for a local one), connecting if needed;
     * [onLine] hears what it is doing ("Installing Node.js…").
     */
    suspend fun connect(server: McpServer, env: LinuxEnv.Env?, onLine: (String) -> Unit = {}): McpConnection {
        val key = keyOf(server, env)
        val lock = locks.getOrPut(key) { Mutex() }
        return lock.withLock {
            connections[key]?.takeIf { it.alive }?.let { return@withLock it }
            connections.remove(key)?.close()
            val started = System.currentTimeMillis()
            AppLog.i(TAG, "Connecting ${server.name} (${server.id}) ${if (server.local) "in ${env?.key ?: "no Linux"}: ${server.command}" else "at ${server.url}"}")
            try {
                val c = if (server.local) {
                    val linux = env ?: throw McpError("Needs a Linux: install one in Linux first")
                    // One local start at a time in a Linux: npx and uvx share their caches, and two
                    // downloads at once break each other.
                    startLocks.getOrPut(linux.key) { Mutex() }.withLock {
                        try {
                            startLocal(server, linux, key, onLine)
                        } catch (first: Exception) {
                            if (first is kotlinx.coroutines.CancellationException) throw first
                            // A second chance: a download or a start can hang or break once.
                            AppLog.w(TAG, "${server.name} did not start in ${linux.key} (${shortReason(first.message)}); trying once more")
                            onLine("Trying ${server.name} once more…")
                            // Its downloaded files may be broken or half there: they are fetched again.
                            cleanCacheOf(server, linux)
                            // Without its bundle this time: npm or uv installs it as before.
                            startLocal(server, linux, key, onLine, useBundle = false)
                        }
                    }
                }
                else {
                    fun say(line: String) { setStatus(key, Status.Connecting(line)); onLine(line) }
                    say("Connecting to ${server.name}…")
                    HttpMcp(server.url!!, headersOf(server)).also { it.initialize(30_000) }
                }
                val tools = c.listTools()
                connections[key] = c
                setStatus(key, Status.Ready(tools))
                AppLog.i(TAG, "${server.name} connected${env?.let { " in ${it.key}" } ?: ""}: ${tools.size} tools in ${System.currentTimeMillis() - started} ms (${tools.joinToString(", ") { it.name }.take(800)})")
                c
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                val full = e.message ?: e.javaClass.simpleName
                val reason = shortReason(full)
                setStatus(key, Status.Failed(reason))
                // A program that still does not start after its second chance is put in the
                // "Not working" list: off everywhere, no longer suggested, until the user tries it again.
                // Not when the Linux itself is the problem (no Node.js, no network): that is not the connector's fault.
                if (server.local && !isKeyProblem(full) && !isLinuxProblem(full)) markBroken(server, reason)
                AppLog.w(TAG, "${server.name} failed${env?.let { " in ${it.key}" } ?: ""} after ${System.currentTimeMillis() - started} ms: $reason" +
                    (if (full != reason) "\n$full" else "") +
                    (_console.value[server.id]?.takeIf { server.local && it.isNotBlank() }?.let { "\n--- its output (last lines) ---\n" + it.trimEnd().lines().takeLast(40).joinToString("\n") } ?: ""))
                throw if (e is McpError) e else McpError(reason)
            }
        }
    }

    private val startLocks = ConcurrentHashMap<String, Mutex>()

    private suspend fun startLocal(server: McpServer, env: LinuxEnv.Env, key: String, onLine: (String) -> Unit, useBundle: Boolean = true): McpConnection {
        fun say(line: String) { setStatus(key, Status.Connecting(line)); onLine(line) }
        _console.update { it + (server.id to "") }
        // A ready bundle of a catalog connector, when there is one: one download, no npm or pip.
        val bundled = if (useBundle) runCatching { bundleCommand(server, env, ::say) }.onFailure {
            AppLog.w(TAG, "${server.name}: bundle not used (${it.message})")
        }.getOrNull() else null
        // A Python bundle runs on the Linux's python3 (3.12, made from uv's).
        val runtimes = listOfNotNull(server.runtime) + if (bundled != null && server.runtime == McpCatalog.Runtime.Uv) listOf(McpCatalog.Runtime.Python) else emptyList()
        runtimes.forEach { runtime ->
            if (!shell(env, McpCatalog.checkOf(runtime), 30)) {
                say("Installing ${runtime.label} in ${env.distro.name}…")
                AppLog.i(TAG, "Installing ${runtime.label} in ${env.key} for ${server.name}")
                consoleLine(server.id, "# Installing ${runtime.label} in ${env.distro.name}")
                shell(env, McpCatalog.setupOf(runtime), 900, log = server.id)
                if (!shell(env, McpCatalog.checkOf(runtime), 30)) {
                    consoleLine(server.id, "# Could not install ${runtime.label}")
                    throw McpError("Could not install ${runtime.label} in ${env.distro.name}")
                }
            }
        }
        // Playwright needs its browser: Chromium, installed once in this Linux.
        if (server.id == "playwright" && !shell(env, McpCatalog.CHROMIUM_CHECK, 150)) {
            say("Installing Chromium in ${env.distro.name}…")
            AppLog.i(TAG, "Installing Chromium in ${env.key} for ${server.name}")
            consoleLine(server.id, "# Installing Chromium (about 150 MB)")
            shell(env, McpCatalog.CHROMIUM_SETUP, 1800, log = server.id)
            if (!shell(env, McpCatalog.CHROMIUM_CHECK, 150)) {
                AppLog.w(TAG, "Chromium does not start in ${env.key}" + chromiumWhy(env))
                throw McpError("Chromium does not start in ${env.distro.name}")
            }
        }
        say("Starting ${server.name}…")
        // A catalog connector starts with the catalog's current command: one fixed in an update
        // works without adding it again.
        val command = bundled ?: server.catalog?.command?.takeIf { server.local } ?: server.command!!
        consoleLine(server.id, "$ $command")
        val vars = server.catalog?.fields?.mapNotNull { f -> f.env?.let { name -> server.values[f.key]?.takeIf { it.isNotBlank() }?.let { name to it } } }?.toMap().orEmpty()
        // Each Node connector downloads into its own npm cache: npm's shared cache breaks
        // ("syscall rename") when two programs use it at once inside proot.
        val cache = if (server.runtime == McpCatalog.Runtime.Node || command.startsWith("npx")) mapOf("npm_config_cache" to "/root/.cache/owly-npm/${server.id}", "npm_config_before" to McpCatalog.FROZEN_AT)
            // Python programs run on Python 3.12: on the newest Python, uv picks, some of them fail to start.
            // Files are copied, not hard-linked, from uv's cache: a project's copy of the Linux keeps them whole.
            else if (server.runtime == McpCatalog.Runtime.Uv || command.startsWith("uvx")) mapOf("UV_PYTHON" to "3.12", "UV_LINK_MODE" to "copy", "UV_EXCLUDE_NEWER" to McpCatalog.FROZEN_AT)
            else emptyMap()
        AppLog.i(TAG, "Starting ${server.name} in ${env.key}: $command (keys given: ${vars.keys.joinToString().ifEmpty { "none" }})")
        val secrets = vars.values.filter { it.length >= 4 }
        val c = StdioMcp(env, command, vars + cache, server.id) { line ->
            // A program could print a key it was given: never shown.
            consoleLine(server.id, secrets.fold(line) { acc, v -> acc.replace(v, "••••") })
        }
        withContext(Dispatchers.IO) { c.start() }
        // The first start downloads the program: it can take minutes.
        c.initialize(300_000)
        return c
    }

    // ---- Ready bundles (tools/mcp-test/bundle.py, published by the Connector bundles workflow) ----

    private const val BUNDLES = "https://github.com/Owlex-Development/Dev-App-OwlexAi/releases/download/connectors-"
    @Volatile private var manifest: org.json.JSONObject? = null
    @Volatile private var manifestTried = 0L

    /** The list of bundles, read once (tried again after ten minutes when it could not be read). */
    private suspend fun bundleManifest(): org.json.JSONObject? = manifest ?: withContext(Dispatchers.IO) {
        if (System.currentTimeMillis() - manifestTried < 600_000) return@withContext null
        manifestTried = System.currentTimeMillis()
        runCatching {
            val c = java.net.URL(BUNDLES + McpCatalog.FROZEN_AT.take(10) + "/manifest.json").openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 15_000; c.readTimeout = 15_000; c.instanceFollowRedirects = true
            if (c.responseCode != 200) error("HTTP ${c.responseCode}")
            org.json.JSONObject(c.inputStream.bufferedReader().readText())
        }.onSuccess { manifest = it; AppLog.i(TAG, "Connector bundles: ${it.length()} ready") }
            .onFailure { AppLog.w(TAG, "Connector bundles not available: ${it.message}") }.getOrNull()
    }

    /**
     * The command of [server]'s ready bundle in [env], downloading and unpacking it into
     * /opt/owly/<id> when it is not there yet; null when there is none for its current command.
     */
    private suspend fun bundleCommand(server: McpServer, env: LinuxEnv.Env, say: (String) -> Unit): String? {
        val entry = server.catalog?.takeIf { server.local } ?: return null
        val info = bundleManifest()?.optJSONObject(entry.id) ?: return null
        // Built from another command (an older or newer catalog): not this connector as it is now.
        if (info.optString("catalog") != entry.command) return null
        val sha = info.optString("sha256")
        val dir = "/opt/owly/${entry.id}"
        val marker = LinuxEnv.hostFile(env, "$dir/.owly-bundle")
        if (!(marker.isFile && marker.readText().trim() == sha)) {
            val mb = info.optLong("bytes") / 1_000_000.0
            say(String.format(java.util.Locale.US, "Downloading %s (%.1f MB)…", server.name, mb))
            consoleLine(server.id, "# Downloading the ready ${server.name}")
            val tmpDir = LinuxEnv.hostFile(env, "/tmp").apply { mkdirs() }
            val tmp = java.io.File(tmpDir, "owly-${entry.id}.tar.gz")
            val started = System.currentTimeMillis()
            withContext(Dispatchers.IO) {
                val c = java.net.URL(BUNDLES + McpCatalog.FROZEN_AT.take(10) + "/${entry.id}.tar.gz").openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 20_000; c.readTimeout = 60_000; c.instanceFollowRedirects = true
                if (c.responseCode != 200) error("HTTP ${c.responseCode}")
                val digest = java.security.MessageDigest.getInstance("SHA-256")
                c.inputStream.use { input -> tmp.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n); out.write(buf, 0, n) }
                } }
                val got = digest.digest().joinToString("") { "%02x".format(it) }
                if (got != sha) { tmp.delete(); error("the download is damaged") }
            }
            val ok = shell(env, "rm -rf $dir && mkdir -p $dir && tar -xzf /tmp/owly-${entry.id}.tar.gz -C $dir && rm -f /tmp/owly-${entry.id}.tar.gz", 300, log = server.id)
            if (!ok) { tmp.delete(); error("could not unpack it") }
            marker.writeText(sha)
            AppLog.i(TAG, "${server.name}: ready bundle installed in ${env.key} in ${System.currentTimeMillis() - started} ms")
        }
        return info.optString("command").ifEmpty { null }
    }

    /** Runs [command] in [env] apart from the model's shell; true when it ends with 0. */
    private suspend fun shell(env: LinuxEnv.Env, command: String, seconds: Long, log: String? = null, tail: ArrayDeque<String>? = null, onLine: ((String) -> Unit)? = null): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val p = ProcessBuilder(LinuxEnv.prootArgs(env, listOf(LinuxEnv.shellOf(env), "-lc", command), term = "dumb"))
                .redirectErrorStream(true)
                .also { it.environment().putAll(LinuxEnv.hostEnv()) }
                .start()
            Thread { runCatching { p.inputStream.bufferedReader().forEachLine { line ->
                if (log != null) consoleLine(log, line)
                onLine?.invoke(line)
                if (tail != null && line.isNotBlank() && !line.contains('#')) synchronized(tail) { tail.addLast(line.trim()); if (tail.size > 6) tail.removeFirst() }
            } } }.start()
            if (!p.waitFor(seconds, TimeUnit.SECONDS)) { p.destroy(); false } else p.exitValue() == 0
        }.getOrDefault(false)
    }

    private fun headersOf(server: McpServer): Map<String, String> {
        val out = mutableMapOf<String, String>()
        server.catalog?.fields?.forEach { f ->
            val v = server.values[f.key]?.takeIf { it.isNotBlank() } ?: return@forEach
            f.header?.let { out[it] = f.prefix + v }
        }
        if (server.catalog == null && server.header != null) server.values["token"]?.takeIf { it.isNotBlank() }?.let { out[server.header] = server.prefix + it }
        return out
    }

    /** The line of a long error that says what went wrong ("AttributeError: …"), not the whole trace. */
    fun shortReason(message: String?): String {
        val lines = message.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() && it.any(Char::isLetter) }
            // npm's closing lines say where its log is, not what went wrong.
            .filterNot { Regex("""A complete log of this run|behind a proxy|npm help|^npm error\s*[}{]?$|^at |npm error\s+at """).containsMatchIn(it) }
        val line = lines.lastOrNull { Regex("""(Error|Exception|error:|ERR!|not found|denied|refused|timed out|Could not|failed)""", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            ?: lines.lastOrNull() ?: "Unknown error"
        return if (line.length > 180) line.take(180) + "…" else line
    }

    private fun isLinuxProblem(message: String) =
        Regex("""Could not install|Needs a Linux|Temporary failure in name resolution|getaddrinfo|ENOTFOUND|EAI_AGAIN|ETIMEDOUT|ECONNRESET|Network is unreachable|No space left""", RegexOption.IGNORE_CASE).containsMatchIn(message)

    /** Removes what [server]'s program downloaded in [env], so its next start fetches it whole again. */
    private suspend fun cleanCacheOf(server: McpServer, env: LinuxEnv.Env) {
        val command = server.catalog?.command ?: server.command.orEmpty()
        val clean = when {
            command.startsWith("npx") -> "rm -rf /root/.cache/owly-npm/${server.id}/_npx"
            command.startsWith("uvx") -> {
                // The package: --from's value, or the first word that is not an option.
                val words = command.split(Regex("\\s+")).drop(1)
                val from = words.zipWithNext().firstOrNull { it.first == "--from" }?.second
                val pkg = (from ?: words.firstOrNull { !it.startsWith("-") && words.getOrNull(words.indexOf(it) - 1)?.startsWith("--") != true })
                    ?.trim('\'', '"')?.substringBefore('[')?.substringBefore('@')?.substringBefore('=')?.substringBefore('<')
                if (pkg.isNullOrBlank()) null else "export PATH=/root/.local/bin:\$PATH; uv cache clean $pkg"
            }
            else -> null
        } ?: return
        AppLog.i(TAG, "Cleaning ${server.name}'s downloaded files in ${env.key}")
        shell(env, clean, 120)
    }

    private fun isKeyProblem(message: String) = Regex("""\b(401|403)\b|key|token|unauthori[sz]ed""", RegexOption.IGNORE_CASE).containsMatchIn(message)

    // ---- Not working ----

    private val brokenPrefs get() = app.getSharedPreferences("mcp_broken", Context.MODE_PRIVATE)
    private val _broken = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Connectors that did not start even after a second chance: id to why. */
    val broken: StateFlow<Map<String, String>> = _broken.asStateFlow()

    private fun markBroken(server: McpServer, reason: String) {
        if (server.id in _broken.value) return
        brokenPrefs.edit().putString(server.id, reason).putStringSet("${server.id}|was", server.enabledIn).apply()
        _broken.update { it + (server.id to reason) }
        _servers.update { list -> list.map { if (it.id == server.id) it.copy(enabledIn = emptySet()) else it } }
        save()
        AppLog.w(TAG, "${server.name} put in Not working: $reason")
    }

    /** The user gives [id] another try: it is turned back on where it was, and connected. */
    fun retryBroken(id: String) {
        val was = brokenPrefs.getStringSet("$id|was", emptySet()).orEmpty()
        brokenPrefs.edit().remove(id).remove("$id|was").apply()
        _broken.update { it - id }
        if (was.isNotEmpty()) _servers.update { list -> list.map { if (it.id == id) it.copy(enabledIn = it.enabledIn + was) else it } }
        save()
        AppLog.i(TAG, "$id taken out of Not working")
        check(id)
    }

    private fun readBroken(): Map<String, String> {
        // Those put aside before 1.0.84 failed because of the Linux (broken copies, Node lookups on Alpine), not by their own fault:
        // they get another chance, back where they were.
        if (!brokenPrefs.getBoolean("|v3", false)) {
            val was = brokenPrefs.all.filterKeys { it.endsWith("|was") }
            _servers.update { list -> list.map { s -> (was["${s.id}|was"] as? Set<*>)?.filterIsInstance<String>()?.let { s.copy(enabledIn = s.enabledIn + it) } ?: s } }
            brokenPrefs.edit().clear().putBoolean("|v3", true).apply()
            if (was.isNotEmpty()) save()
            return emptyMap()
        }
        return brokenPrefs.all.filterKeys { !it.contains('|') }.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()
    }

    private val checks = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /** Connects [id] again now (a local one in the Linux in use, or [env]), to show its tools. */
    fun check(id: String, env: LinuxEnv.Env? = null) {
        val server = byId(id) ?: return
        disconnect(id)
        checks.launch {
            runCatching { connect(server, env ?: LinuxEnv.selectedDistro()?.let(LinuxEnv::envOf)) }
        }
    }

    fun disconnect(id: String) {
        connections.keys.filter { it == id || it.startsWith("$id@") }.forEach { k ->
            connections.remove(k)?.close()
            _status.update { it - k }
        }
    }

    // ---- Tools for a chat ----

    /** A tool as Owly sees it: "github.search_repositories". */
    data class Offered(val server: McpServer, val tool: McpTool) {
        val fullName: String get() = server.id.replace(Regex("[^a-zA-Z0-9_-]"), "_") + "." + tool.name
    }

    /**
     * The tools of the connectors on in [scope], connecting them ([env]: the Linux local ones
     * run in). One that cannot connect is left out and named in the second list. A first start
     * can take minutes (npx downloads the program): the answer waits at most [waitMs] in all,
     * and those still starting go on in the background, named in the third list; [readyTools]
     * gives their tools once they are up.
     */
    suspend fun toolsFor(scope: String, env: LinuxEnv.Env?, waitMs: Long = 25_000, onLine: (String) -> Unit = {}): Triple<List<Offered>, List<String>, List<String>> {
        val servers = enabledFor(scope)
        val jobs = servers.map { s -> s to checks.async { runCatching { connect(s, env, onLine) } } }
        val until = System.currentTimeMillis() + waitMs
        val offered = mutableListOf<Offered>()
        val failed = mutableListOf<String>()
        val starting = mutableListOf<String>()
        for ((s, job) in jobs) {
            val result = withTimeoutOrNull((until - System.currentTimeMillis()).coerceAtLeast(1)) { job.await() }
            when {
                result == null -> starting += s.name
                result.isFailure -> failed += "${s.name} (${result.exceptionOrNull()?.message})"
                else -> (_status.value[keyOf(s, env)] as? Status.Ready)?.tools?.forEach { offered += Offered(s, it) }
            }
        }
        if (starting.isNotEmpty()) AppLog.i(TAG, "Answering without ${starting.joinToString()} for now: still starting in ${env?.key ?: "no Linux"}")
        return Triple(offered, failed, starting)
    }

    /** The tools of the connectors on in [scope] that are connected now, without waiting. */
    fun readyTools(scope: String, env: LinuxEnv.Env?): List<Offered> =
        enabledFor(scope).flatMap { s -> (_status.value[keyOf(s, env)] as? Status.Ready)?.tools?.map { Offered(s, it) }.orEmpty() }

    /** Runs [tool] with [arguments]; counted in today's use. */
    suspend fun call(offered: Offered, env: LinuxEnv.Env?, arguments: JSONObject): McpResult {
        val started = System.currentTimeMillis()
        return try {
            val c = connect(offered.server, env)
            val r = c.callTool(offered.tool.name, arguments)
            count(offered.server.id, r.isError, r.text.length)
            AppLog.log(
                if (r.isError) "W" else "I", TAG,
                "${offered.fullName} ${if (r.isError) "failed" else "ok"} in ${System.currentTimeMillis() - started} ms, ${r.text.length} chars; " +
                    "arguments ${arguments.toString().take(400)}" + if (r.isError) "\n${r.text.take(1500)}" else ""
            )
            r
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            count(offered.server.id, true, 0)
            AppLog.w(TAG, "${offered.fullName} could not run after ${System.currentTimeMillis() - started} ms (arguments ${arguments.toString().take(400)}): ${e.message}")
            // A dropped connection is made again next time.
            disconnect(offered.server.id)
            McpResult("The tool could not run: ${e.message}", true)
        }
    }

    /** Tells Owly about [tools]: how to call them and what each needs. */
    fun promptFor(tools: List<Offered>, native: Boolean = false): String {
        if (tools.isEmpty()) return ""
        if (native) {
            val services = tools.groupBy { it.server.name }.entries.joinToString { (n, t) -> "$n (${t.size} tools)" }
            return "\n\nConnected services: $services. Their tools are given to you as functions. When the user asks about one " +
                "of them (their repositories, pages, issues, searches…), call its functions to get the real answer instead of " +
                "answering from memory or explaining in general. One call at a time; never invent results. The user may refuse a call. " +
                FAILURES
        }
        val perTool = (14_000 / tools.size).coerceIn(160, 600)
        val list = tools.joinToString("\n") { o ->
            val schema = o.tool.schema
            val props = schema.optJSONObject("properties")
            val required = schema.optJSONArray("required")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty()
            val args = props?.keys()?.asSequence()?.joinToString("; ") { k ->
                val p = props.optJSONObject(k)
                val type = p?.optString("type")?.ifEmpty { null } ?: "any"
                val d = p?.optString("description").orEmpty().replace('\n', ' ').take(90)
                "$k ($type${if (k in required) ", required" else ""})${if (d.isNotEmpty()) ": $d" else ""}"
            }.orEmpty()
            val line = "- ${o.fullName} — ${o.tool.description.replace('\n', ' ')}"
            (line.take(perTool) + if (args.isNotEmpty()) " Arguments: ${args.take(perTool)}" else "")
        }
        val services = tools.groupBy { it.server.name }.entries.joinToString { (n, t) -> "$n (${t.size} tools)" }
        return "\n\nConnected services: $services. When the user asks about one of them (their repositories, pages, issues, " +
            "searches…), use its tools to get the real answer instead of answering from memory or explaining in general. " +
            "To use a tool, write one fenced block marked mcp holding JSON " +
            "with the tool's full name and its arguments, then stop and wait:\n" +
            "```mcp\n{\"tool\": \"${tools.first().fullName}\", \"arguments\": {}}\n```\n" +
            "The app runs it and sends you the result; then continue. One block at a time. Use them when they help " +
            "answer; never invent their results. $FAILURES Tools:\n$list"
    }

    /** A tool that fails does not end the answer. */
    private const val FAILURES = "If a tool or a connector fails, do not stop: say in one short line what failed and why " +
        "(from its error), then go on with other tools or with what you have."

    fun find(tools: List<Offered>, name: String): Offered? =
        tools.firstOrNull { it.fullName == name } ?: tools.firstOrNull { it.tool.name == name } ?: tools.firstOrNull { name.endsWith("." + it.tool.name) } ?:
            // Some models write the name with other signs ("desktop-commander:write_file", "…__write_file").
            simple(name).let { n -> tools.firstOrNull { simple(it.fullName) == n } }

    private fun simple(name: String) = name.lowercase().replace(Regex("[^a-z0-9]"), "")

    // ---- Use per day ----

    private var usageDay = ""

    private fun count(id: String, error: Boolean, chars: Int) {
        val today = LocalDate.now().toString()
        // A new day starts from nothing.
        if (usageDay != today) { _usage.value = emptyMap(); usageDay = today }
        _usage.update { all ->
            val u = all[id] ?: Usage()
            all + (id to u.copy(calls = u.calls + 1, errors = u.errors + if (error) 1 else 0, chars = u.chars + chars, last = System.currentTimeMillis()))
        }
        saveUsage()
    }

    private val usagePrefs get() = app.getSharedPreferences("mcp_usage", Context.MODE_PRIVATE)

    private fun readUsage(): Map<String, Usage> {
        val p = usagePrefs
        usageDay = LocalDate.now().toString()
        if (p.getString("day", null) != usageDay) return emptyMap()
        val json = runCatching { JSONObject(p.getString("data", "{}")!!) }.getOrNull() ?: return emptyMap()
        return json.keys().asSequence().associateWith { k ->
            val o = json.getJSONObject(k)
            Usage(o.optInt("calls"), o.optInt("errors"), o.optLong("chars"), o.optLong("last"))
        }
    }

    /** Today's use, after midnight empty again. */
    fun usageToday(): Map<String, Usage> = if (usageDay == LocalDate.now().toString()) _usage.value else emptyMap()

    private fun saveUsage() {
        val json = JSONObject()
        _usage.value.forEach { (k, u) -> json.put(k, JSONObject().put("calls", u.calls).put("errors", u.errors).put("chars", u.chars).put("last", u.last)) }
        usagePrefs.edit().putString("day", usageDay).putString("data", json.toString()).apply()
    }

    // ---- Kept on this phone ----

    private fun read(): List<McpServer> {
        if (!file.exists()) return emptyList()
        val a = JSONArray(file.readText())
        return (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            val saved = McpServer(
                id = o.getString("id"),
                name = o.getString("name"),
                brand = o.optString("brand", "Mcp"),
                url = o.optString("url").ifEmpty { null },
                command = o.optString("command").ifEmpty { null },
                runtime = o.optString("runtime").ifEmpty { null }?.let { r -> McpCatalog.Runtime.entries.firstOrNull { it.name == r } },
                values = o.optJSONObject("values")?.let { v -> v.keys().asSequence().associateWith { v.getString(it) } }.orEmpty(),
                enabledIn = o.optJSONArray("on")?.let { on -> (0 until on.length()).map { on.getString(it) }.toSet() }.orEmpty(),
                header = o.optString("header").ifEmpty { null },
                prefix = o.optString("prefix")
            )
            // One from the list always runs as the list now says (fixes reach old ones too).
            saved.catalog?.let { e -> saved.copy(url = e.url, command = e.command, runtime = e.runtime) } ?: saved
        }
    }

    private fun save() {
        val a = JSONArray()
        _servers.value.forEach { s ->
            a.put(JSONObject().apply {
                put("id", s.id); put("name", s.name); put("brand", s.brand)
                s.url?.let { put("url", it) }
                s.command?.let { put("command", it) }
                s.runtime?.let { put("runtime", it.name) }
                put("values", JSONObject(s.values))
                put("on", JSONArray(s.enabledIn.toList()))
                s.header?.let { put("header", it) }
                if (s.prefix.isNotEmpty()) put("prefix", s.prefix)
            })
        }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(a.toString())
        tmp.renameTo(file)
    }
}
