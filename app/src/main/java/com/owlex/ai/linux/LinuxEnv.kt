package com.owlex.ai.linux

import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.owlex.ai.AppLog
import com.owlex.ai.LogUploader
import com.owlex.ai.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * The app's Linux distributions: each one is an official container image unpacked into
 * the app's storage and run with proot (shipped as libproot.so, see tools/fetch_proot.sh),
 * so no root is needed. Used by the Terminal and, when allowed, by the chat model.
 */
object LinuxEnv {
    private const val TAG = "Linux"

    sealed interface State {
        object NotInstalled : State
        data class Installing(val step: String, val bytes: Long, val total: Long) : State
        object Installed : State
        data class Failed(val reason: String) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _states = MutableStateFlow<Map<String, State>>(emptyMap())
    val states: StateFlow<Map<String, State>> = _states.asStateFlow()

    /** The distribution the Terminal opens and the chat model uses. */
    private val _selected = MutableStateFlow<String?>(null)
    val selected: StateFlow<String?> = _selected.asStateFlow()

    private lateinit var app: Context

    /**
     * One place things run: a distro's files, either the installed distro itself or a
     * project's own copy of it. [key] names it (the distro id, or "project-…").
     */
    data class Env(val key: String, val distro: Distro, val rootfs: File, val label: String = distro.name)

    /** The installed distro itself, as the Terminal uses it. */
    fun envOf(d: Distro) = Env(d.id, d, rootfsOf(d))

    private val base get() = File(app.filesDir, "linux")
    private fun dirOf(d: Distro) = File(base, d.id)
    fun rootfsOf(d: Distro) = File(dirOf(d), "rootfs")
    private fun markerOf(d: Distro) = File(dirOf(d), "installed")

    fun init(context: Context) {
        app = context.applicationContext
        _states.value = Distros.all.associate { it.id to if (markerOf(it).exists()) State.Installed else State.NotInstalled }
        val saved = Settings.linuxDistro(app)
        _selected.value = saved?.takeIf { isInstalled(it) } ?: installed().firstOrNull()?.id
        AppLog.i(TAG, "Installed: ${installed().joinToString { it.id }.ifEmpty { "none" }}; selected: ${_selected.value}")
        // Nothing runs in any Linux when the app starts: no port is in use.
        isolationDir.listFiles()?.forEach { it.delete() }
    }

    // ---- Isolation -------------------------------------------------------------------
    //
    // Every Linux runs in proot with the app's isolation extension (tools/proot): it only
    // sees and signals its own processes, only reaches the local ports it listens on itself,
    // and cannot reach the phone's Wi-Fi network or other private addresses. The ports each
    // Linux listens on are written to its registry file, outside the Linux.

    private val isolationDir get() = File(app.filesDir, "isolation").apply { mkdirs() }

    /** The registry of the ports and sockets [env] listens on. */
    fun registryOf(env: Env): File = File(isolationDir, env.key.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".ports")

    /** The port [env]'s servers should use: its own, so two Linuxes do not ask for the same one. */
    fun portOf(env: Env): Int =
        Settings.linuxPort(app)?.takeIf { !env.key.startsWith("project-") } ?: (8100 + Math.floorMod(env.key.hashCode(), 800))

    /** The TCP ports [env] has listened on since the app started, newest last. */
    fun portsOf(env: Env): List<Int> =
        runCatching { registryOf(env).readLines() }.getOrDefault(emptyList())
            .mapNotNull { it.removePrefix("t:").takeIf { _ -> it.startsWith("t:") }?.toIntOrNull() }
            .distinct()

    /**
     * Those of [portsOf], and [env]'s own [portOf], that accept a connection now. The own
     * port is tried even when the registry has not seen it, unless another Linux listens there.
     */
    fun livePortsOf(env: Env): List<Int> {
        val others = isolationDir.listFiles { f -> f.name.endsWith(".ports") && f != registryOf(env) }.orEmpty()
            .flatMap { f -> runCatching { f.readLines() }.getOrDefault(emptyList()) }.toSet()
        val own = portOf(env).takeIf { "t:$it" !in others }
        return (portsOf(env) + listOfNotNull(own)).distinct().filter(::accepts)
    }

    private fun accepts(port: Int): Boolean =
        runCatching {
            java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", port), 300) }
            true
        }.getOrDefault(false)

    /** Bytes under [dir], links counted as links (not what they point to). */
    fun sizeOf(dir: File): Long {
        var total = 0L
        val stack = ArrayDeque<File>().apply { add(dir) }
        while (stack.isNotEmpty()) {
            val f = stack.removeLast()
            if (readLink(f) != null) continue
            if (f.isDirectory) f.listFiles()?.forEach { stack.add(it) } else total += f.length()
        }
        return total
    }

    /** What downloads leave in a Linux, safe to delete: they come again when needed. */
    private val CACHES = listOf("root/.cache/owly-npm", "root/.npm/_cacache", "root/.cache/uv", "root/.cache/pip", "var/cache/apt/archives")

    fun cacheSizeOf(root: File): Long = CACHES.sumOf { File(root, it).takeIf(File::exists)?.let(::sizeOf) ?: 0L }

