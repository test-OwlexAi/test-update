package com.owlex.ai.llm

import android.content.Context
import com.owlex.ai.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What Owly may do without asking, in chats ("chats") or in each project ("project-<id>"):
 * use connectors' tools, change files, run commands. Each is asked about, always allowed or
 * always refused; a tool the user allowed for good is remembered here too.
 */
object Permissions {
    enum class Mode(val label: String, val hint: String) {
        Ask("Ask every time", "Owly asks before it does it"),
        Allow("Always allow", "Owly does it without asking"),
        Deny("Always deny", "Owly is never allowed to")
    }

    enum class Kind(val label: String, val doing: String) {
        Connectors("Use connectors", "use connectors' tools"),
        Edits("Edit files", "create and change files"),
        Commands("Run commands", "run commands and scripts")
    }

    private lateinit var app: Context
    private val prefs get() = app.getSharedPreferences("permissions", Context.MODE_PRIVATE)

    private val _version = MutableStateFlow(0)
    /** Changes when any setting does, so screens redraw. */
    val version: StateFlow<Int> = _version.asStateFlow()

    fun init(context: Context) {
        app = context.applicationContext
    }

    fun mode(scope: String, kind: Kind): Mode =
        prefs.getString("$scope|${kind.name}", null)?.let { s -> Mode.entries.firstOrNull { it.name == s } } ?: Mode.Ask

    fun setMode(scope: String, kind: Kind, mode: Mode) {
        prefs.edit().putString("$scope|${kind.name}", mode.name).apply()
        // A new choice starts afresh: tools allowed one by one are asked about again.
        if (kind == Kind.Connectors) forgetTools(scope)
        AppLog.i(TAG, "$scope: ${kind.label} → ${mode.label}")
        _version.value++
    }

    /** [tool] ("github.get_me") was allowed for good in [scope]. */
    fun allowedForGood(scope: String, tool: String): Boolean = tool in tools(scope)

    fun allowForGood(scope: String, tool: String) {
        prefs.edit().putStringSet("$scope|tools", tools(scope) + tool).apply()
        AppLog.i(TAG, "$scope: $tool always allowed")
        _version.value++
    }

    fun tools(scope: String): Set<String> = prefs.getStringSet("$scope|tools", emptySet()).orEmpty().toSet()

    fun forgetTools(scope: String) {
        prefs.edit().remove("$scope|tools").apply()
        _version.value++
    }

    /** May Owly suggest adding connectors that need no key (asking the user each time)? On by default. */
    fun suggestsConnectors(scope: String): Boolean = prefs.getBoolean("$scope|suggest", true)

    fun setSuggestsConnectors(scope: String, on: Boolean) {
        prefs.edit().putBoolean("$scope|suggest", on).apply()
        AppLog.i(TAG, "$scope: connector suggestions ${if (on) "on" else "off"}")
        _version.value++
    }

    private const val TAG = "Permissions"
}
