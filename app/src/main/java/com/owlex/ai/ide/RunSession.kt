package com.owlex.ai.ide

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.owlex.ai.AppLog
import com.owlex.ai.linux.LinuxEnv
import java.util.Locale
import kotlin.concurrent.thread

/**
 * The editor's output panel: one command at a time in the Linux, its output as it comes,
 * a line typed in goes to its input, and Stop ends it (and what it started).
 */
class RunSession {
    var output by mutableStateOf("")
        private set
    var running by mutableStateOf(false)
        private set

    private var process: Process? = null
    private val main = Handler(Looper.getMainLooper())
    private val pending = StringBuilder()
    private var posted = false

    private fun append(text: String) {
        synchronized(pending) {
            pending.append(text)
            if (posted) return
            posted = true
        }
        main.postDelayed({
            val chunk = synchronized(pending) { posted = false; pending.toString().also { pending.setLength(0) } }
            val all = output + chunk
            output = if (all.length > 200_000) all.substring(all.length - 150_000) else all
        }, 60)
    }

    fun clear() { output = "" }

    /** Runs [command] with the shell of [env]; [label] is how it is announced. */
    fun start(env: LinuxEnv.Env, command: String, label: String) {
        stop()
        output = ""
        append("[Running] $label\n")
        running = true
        val started = System.currentTimeMillis()
        thread(name = "owlex-run", isDaemon = true) {
            val p = runCatching {
                ProcessBuilder(LinuxEnv.prootArgs(env, listOf(LinuxEnv.shellOf(env), "-lc", command), term = "dumb"))
                    .redirectErrorStream(true)
                    .also { it.environment().putAll(LinuxEnv.hostEnv()) }
                    .start()
            }.getOrElse {
                append("Could not start: ${it.message}\n")
                main.post { running = false }
                return@thread
            }
            process = p
            val buffer = ByteArray(8192)
            val input = p.inputStream
            runCatching {
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    append(LinuxEnv.clean(String(buffer, 0, n, Charsets.UTF_8)))
                }
            }
            val code = runCatching { p.waitFor() }.getOrDefault(-1)
            val seconds = (System.currentTimeMillis() - started) / 1000.0
            append("\n[Done] exited with code=$code in ${String.format(Locale.US, "%.3f", seconds)} seconds\n")
            AppLog.i("Code", "Ran $label: exit $code in ${String.format(Locale.US, "%.1f", seconds)} s")
            main.post { if (process === p) { process = null; running = false } }
        }
    }

    /** Sends a line to what is running. */
    fun send(line: String) {
        val p = process ?: return
        append(line + "\n")
        runCatching { p.outputStream.write((line + "\n").toByteArray()); p.outputStream.flush() }
    }

    fun stop() {
        val p = process ?: return
        process = null
        runCatching { p.destroyForcibly() }
        append("\n[Stopped]\n")
        running = false
    }
}