    /** Deletes [root]'s download caches; apt's folder stays, only its packages go. Returns bytes freed. */
    fun cleanCaches(root: File): Long {
        val before = cacheSizeOf(root)
        CACHES.forEach { path ->
            val dir = File(root, path)
            if (path.startsWith("var/cache/apt")) dir.listFiles { f -> f.name.endsWith(".deb") }?.forEach { it.delete() }
            else if (dir.exists() && readLink(dir) == null) deleteTree(dir)
        }
        return before - cacheSizeOf(root)
    }

    /** Where the user's Terminal starts (Linux settings). */
    fun terminalFolder(): String = Settings.terminalFolder(app)

    /** The Linux's own name and version, from its /etc/os-release. */
    fun versionOf(env: Env): String? = runCatching {
        resolve(env.rootfs, "etc/os-release", followLast = true).readLines()
            .firstOrNull { it.startsWith("PRETTY_NAME=") }?.substringAfter('=')?.trim('"')
    }.getOrNull()

    fun isInstalled(id: String) = Distros.byId(id)?.let { markerOf(it).exists() } == true

    fun installed(): List<Distro> = Distros.all.filter { markerOf(it).exists() }

    fun selectedDistro(): Distro? = Distros.byId(_selected.value)?.takeIf { isInstalled(it.id) }


    fun select(id: String) {
        _selected.value = id
        Settings.setLinuxDistro(app, id)
        AppLog.i(TAG, "Selected $id")
    }

    private fun set(d: Distro, state: State) = _states.update { it + (d.id to state) }

    /** Downloads [d]'s image from Docker Hub and unpacks it. */
    fun install(d: Distro) {
        if (_states.value[d.id] is State.Installing) return
        AppLog.i(TAG, "Install requested: ${d.id} (${d.image}:${d.tag})")
        scope.launch {
            // The phone must not sleep while the Linux downloads and installs: with the screen
            // off it stopped the work for an hour.
            val awake = (app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
                .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "owlexai:linux-install")
                .apply { setReferenceCounted(false); acquire(60 * 60 * 1000L) }
            try {
                set(d, State.Installing("Finding ${d.name}", 0, 0))
                val (token, layers) = DockerPull.layers(d.image, d.tag)
                AppLog.i(TAG, "${d.id}: ${layers.size} layer(s), ${layers.sumOf { it.size } / 1_000_000} MB")
                val staging = File(dirOf(d), "staging").apply { deleteTree(this); mkdirs() }
                val total = layers.sumOf { it.size }
                var done = 0L
                layers.forEach { layer ->
                    if (!layer.mediaType.contains("gzip") && !layer.mediaType.endsWith("tar")) {
                        error("Unsupported layer format: ${layer.mediaType}")
                    }
                    DockerPull.open(d.image, token, layer).use { raw ->
                        val counting = object : FilterInputStream(raw.buffered()) {
                            override fun read(b: ByteArray, off: Int, len: Int): Int =
                                super.read(b, off, len).also { n ->
                                    if (n > 0) {
                                        done += n
                                        set(d, State.Installing("Downloading and unpacking ${d.name}", done, total))
                                    }
                                }
                        }
                        val stream = if (layer.mediaType.contains("gzip")) GZIPInputStream(counting, 65536) else counting
                        unpack(stream, staging)
                    }
                }
                configure(staging)
                val rootfs = rootfsOf(d)
                deleteTree(rootfs)
                if (!staging.renameTo(rootfs)) error("Could not move the files into place")
                markerOf(d).writeText(d.id)
                // What connectors run on comes with the Linux: adding one later takes seconds.
                set(d, State.Installing("Installing tools for connectors", 0, 0))
                runCatching { com.owlex.ai.mcp.Mcp.prepareRuntimes(envOf(d)) { line -> set(d, State.Installing(line, 0, 0)) } }
                    .onFailure { AppLog.w(TAG, "${d.id}: tools for connectors not installed: ${it.message}") }
                set(d, State.Installed)
                if (_selected.value == null) select(d.id)
                AppLog.i(TAG, "${d.id} installed")
            } catch (e: Exception) {
                AppLog.e(TAG, "${d.id}: install failed", e)
                set(d, State.Failed(e.message ?: e.javaClass.simpleName))
            } finally {
                runCatching { if (awake.isHeld) awake.release() }
                LogUploader.uploadNow()
            }
        }
    }

    /** Deletes [d] and installs it again from the start. */
    fun reinstall(d: Distro) {
        TerminalSessions.closeAll(d.id)
        stopModelShell(d.id)
        scope.launch {
            AppLog.i(TAG, "${d.id}: reinstalling")
            markerOf(d).delete()
            deleteTree(rootfsOf(d))
            set(d, State.NotInstalled)
            install(d)
        }
    }

    fun uninstall(d: Distro) {
        // Sessions live on the main thread's list; their shells must end before the files go.
        TerminalSessions.closeAll(d.id)
        stopModelShell(d.id)
        scope.launch {
            markerOf(d).delete()
            deleteTree(dirOf(d))
            set(d, State.NotInstalled)
            if (_selected.value == d.id) {
                _selected.value = installed().firstOrNull()?.id
                Settings.setLinuxDistro(app, _selected.value)
            }
            AppLog.i(TAG, "${d.id} removed")
        }
    }

