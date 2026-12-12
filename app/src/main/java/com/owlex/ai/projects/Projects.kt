package com.owlex.ai.projects

import android.content.Context
import com.owlex.ai.AppLog
import com.owlex.ai.LogUploader
import com.owlex.ai.linux.Distro
import com.owlex.ai.linux.Distros
import com.owlex.ai.linux.LinuxEnv
import com.owlex.ai.linux.TerminalSessions
import com.owlex.ai.llm.ChatController
import com.owlex.ai.llm.linuxPrompt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** A project: its own conversation and its own copy of a Linux, kept apart from the others. */
data class Project(val id: String, val name: String, val distroId: String, val created: Long) {
    val distro: Distro? get() = Distros.byId(distroId)
}

/**
 * The user's projects, like projects in Claude: each has a chat that remembers it and a
 * Linux of its own (a copy of an installed distro), so what one project installs, writes
 * or runs stays in it. Stored in files/projects/<id>/.
 */
object Projects {
    private const val TAG = "Projects"

    sealed interface State {
        data class Creating(val files: Int) : State
        object Ready : State
        data class Failed(val reason: String) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var app: Context

    private val _list = MutableStateFlow<List<Project>>(emptyList())
    /** Newest first. */
    val list: StateFlow<List<Project>> = _list.asStateFlow()

    private val _states = MutableStateFlow<Map<String, State>>(emptyMap())
    val states: StateFlow<Map<String, State>> = _states.asStateFlow()

    private val chats = mutableMapOf<String, ChatController>()

    private val base get() = File(app.filesDir, "projects")
    private fun dirOf(id: String) = File(base, id)
    private fun rootfsOf(id: String) = File(dirOf(id), "rootfs")

    /** The project's own Linux files, for the Linux settings (sizes, caches). */
    fun linuxRootOf(id: String): File = rootfsOf(id)

    private val _sizes = MutableStateFlow<Map<String, Long>>(emptyMap())
    /** How much each project takes on the phone (its Linux and its files), in bytes. */
    val sizes: StateFlow<Map<String, Long>> = _sizes.asStateFlow()
    @Volatile private var measuredAt = 0L

    /** Measures the projects again, at most every half minute unless [now]. */
    fun refreshSizes(now: Boolean = false) {
        if (!now && System.currentTimeMillis() - measuredAt < 30_000) return
        measuredAt = System.currentTimeMillis()
        scope.launch {
            val ids = _list.value.map { it.id }
            _sizes.value = ids.associateWith { runCatching { LinuxEnv.sizeOf(dirOf(it)) }.getOrDefault(0L) }
        }
    }
    private fun readyMarker(id: String) = File(dirOf(id), "ready")

    fun init(context: Context) {
        app = context.applicationContext
        val projects = base.listFiles().orEmpty().mapNotNull { dir ->
            runCatching {
                val o = JSONObject(File(dir, "project.json").readText())
                Project(dir.name, o.getString("name"), o.getString("distro"), o.getLong("created"))
            }.getOrNull()
        }.sortedByDescending { it.created }
        _list.value = projects
        _states.value = projects.associate {
            it.id to if (readyMarker(it.id).exists()) State.Ready else State.Failed("The copy of Linux did not finish. Delete this project and make a new one.")
        }
        AppLog.i(TAG, "${projects.size} project(s)")
        // Copies made before hard links were kept: mended once, in the background.
        scope.launch {
            projects.filter { readyMarker(it.id).exists() && !File(dirOf(it.id), "links-ok").exists() }.forEach { p ->
                runCatching {
                    val n = LinuxEnv.repairCopiedLinks(rootfsOf(p.id))
                    File(dirOf(p.id), "links-ok").writeText("ok")
                    if (n > 0) AppLog.i(TAG, "${p.id}: $n links of the copied Linux mended")
                }.onFailure { AppLog.w(TAG, "${p.id}: could not mend links: ${it.message}") }
            }
        }
    }

    fun byId(id: String?): Project? = _list.value.firstOrNull { it.id == id }

