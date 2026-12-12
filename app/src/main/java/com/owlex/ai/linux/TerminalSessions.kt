package com.owlex.ai.linux

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.owlex.ai.AppLog
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient

/**
 * The Terminal's sessions, like Termux's: each runs a login shell of a Linux distro in a
 * real pseudo-terminal (from Termux's terminal-emulator), so full-screen programs work.
 * They keep running while the Terminal page is closed.
 */
object TerminalSessions {
    private const val TAG = "Terminal"
    private const val TRANSCRIPT_ROWS = 2000

    class Entry(val session: TerminalSession, val env: LinuxEnv.Env) {
        val distro: Distro get() = env.distro
    }

    val sessions = mutableStateListOf<Entry>()
    var current by mutableIntStateOf(0)

    /** Set by the screen showing the sessions, so output can be drawn. */
    var client: TerminalSessionClient? = null

    /** A client that forwards to [client]; a session keeps one client for its whole life. */
    private val forwarder: TerminalSessionClient = ProxyClient()

    fun currentEntry(): Entry? = sessions.getOrNull(current)

    /** Starts a new session in [env] and makes it current. */
    fun create(env: LinuxEnv.Env): Entry {
        val args = LinuxEnv.prootArgs(env, LinuxEnv.terminalShell(env), cwd = LinuxEnv.terminalFolder())
        val vars = LinuxEnv.hostEnv().map { (k, v) -> "$k=$v" } + "TERM=xterm-256color"
        // argv[0] is the program's name; the program itself is args[0].
        val session = TerminalSession(
            args.first(), env.rootfs.path,
            (listOf("proot") + args.drop(1)).toTypedArray(),
            vars.toTypedArray(), TRANSCRIPT_ROWS, forwarder
        )
        val entry = Entry(session, env)
        sessions += entry
        current = sessions.lastIndex
        AppLog.i(TAG, "Session ${sessions.size} started in ${env.key}")
        return entry
    }

    fun select(index: Int) {
        if (index in sessions.indices) current = index
    }

    fun close(entry: Entry) {
        entry.session.finishIfRunning()
        val index = sessions.indexOf(entry)
        if (index < 0) return
        sessions.removeAt(index)
        if (current >= sessions.size) current = (sessions.size - 1).coerceAtLeast(0)
        AppLog.i(TAG, "Session closed")
    }

    /** Ends every session running in [distroId], before its files are removed. */
    fun closeAll(key: String) {
        sessions.filter { it.env.key == key }.forEach(::close)
    }

    /** Forwards every callback to the screen's current [client], if any. */
    private class ProxyClient : TerminalSessionClient {
        private val c get() = client
        override fun onTextChanged(changedSession: TerminalSession) { c?.onTextChanged(changedSession) }
        override fun onTitleChanged(changedSession: TerminalSession) { c?.onTitleChanged(changedSession) }
        override fun onSessionFinished(finishedSession: TerminalSession) { c?.onSessionFinished(finishedSession) }
        override fun onCopyTextToClipboard(session: TerminalSession, text: String?) { c?.onCopyTextToClipboard(session, text) }
        override fun onPasteTextFromClipboard(session: TerminalSession?) { c?.onPasteTextFromClipboard(session) }
        override fun onBell(session: TerminalSession) { c?.onBell(session) }
        override fun onColorsChanged(session: TerminalSession) { c?.onColorsChanged(session) }
        override fun onTerminalCursorStateChange(state: Boolean) { c?.onTerminalCursorStateChange(state) }
        override fun setTerminalShellPid(session: TerminalSession, pid: Int) { c?.setTerminalShellPid(session, pid) }
        override fun getTerminalCursorStyle(): Int? = c?.terminalCursorStyle
        override fun logError(tag: String?, message: String?) { AppLog.e(tag ?: TAG, message.orEmpty()) }
        override fun logWarn(tag: String?, message: String?) { AppLog.w(tag ?: TAG, message.orEmpty()) }
        override fun logInfo(tag: String?, message: String?) { AppLog.i(tag ?: TAG, message.orEmpty()) }
        override fun logDebug(tag: String?, message: String?) = Unit
        override fun logVerbose(tag: String?, message: String?) = Unit
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) { AppLog.e(tag ?: TAG, message.orEmpty(), e) }
        override fun logStackTrace(tag: String?, e: Exception?) { AppLog.e(tag ?: TAG, "Error", e) }
    }
}