    /**
     * Copies [from]'s files into [to]: a project's own Linux, so what one project installs
     * or changes stays in it. Links stay links; modes are kept. [onProgress] gets the number
     * of entries copied so far.
     */
    /**
     * Mends a project's copy made before copies kept their hard links: links that still point
     * into another Linux's folder on the phone are pointed into [root] itself. Returns how many.
     */
    fun repairCopiedLinks(root: File): Int {
        val others = base.listFiles().orEmpty().map { File(it, "rootfs").path + "/" }
        var fixed = 0
        fun walk(dir: File, depth: Int) {
            if (depth > 40) return
            dir.listFiles()?.forEach { f ->
                val link = readLink(f)
                if (link != null) {
                    val from = others.firstOrNull { link.startsWith(it) && !link.startsWith(root.path + "/") }
                    if (from != null) runCatching {
                        val target = root.path + "/" + link.removePrefix(from)
                        Os.remove(f.path)
                        Os.symlink(target, f.path)
                        fixed++
                    }
                } else if (f.isDirectory) walk(f, depth + 1)
            }
        }
        listOf("dev", "proc", "sys").map { File(root, it).path }.let { skip ->
            root.listFiles()?.filter { it.path !in skip }?.forEach { f -> if (readLink(f) == null && f.isDirectory) walk(f, 1) }
        }
        return fixed
    }

    fun copyRootfs(from: File, to: File, onProgress: (Int) -> Unit = {}) {
        var count = 0
        var skipped = 0
        // /dev, /proc and /sys come from the phone through binds when the Linux runs: what
        // sits in those folders on disk is only placeholders, some of them unreadable.
        val runtime = setOf("dev", "proc", "sys").map { File(from, it).path }
        fun copy(src: File, dst: File, inRuntime: Boolean) {
            val link = readLink(src)
            when {
                // proot keeps hard links as links to the Linux's own folder on the phone: in the
                // copy they must point to the copy, or its files (uv's Python packages) are missing.
                link != null -> Os.symlink(if (link.startsWith(from.path + "/")) to.path + link.removePrefix(from.path) else link, dst.path)
                src.isDirectory -> {
                    dst.mkdirs()
                    val runtimeDir = inRuntime || src.path in runtime
                    src.listFiles()?.forEach { copy(it, File(dst, it.name), runtimeDir) }
                    runCatching { Os.chmod(dst.path, (Os.stat(src.path).st_mode and 0x1FF) or 0x1C0) }
                }
                inRuntime -> skipped++
                src.isFile -> {
                    if (!src.canRead()) runCatching { Os.chmod(src.path, (Os.stat(src.path).st_mode and 0x1FF) or 0x100) }
                    try {
                        src.inputStream().use { input -> dst.outputStream().use { input.copyTo(it, 65536) } }
                        runCatching { Os.chmod(dst.path, (Os.stat(src.path).st_mode and 0x1FF) or 0x180) }
                    } catch (e: java.io.IOException) {
                        // One file the app cannot read must not stop the whole copy.
                        if (dst.exists() || runCatching { dst.createNewFile() }.getOrDefault(false)) skipped++ else throw e
                        AppLog.w(TAG, "Could not copy ${src.path.removePrefix(from.path)}: ${e.message}")
                    }
                }
            }
            if (++count % 200 == 0) onProgress(count)
        }
        deleteTree(to)
        copy(from, to, false)
        if (skipped > 0) AppLog.i(TAG, "Copied ${from.name}: $count files, $skipped placeholders or unreadable files left empty")
        onProgress(count)
    }

    // -----------------------------------------------------------------------------------
    // Unpacking
    // -----------------------------------------------------------------------------------

    /**
     * The file for [path] inside [root], following links the way the distro would see
     * them: an absolute link points inside [root], never at the phone's own folders.
     */
    private fun resolve(root: File, path: String, followLast: Boolean, depth: Int = 0): File {
        if (depth > 40) error("Too many links at $path")
        val parts = path.split('/').filter { it.isNotEmpty() && it != "." }
        var current = ""
        parts.forEachIndexed { i, part ->
            if (part == "..") {
                current = current.substringBeforeLast('/', "")
                return@forEachIndexed
            }
            val candidate = if (current.isEmpty()) part else "$current/$part"
            val file = File(root, candidate)
            val isLast = i == parts.lastIndex
            val link = if (!isLast || followLast) readLink(file) else null
            current = if (link == null) {
                candidate
            } else {
                val inside = insideLink(root, link)
                val target = if (inside.startsWith("/")) inside else "${current}/$inside"
                resolve(root, target, followLast = true, depth = depth + 1).relativeTo(root).path
            }
        }
        return if (current.isEmpty()) root else File(root, current)
    }

    /**
     * A link's target as a path inside the Linux. proot's link2symlink keeps a hard link as a
     * link to the phone's own path of the file (python's os.link, npm, pip and git make them):
     * that path is made a path inside again, or the file is "not there" for the app.
     */
    private fun insideLink(root: File, link: String): String {
        if (!link.startsWith("/")) return link
        val prefixes = listOfNotNull(root.path, root.absolutePath, runCatching { root.canonicalPath }.getOrNull())
            .flatMap { listOf(it, it.replace("/data/user/0/", "/data/data/"), it.replace("/data/data/", "/data/user/0/")) }
            .map { it.trimEnd('/') }.distinct()
        for (p in prefixes) {
            if (link == p) return "/"
            if (link.startsWith("$p/")) return link.removePrefix(p)
        }
        return link
    }

