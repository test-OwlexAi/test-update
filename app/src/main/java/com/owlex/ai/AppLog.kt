package com.owlex.ai

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The app's own log: everything is still sent to logcat, and also kept in a file so it
 * survives a restart or a crash and can be read and copied from the Log screen.
 *
 * Each launch writes its own file in [DIR_NAME], named by its start time, and only the
 * last [KEEP_SESSIONS] launches are kept. Each file is capped; when it grows past
 * [MAX_BYTES] only the newest part is kept.
 */
object AppLog {
    private const val DIR_NAME = "logs"
    private const val LEGACY_FILE = "app.log"
    const val KEEP_SESSIONS = 5
    // Big enough for whole chats: messages, replies and command output are all logged.
    private const val MAX_BYTES = 3 * 1024 * 1024L
    private const val KEEP_BYTES = 2 * 1024 * 1024L
    private const val LOGCAT_LINES = 1500

    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "AppLog").apply { isDaemon = true } }
    private val lock = Any()

    @Volatile
    private var file: File? = null
    private var dir: File? = null

    private val timestamp = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    /** Bumped on every line, so the uploader can tell whether there is anything new. */
    @Volatile
    var revision = 0L
        private set

    /** One launch's log file. [name] sorts by time, oldest first. */
    data class Session(val file: File) {
        val name: String get() = file.name
        /** When the launch started, from the file name. */
        val started: Date? get() = runCatching { fileTime().parse(file.nameWithoutExtension) }.getOrNull()
    }

    private fun fileTime() = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)

    /**
     * Starts this launch's log, drops launches older than the last [KEEP_SESSIONS], and
     * records uncaught exceptions. Call once, from Application.
     */
    fun init(context: Context) {
        val base = context.applicationContext.filesDir
        File(base, LEGACY_FILE).delete()
        File(base, "last-crash.log").delete()
        val logs = File(base, DIR_NAME).apply { mkdirs() }
        dir = logs
        var target = File(logs, fileTime().format(Date()) + ".log")
        // Two launches in the same second: keep both.
        var n = 1
        while (target.exists()) target = File(logs, fileTime().format(Date()) + "-${n++}.log")
        runCatching { target.writeText("") }
        file = target
        sessions().drop(KEEP_SESSIONS).forEach { it.file.delete() }
        i("App", "---- start: ${context.packageName} ${versionName(context)} ----")

        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Written directly: the process may be gone before the writer thread runs.
            append(format("E", "CRASH", "Uncaught exception on ${thread.name}", error))
            previous?.uncaughtException(thread, error)
        }
    }

    /** The kept launches, newest (this one) first. */
    fun sessions(): List<Session> =
        dir?.listFiles { f -> f.isFile && f.name.endsWith(".log") }.orEmpty()
            .sortedByDescending { it.name }
            .map(::Session)

    /** This launch's log. */
    fun current(): Session? = file?.let(::Session)

    fun v(tag: String, msg: String) { Log.v(tag, msg); record("V", tag, msg, null) }
    fun d(tag: String, msg: String) { Log.d(tag, msg); record("D", tag, msg, null) }
    fun i(tag: String, msg: String) { Log.i(tag, msg); record("I", tag, msg, null) }
    fun w(tag: String, msg: String) { Log.w(tag, msg); record("W", tag, msg, null) }
    fun e(tag: String, msg: String) { Log.e(tag, msg); record("E", tag, msg, null) }

    /** Logs at [level] (V, D, I, W or E). */
    fun log(level: String, tag: String, msg: String) = when (level) {
        "E" -> e(tag, msg); "W" -> w(tag, msg); "D" -> d(tag, msg); "V" -> v(tag, msg); else -> i(tag, msg)
    }

    fun d(tag: String, msg: String, tr: Throwable?) { Log.d(tag, msg, tr); record("D", tag, msg, tr) }
    fun w(tag: String, msg: String, tr: Throwable?) { Log.w(tag, msg, tr); record("W", tag, msg, tr) }
    fun e(tag: String, msg: String, tr: Throwable?) { Log.e(tag, msg, tr); record("E", tag, msg, tr) }

    private fun record(level: String, tag: String, msg: String, tr: Throwable?) {
        val line = format(level, tag, msg, tr)
        revision++
        writer.execute { append(line) }
        // An error: a picture of the screen it happened on, for the GitHub log.
        if (level == "E" && tag != "CRASH") runCatching { Screenshots.onError(tag) }
    }

    private fun format(level: String, tag: String, msg: String, tr: Throwable?): String {
        val sb = StringBuilder()
        sb.append(timestamp.get()!!.format(Date())).append(' ').append(level).append('/').append(tag)
            .append(": ").append(msg).append('\n')
        if (tr != null) sb.append(Log.getStackTraceString(tr)).append('\n')
        return sb.toString()
    }

    private fun append(text: String) {
        val target = file ?: return
        synchronized(lock) {
            runCatching {
                target.appendText(text)
                if (target.length() > MAX_BYTES) {
                    val bytes = target.readBytes()
                    val tail = bytes.copyOfRange((bytes.size - KEEP_BYTES).toInt().coerceAtLeast(0), bytes.size)
                    // Start at a line boundary so the first line is not cut in half.
                    val start = tail.indexOf('\n'.code.toByte()).let { if (it < 0) 0 else it + 1 }
                    target.writeBytes(tail.copyOfRange(start, tail.size))
                }
            }
        }
    }

    /** The app's own log of this launch, oldest first. */
    fun readOwn(): String {
        // Wait for lines queued so far, so what was just logged is in what is read.
        runCatching { writer.submit { }.get() }
        val target = file ?: return ""
        return synchronized(lock) { runCatching { target.readText() }.getOrDefault("") }
    }

    /**
     * The log of [session]: for this launch the full report (with the system log), for an
     * earlier one the app's own log of that launch with the device summary.
     */
    fun report(context: Context, session: Session): String =
        if (session.file == file) buildReport(context)
        else buildString {
            append("=== OwlexAi log (earlier launch) ===\n")
            append(summary(context))
            append("\n=== App log ===\n")
            append(runCatching { session.file.readText() }.getOrDefault("").ifBlank { "(empty)\n" })
        }

    /**
     * Everything in one text: a summary of the device and the app's state, the app's own log,
     * and the system log lines of this app's process (Android only lets an app read its own).
     */
    fun buildReport(context: Context): String = buildString {
        append("=== OwlexAi log ===\n")
        append(summary(context))
        append("\n=== App log ===\n")
        append(readOwn().ifBlank { "(empty)\n" })
        append("\n=== System log (this app only, last $LOGCAT_LINES lines) ===\n")
        append(readLogcat())
    }

    private fun summary(context: Context): String = buildString {
        fun line(name: String, value: Any?) = append(name).append(": ").append(value).append('\n')
        line("Time", timestamp.get()!!.format(Date()))
        line("App", "${context.packageName} ${versionName(context)}")
        line("Device", "${Build.MANUFACTURER} ${Build.MODEL}")
        line("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        line("ABIs", Build.SUPPORTED_ABIS.joinToString())
        line("Locale", Locale.getDefault())
        line("Can install updates", runCatching { context.packageManager.canRequestPackageInstalls() }.getOrNull())
        line("Installed by", runCatching { installerOf(context) }.getOrNull())
    }

    private fun readLogcat(): String = runCatching {
        val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", LOGCAT_LINES.toString())
            .redirectErrorStream(true)
            .start()
        val text = process.inputStream.bufferedReader().use { it.readText() }
        process.destroy()
        text.ifBlank { "(empty)\n" }
    }.getOrElse { "(could not read the system log: ${it.message})\n" }

    private fun installerOf(context: Context): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getInstallerPackageName(context.packageName)
        }

    fun versionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "?"
}