    /** The project's own Linux, once it is ready. */
    fun envOf(project: Project): LinuxEnv.Env? {
        val distro = project.distro ?: return null
        if (_states.value[project.id] != State.Ready) return null
        return LinuxEnv.Env("project-${project.id}", distro, rootfsOf(project.id), project.name)
    }

    /** The project was opened: its connectors start in its Linux now, so they are ready by the first message. */
    fun opened(project: Project) {
        val env = envOf(project) ?: return
        com.owlex.ai.mcp.Mcp.warmUp("project-${project.id}", env)
        // A copy of a Linux made before it came with them gets Node.js, uv and python3 now, once.
        if (prepared.add(project.id)) scope.launch { runCatching { com.owlex.ai.mcp.Mcp.prepareRuntimes(env) } }
    }

    private val prepared = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** The project's conversation, read from its folder the first time. */
    fun chatOf(project: Project): ChatController = chats.getOrPut(project.id) {
        ChatController(
            name = "project ${project.id}",
            scope = mainScope,
            linux = { envOf(project) },
            store = File(dirOf(project.id), "chat.json"),
            connectorsScope = "project-${project.id}"
        ) {
            "You are Owly, a helpful assistant in the OwlexAi app. " +
                "You are working on the user's project \"${project.name}\". Answer in the language the user " +
                "writes in. Be clear and concise. Format answers with Markdown when it helps." +
                (envOf(project)?.let { linuxPrompt(it) + " This Linux belongs to this project only." } ?: "")
        }
    }

    /** Makes a project with its own copy of [distro] (which must be installed). */
    fun create(name: String, distro: Distro): Project {
        val id = "p" + System.currentTimeMillis().toString(36)
        val project = Project(id, name.trim().ifEmpty { "Untitled project" }, distro.id, System.currentTimeMillis())
        dirOf(id).mkdirs()
        File(dirOf(id), "project.json").writeText(
            JSONObject().put("name", project.name).put("distro", distro.id).put("created", project.created).toString()
        )
        _list.update { listOf(project) + it }
        _states.update { it + (id to State.Creating(0)) }
        AppLog.i(TAG, "Creating ${project.name} ($id) with ${distro.id}")
        scope.launch {
            try {
                val started = System.currentTimeMillis()
                LinuxEnv.copyRootfs(LinuxEnv.rootfsOf(distro), rootfsOf(id)) { n ->
                    _states.update { it + (id to State.Creating(n)) }
                }
                File(rootfsOf(id), "root/.owlexai-project").writeText(project.name + "\n")
                readyMarker(id).writeText("ok")
                File(dirOf(id), "links-ok").writeText("ok")
                _states.update { it + (id to State.Ready) }
                AppLog.i(TAG, "$id ready in ${System.currentTimeMillis() - started} ms")
            } catch (e: Exception) {
                AppLog.e(TAG, "$id: could not copy Linux", e)
                _states.update { it + (id to State.Failed(e.message ?: e.javaClass.simpleName)) }
            } finally {
                LogUploader.uploadNow()
            }
        }
        return project
    }

    fun rename(project: Project, name: String) {
        val renamed = project.copy(name = name.trim().ifEmpty { project.name })
        File(dirOf(project.id), "project.json").writeText(
            JSONObject().put("name", renamed.name).put("distro", renamed.distroId).put("created", renamed.created).toString()
        )
        _list.update { list -> list.map { if (it.id == project.id) renamed else it } }
        chats.remove(project.id)?.stop()
    }

    /** Removes the project: its chat, its Linux and everything running in it. */
    fun delete(project: Project) {
        val key = "project-${project.id}"
        TerminalSessions.closeAll(key)
        chats.remove(project.id)?.stop()
        _list.update { list -> list.filter { it.id != project.id } }
        _states.update { it - project.id }
        scope.launch {
            LinuxEnv.stopModelShell(key)
            withContext(Dispatchers.IO) { LinuxEnv.deleteTree(dirOf(project.id)) }
            AppLog.i(TAG, "${project.id} deleted")
        }
    }
}