    /** The phone's file for [path] inside [env]'s Linux, links followed inside it. */
    fun hostFile(env: Env, path: String, followLast: Boolean = true): File = resolve(env.rootfs, path, followLast)

    /** Where a link points, or null if [file] is not a link. */
    fun linkTarget(file: File): String? = readLink(file)

    private fun readLink(file: File): String? = runCatching {
        if (OsConstants.S_ISLNK(Os.lstat(file.path).st_mode)) Os.readlink(file.path) else null
    }.getOrNull()

    /** Writes a layer's files, folders and links under [target], applying deletions. */
    private fun unpack(archive: InputStream, target: File) {
        val hardLinks = mutableListOf<Pair<File, String>>()
        val dirModes = mutableListOf<Pair<File, Int>>()
        TarReader(archive).forEach { entry, body ->
            if (entry.path.split('/').any { it == ".." }) return@forEach
            val name = entry.path.substringAfterLast('/')
            val parentPath = entry.path.substringBeforeLast('/', "")
            // Layer deletions (whiteouts): ".wh.name" removes name, ".wh..wh..opq" empties the folder.
            if (name.startsWith(".wh.")) {
                val parent = resolve(target, parentPath, followLast = true)
                if (name == ".wh..wh..opq") parent.listFiles()?.forEach(::deleteTree)
                else File(parent, name.removePrefix(".wh.")).let { gone -> deleteAny(gone) }
                return@forEach
            }
            val parent = resolve(target, parentPath, followLast = true).apply { mkdirs() }
            val file = File(parent, name)
            when (entry.type) {
                TarReader.Type.Directory -> {
                    if (readLink(file) == null) {
                        file.mkdirs()
                        dirModes += file to entry.mode
                    }
                }
                TarReader.Type.File -> {
                    deleteAny(file)
                    file.outputStream().use { body.copyTo(it) }
                    Os.chmod(file.path, (entry.mode and 0x1FF) or 0x180) // keep rw for the owner
                }
                TarReader.Type.Symlink -> {
                    deleteAny(file)
                    Os.symlink(entry.linkTarget, file.path)
                }
                TarReader.Type.HardLink -> hardLinks += file to entry.linkTarget
                TarReader.Type.Other -> Unit // device files: proot binds the real /dev
            }
        }
        // Android does not allow hard links in app storage: copy instead.
        hardLinks.forEach { (link, sourcePath) ->
            val source = resolve(target, sourcePath, followLast = false)
            if (source.isFile && readLink(source) == null) {
                deleteAny(link)
                source.copyTo(link, overwrite = true)
                Os.chmod(link.path, (Os.stat(source.path).st_mode and 0x1FF) or 0x180)
            }
        }
        dirModes.forEach { (dir, mode) -> runCatching { Os.chmod(dir.path, (mode and 0x1FF) or 0x1C0) } }
    }

    /**
     * Deletes [file] and what is under it without following links: a distro's absolute
     * links (/bin/sh → /bin/busybox) would otherwise point at the phone's own folders.
     */
    fun deleteTree(file: File) {
        if (readLink(file) == null && file.isDirectory) file.listFiles()?.forEach(::deleteTree)
        file.delete()
    }

    /** Deletes a file, a link (not what it points to) or a folder. */
    private fun deleteAny(file: File) {
        if (readLink(file) != null) file.delete() else if (file.isDirectory) deleteTree(file) else file.delete()
    }

    /** Network names, folders the shells expect, and fixes for running under proot. */
    private fun configure(root: File) {
        fun write(path: String, text: String) {
            val file = File(resolve(root, path.substringBeforeLast('/'), followLast = true).apply { mkdirs() }, path.substringAfterLast('/'))
            deleteAny(file)
            file.writeText(text)
        }
        write("etc/resolv.conf", "nameserver 1.1.1.1\nnameserver 8.8.8.8\n")
        write("etc/hosts", "127.0.0.1 localhost\n::1 localhost\n")
        listOf("root", "tmp", "dev/shm").forEach { resolve(root, it, followLast = true).mkdirs() }
        // apt drops to the "_apt" user to download; under proot that fails, so stay root.
        if (resolve(root, "etc/apt", followLast = true).isDirectory) {
            write("etc/apt/apt.conf.d/99owlexai", "APT::Sandbox::User \"root\";\n")
        }
        write(
            "etc/profile.d/owlexai.sh",
            "[ \"\$(id -u)\" = 0 ] && PS1='\\[\\e[1;32m\\]\\u@owlexai\\[\\e[0m\\]:\\[\\e[1;34m\\]\\w\\[\\e[0m\\]# '\n" +
                "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\n"
        )
        // Android hides some /proc files from apps; tools like top and ps need them.
        write("proc-fake/loadavg", "0.12 0.07 0.02 2/165 765\n")
        write("proc-fake/uptime", "124.08 932.80\n")
        write("proc-fake/stat", "cpu  1957 0 2877 93280 262 342 254 87 0 0\nintr 0\nctxt 140223\nbtime 1680020856\nprocesses 772\nprocs_running 2\nprocs_blocked 0\n")
        write("proc-fake/vmstat", "nr_free_pages 1743136\nnr_zone_inactive_anon 179281\nnr_zone_active_anon 7183\n")
    }

    // -----------------------------------------------------------------------------------
    // Running
    // -----------------------------------------------------------------------------------

    /**
     * The command of the user's terminal in [env]. With bash, it reads the login files and
     * the distro's .bashrc as usual, then sets the same prompt as Owly's terminal
     * (root@<distro>:<folder># in green), which .bashrc would otherwise replace.
     */
    fun terminalShell(env: Env): List<String> {
        val shell = shellOf(env)
        if (shell != "/bin/bash") return listOf(shell, "-l")
        runCatching {
            File(resolve(env.rootfs, "etc", followLast = true), "owlexai.bashrc").writeText(
                "[ -f /etc/profile ] && . /etc/profile\n" +
                    "[ -f ~/.bashrc ] && . ~/.bashrc\n" +
                    "PS1='\\[\\e[38;2;108;203;122m\\]\\u@\${OWLEX_NAME:-linux}:\\w#\\[\\e[0m\\] '\n"
            )
        }.onFailure { return listOf(shell, "-l") }
        return listOf(shell, "--rcfile", "/etc/owlexai.bashrc", "-i")
    }

    /** The shell to start in [env]: bash when it has one. */
    fun shellOf(env: Env): String =
        if (resolve(env.rootfs, "bin/bash", followLast = true).isFile) "/bin/bash" else "/bin/sh"

    val libDir: String get() = app.applicationInfo.nativeLibraryDir

    /** Environment of the proot process itself (not of the programs inside). */
    fun hostEnv(): Map<String, String> {
        val tmp = File(app.cacheDir, "proot").apply { mkdirs() }
        return mapOf(
            "PROOT_LOADER" to "$libDir/libproot-loader.so",
            "PROOT_TMP_DIR" to tmp.path,
            "LD_LIBRARY_PATH" to libDir,
            "HOME" to app.filesDir.path,
            "TMPDIR" to tmp.path
        )
    }

    private val groupsKnown = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * Names the app's Android groups in [env]'s /etc/group, so `groups` and the shell's
     * start do not print "cannot find name for group ID".
     */
    private fun knowGroups(env: Env) {
        if (!groupsKnown.add(env.key)) return
        runCatching {
            val ids = File("/proc/self/status").readLines().firstOrNull { it.startsWith("Groups:") }
                ?.substringAfter(':')?.trim()?.split(Regex("\\s+"))?.mapNotNull { it.toIntOrNull() }.orEmpty() +
                Os.getgid()
            val file = File(env.rootfs, "etc/group")
            if (!file.exists()) return
            val text = file.readText()
            val known = text.lines().mapNotNull { it.split(':').getOrNull(2)?.toIntOrNull() }.toSet()
            val missing = ids.distinct().filter { it !in known }
            if (missing.isNotEmpty()) {
                file.appendText((if (text.endsWith("\n") || text.isEmpty()) "" else "\n") +
                    missing.joinToString("") { "aid_$it:x:$it:root\n" })
            }
        }.onFailure { AppLog.w(TAG, "Could not name the app's groups in ${env.key}: ${it.message}") }
    }

    /** proot's arguments to run [command] (argv) inside [env], as root, in [cwd]. */
    fun prootArgs(env: Env, command: List<String>, term: String = "xterm-256color", cwd: String = "/root"): List<String> {
        val rootfs = env.rootfs.path
        // Only the devices programs need: not the whole /dev, which holds the phone's own
        // (binder, sockets of Android's services).
        knowGroups(env)
        // A device the app cannot open (on some phones /dev/full) is left out: proot would warn.
        val devices = listOf("/dev/null", "/dev/zero", "/dev/full", "/dev/random", "/dev/urandom", "/dev/tty", "/dev/ptmx", "/dev/pts")
            .filter { File(it).canRead() }
        val binds = mutableListOf<String>()
        binds += devices
        binds += listOf(
            "/proc", "/sys",
            "/proc/self/fd:/dev/fd", "/proc/self/fd/0:/dev/stdin", "/proc/self/fd/1:/dev/stdout", "/proc/self/fd/2:/dev/stderr",
            "$rootfs/tmp:/dev/shm"
        )
        if (File("/dev/ashmem").exists()) binds += "/dev/ashmem"
        listOf("loadavg", "uptime", "stat", "vmstat").forEach { name ->
            if (!File("/proc/$name").canRead()) binds += "$rootfs/proc-fake/$name:/proc/$name"
        }
        return buildList {
            add("$libDir/libproot.so")
            add("--kill-on-exit")
            add("--owlex-isolate=${registryOf(env).path}")
            add("--link2symlink")
            add("--sysvipc")
            add("-0")
            add("-r"); add(rootfs)
            binds.forEach { add("-b"); add(it) }
            add("-w"); add(cwd)
            add("/usr/bin/env"); add("-i")
            add("HOME=/root")
            add("USER=root")
            add("LOGNAME=root")
            add("TERM=$term")
            add("COLORTERM=truecolor")
            add("LANG=C.UTF-8")
            add("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
            add("PORT=${portOf(env)}")
            add("OWLEX_NAME=${env.distro.id}")
            // The user's Google AI key, for programs that call Gemini (set in Settings).
            Settings.googleKey(app)?.let { key ->
                add("GEMINI_API_KEY=$key")
                add("GOOGLE_API_KEY=$key")
            }
            addAll(command)
        }
    }

    /** Result of a command run for the chat model; [cwd] is the folder it ended in. */
    /**
     * What the model did in one Linux, as a terminal shows it: the commands it ran with their
     * output ([history]), and the one running now ([command], [live]) or null.
     */
    data class ModelTerm(val env: Env, val history: String = "", val command: String? = null, val cwd: String = "/root", val live: String = "") {
        val running: Boolean get() = command != null
    }

    private val _modelTerms = MutableStateFlow<Map<String, ModelTerm>>(emptyMap())
    /** The model's terminal in each Linux it used since the app started. */
    val modelTerms: StateFlow<Map<String, ModelTerm>> = _modelTerms.asStateFlow()

    private fun updateTerm(env: Env, change: (ModelTerm) -> ModelTerm) =
        _modelTerms.update { it + (env.key to change(it[env.key] ?: ModelTerm(env))) }

    /** "~/app" for /root/app. */
    fun shortCwd(cwd: String): String =
        if (cwd == "/root") "~" else if (cwd.startsWith("/root/")) "~/" + cwd.removePrefix("/root/") else cwd

    data class CommandResult(val exitCode: Int, val output: String, val timedOut: Boolean, val cwd: String = "/root")

    /**
     * The model's shell: one long-lived shell per distro, fed commands on its input, so the
     * folder, variables and programs started in the background (`nohup … &`) carry over
     * from one command to the next, as in a terminal.
     */
    private class ModelShell(val key: String, val process: Process) {
        val buffer = StringBuilder()
        private val lock = Object()
        var cwd = "/root"
        /** The shell's own process id (proot does not hide it), to stop what it runs. */
        var pid = -1

        init {
            Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { r ->
                        val chunk = CharArray(4096)
                        while (true) {
                            val n = r.read(chunk)
                            if (n < 0) break
                            synchronized(lock) {
                                // Keep a bounded tail: a noisy program must not fill the memory.
                                buffer.append(chunk, 0, n)
                                if (buffer.length > 400_000) buffer.delete(0, buffer.length - 200_000)
                                lock.notifyAll()
                            }
                        }
                    }
                }
                synchronized(lock) { lock.notifyAll() }
            }.apply { isDaemon = true; start() }
        }

        val alive get() = process.isAlive

        fun send(text: String) {
            process.outputStream.write(text.toByteArray())
            process.outputStream.flush()
        }

        /** Waits until [marker] shows up or the shell ends; returns the text before it and the line after it. */
        /**
         * Waits until [marker] shows up, or nothing new was printed for [idleMs], or
         * [deadline] passed, or the shell ended. Returns the text before the marker and the
         * line after it (null when it did not show up). [onProgress] sees the text so far.
         */
        fun await(
            marker: String,
            deadline: Long,
            idleMs: Long = Long.MAX_VALUE,
            onProgress: ((String) -> Unit)? = null
        ): Pair<String, String?> = synchronized(lock) {
            var seen = buffer.length
            var lastActivity = System.currentTimeMillis()
            while (true) {
                val at = buffer.indexOf(marker)
                if (at >= 0) {
                    val end = buffer.indexOf("\n", at).let { if (it < 0) buffer.length else it }
                    val before = buffer.substring(0, at)
                    val tail = buffer.substring(at + marker.length, end).trim()
                    buffer.delete(0, (end + 1).coerceAtMost(buffer.length))
                    return before to tail
                }
                val now = System.currentTimeMillis()
                if (buffer.length != seen) {
                    seen = buffer.length
                    lastActivity = now
                    onProgress?.invoke(buffer.substring((buffer.length - 8000).coerceAtLeast(0)))
                }
                if (now >= deadline || now - lastActivity >= idleMs || !alive) {
                    val before = buffer.toString()
                    buffer.setLength(0)
                    return before to null
                }
                lock.wait(500)
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        }

        fun stop() = runCatching { process.destroyForcibly() }
    }

    /** One shell per environment: each project keeps its own folder and background programs. */
    private val modelShells = mutableMapOf<String, ModelShell>()

    /** For each Linux running a command of Owly's: its shell and the processes it had before. */
    private val runningCommands = java.util.concurrent.ConcurrentHashMap<String, Pair<ModelShell, Set<Int>>>()

    /**
     * Stops the command Owly is running in [key] (the user pressed stop): the programs it
     * started are ended, the shell stays.
     */
    fun interrupt(key: String) {
        val (shell, before) = runningCommands[key] ?: return
        if (shell.pid <= 0) return
        val started = childrenOf(shell.pid) - before
        started.forEach(::killTree)
        AppLog.i(TAG, "Stopped Owly's command in $key: ${started.size} process(es)")
    }
    private val shellLocks = mutableMapOf<String, Any>()
    private fun lockOf(key: String) = synchronized(shellLocks) { shellLocks.getOrPut(key) { Any() } }

    private fun startShell(env: Env): ModelShell {
        val process = ProcessBuilder(prootArgs(env, listOf(shellOf(env)), term = "dumb"))
            .redirectErrorStream(true)
            .also { it.environment().putAll(hostEnv()) }
            .start()
        val shell = ModelShell(env.key, process)
        // No questions from installers; then the shell's own pid, to stop what it runs.
        shell.send("export DEBIAN_FRONTEND=noninteractive PIP_ROOT_USER_ACTION=ignore PIP_DISABLE_PIP_VERSION_CHECK=1\n")
        shell.send("printf '\\n%s %s\\n' __OWLEXAI_PID \$\$\n")
        val (_, pid) = shell.await("__OWLEXAI_PID", System.currentTimeMillis() + 15_000)
        shell.pid = pid?.trim()?.toIntOrNull() ?: -1
        AppLog.i(TAG, "Model shell started in ${env.key}, pid ${shell.pid}")
        return shell
    }

    /** Ends the model's shell in [key] (and what it started in the background). */
    fun stopModelShell(key: String) {
        synchronized(shellLocks) { modelShells.remove(key) }?.stop()
    }

    /** Ends every model shell, so the next ones start with new settings (the Google key). */
    fun stopAllModelShells() {
        val all = synchronized(shellLocks) { modelShells.values.toList().also { modelShells.clear() } }
        all.forEach { it.stop() }
    }

    /** The folder the model's next command in [key] starts in. */
    fun modelCwd(key: String): String = synchronized(shellLocks) { modelShells[key] }?.takeIf { it.alive }?.cwd ?: "/root"

    /**
     * Runs [command] in the model's shell of the selected distro and returns what it printed
     * (stdout and stderr, cut to [maxChars]); [onOutput] sees it as it comes. A command that
     * prints nothing for [idleSeconds], or runs past [maxSeconds], is stopped.
     */
    suspend fun run(
        env: Env,
        command: String,
        idleSeconds: Long = 60,
        maxSeconds: Long = 900,
        maxChars: Int = 12_000,
        onOutput: ((String) -> Unit)? = null
    ): CommandResult =
        withContext(Dispatchers.IO) {
            if (!env.rootfs.isDirectory) error("This project's Linux is missing.")
            AppLog.i(TAG, "Model runs in ${env.key}:\n${command.take(20_000)}")
            val startCwd = modelCwd(env.key)
            updateTerm(env) { it.copy(command = command, cwd = startCwd, live = "") }
            var finalText = ""
            var finalCode: Int? = null
            try { synchronized(lockOf(env.key)) {
                var shell = synchronized(shellLocks) { modelShells[env.key] }
                if (shell == null || !shell.alive) {
                    shell?.stop()
                    shell = startShell(env)
                    synchronized(shellLocks) { modelShells[env.key] = shell }
                }
                // The command goes in a file and is sourced, so cd and variables change the shell itself.
                val id = System.nanoTime().toString(36)
                val script = File(env.rootfs, "tmp/.owlexai-$id.sh")
                script.parentFile?.mkdirs()
                script.writeText(command + "\n")
                val marker = "__OWLEXAI_DONE_$id"
                shell.send(
                    // Checked first: a syntax error in a sourced file would end the shell itself.
                    "if ${shellOf(env)} -n /tmp/.owlexai-$id.sh 2>&1; then . /tmp/.owlexai-$id.sh < /dev/null 2>&1; " +
                        "__owlexai_status=\$?; else __owlexai_status=2; fi; rm -f /tmp/.owlexai-$id.sh\n" +
                        "printf '\\n%s %s %s\\n' '$marker' \"\$__owlexai_status\" \"\$PWD\"\n"
                )
                val before = if (shell.pid > 0) childrenOf(shell.pid) else emptySet()
                runningCommands[env.key] = shell to before
                // Stopped when it prints nothing for [idleSeconds] (a server, a prompt), or after
                // [maxSeconds] in all: a long install that keeps printing may finish.
                val startedAt = System.currentTimeMillis()
                var (raw, tail) = shell.await(
                    marker, startedAt + maxSeconds * 1000, idleSeconds * 1000,
                    { text: String ->
                        val shownSoFar = clean(text).lines().filterNot { it.startsWith("proot ") }.joinToString("\n")
                        updateTerm(env) { it.copy(live = shownSoFar.takeLast(20_000)) }
                        onOutput?.invoke(shownSoFar)
                    }
                )
                val ranFor = (System.currentTimeMillis() - startedAt) / 1000
                val timedOut = tail == null && shell.alive
                if (timedOut && shell.pid > 0) {
                    // Stop only what this command started; the shell keeps its folder, its
                    // variables and the programs running in the background.
                    val started = childrenOf(shell.pid) - before
                    started.forEach(::killTree)
                    AppLog.i(TAG, "Stopped ${started.size} stuck process(es)")
                    val (more, end) = shell.await(marker, System.currentTimeMillis() + 5_000)
                    raw += more
                    tail = end
                }
                var code = -1
                if (tail != null) {
                    code = tail.substringBefore(' ').toIntOrNull() ?: -1
                    shell.cwd = tail.substringAfter(' ', "/root").ifBlank { "/root" }
                } else {
                    // Still stuck, or the shell exited: start over next time.
                    if (!shell.alive) code = runCatching { shell.process.exitValue() }.getOrDefault(-1)
                    shell.stop()
                    synchronized(shellLocks) { if (modelShells[env.key] === shell) modelShells.remove(env.key) }
                    script.delete()
                }
                var text = raw.removeSuffix("\n")
                val why = if (ranFor >= maxSeconds) "still running after ${maxSeconds / 60} min" else "nothing printed for $idleSeconds s"
                if (timedOut && tail != null) text += "\n[Stopped: $why. The shell, its folder " +
                    "and background programs are kept. Start servers and other long programs in the background: " +
                    "nohup CMD > out.log 2>&1 & — and never use tail -f, editors or other interactive programs.]"
                else if (timedOut) text += "\n[Stopped: $why; the shell was restarted in /root.]"
                else if (tail == null) text += "\n[The shell exited; the next command starts a new one in /root.]"
                if (tail != null && !timedOut && BACKGROUND.containsMatchIn(command) && shell.pid > 0) {
                    text += "\n" + backgroundReport(env, shell, before, command)
                }
                val cut = if (text.length > maxChars) "… (first part cut)\n" + text.takeLast(maxChars) else text
                AppLog.i(TAG, "Command finished: exit $code, ${raw.length} chars${if (timedOut) ", timed out" else ""}, in ${shell.cwd}")
                // proot's own notices are not the command's output.
                val shown = clean(cut).lines()
                    .filterNot { it.startsWith("proot warning:") || it.startsWith("proot info:") }
                    .joinToString("\n").trim('\n')
                finalText = shown
                finalCode = code
                CommandResult(code, shown, timedOut, if (tail != null) shell.cwd else "/root")
            } } finally {
                runningCommands.remove(env.key)
                val prompt = "root@${env.distro.id}:${shortCwd(startCwd)}# "
                val block = prompt + command.trimEnd() + "\n" + finalText.ifEmpty { "" }.let { if (it.isEmpty()) "" else it + "\n" } +
                    (if (finalCode != null && finalCode != 0) "[exit code $finalCode]\n" else if (finalCode == null) "[stopped]\n" else "")
                updateTerm(env) { it.copy(history = (it.history + block).takeLast(60_000), command = null, live = "", cwd = modelCwd(env.key)) }
            }
        }

    /** A command that ends by sending a program to the background: `… &` (not `&&`). */
    private val BACKGROUND = Regex("""(^|[^&])&\s*$""")
    private val LOG_FILE = Regex(""">>?\s*([^\s&|;<>]+)""")

    /**
     * Two seconds after a program went to the background: whether it still runs, and else
     * the end of its log, so the model does not report a server that already crashed.
     */
    private fun backgroundReport(env: Env, shell: ModelShell, before: Set<Int>, command: String): String {
        Thread.sleep(2_000)
        val alive = (childrenOf(shell.pid) - before).filter { File("/proc/$it").exists() }
        if (alive.isNotEmpty()) {
            val names = alive.joinToString(", ") { pid ->
                val cmd = runCatching { File("/proc/$pid/cmdline").readText().replace('\u0000', ' ').trim() }.getOrDefault("")
                "PID $pid" + if (cmd.isNotEmpty()) " ($cmd)" else ""
            }
            return "[Background: still running after 2 s — $names. Check it works (e.g. curl) before saying so.]"
        }
        val log = LOG_FILE.findAll(command).map { it.groupValues[1] }.lastOrNull { it != "/dev/null" && it != "&1" }
        val tail = log?.let { name ->
            val path = if (name.startsWith("/")) name else "${shell.cwd.trimEnd('/')}/$name"
            runCatching { resolve(env.rootfs, path, followLast = true).readLines().takeLast(15).joinToString("\n") }.getOrNull()
        }
        return "[Background: the program already exited within 2 s, so it is NOT running." +
            (if (tail.isNullOrBlank()) "" else " Last lines of $log:\n$tail\n") + "]"
    }

    /** The processes whose parent is [pid], read from /proc (an app sees its own). */
    private fun childrenOf(pid: Int): Set<Int> =
        File("/proc").listFiles { f -> f.name.all(Char::isDigit) }.orEmpty().mapNotNull { dir ->
            val stat = runCatching { File(dir, "stat").readText() }.getOrNull() ?: return@mapNotNull null
            // "pid (name) state ppid …": the name may hold spaces, so read after the last ')'.
            val ppid = stat.substringAfterLast(')').trim().split(' ').getOrNull(1)?.toIntOrNull()
            if (ppid == pid) dir.name.toInt() else null
        }.toSet()

    /** Kills [pid] and everything under it, children first. */
    private fun killTree(pid: Int) {
        childrenOf(pid).forEach(::killTree)
        runCatching { android.os.Process.sendSignal(pid, 9) }
    }

    private val escapes = Regex("""\u001B\[[0-?]*[ -/]*[@-~]|\u001B\][^\u0007\u001B]*(\u0007|\u001B\\)|\u001B[()][A-Za-z0-9]|\u001B[=>]""")

    /** Drops terminal colour and cursor codes. */
    internal fun clean(text: String): String = text.replace(escapes, "").replace("\r\n", "\n").replace("\r", "")
}
