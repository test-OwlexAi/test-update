package com.owlex.ai

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pictures of the app's screen, put next to the logs in the GitHub logs repository
 * (logs/<device>/screens/), so what the app showed can be checked from outside.
 *
 * A picture is taken:
 * - when asked for in logs/<device>/request.txt, one line per request: `now` for the screen
 *   that is open, or a screen's name (Chat, Project chat, Browser, Terminal, Model terminal,
 *   Linux, Projects, Settings, Log) for the next time it is open. A line is removed once its
 *   picture is uploaded. The file is read every [POLL_MS] while the app is open.
 * - when an error is logged, at most once a minute.
 *
 * Only while uploading logs is on (Settings), and only the last [KEEP] pictures are kept.
 */
object Screenshots {
    private const val TAG = "Screenshots"
    private const val POLL_MS = 20_000L
    private const val KEEP = 40
    private const val WIDTH = 720

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val main = Handler(Looper.getMainLooper())
    private var activity: WeakReference<Activity>? = null
    private var started = false
    @Volatile private var requests: List<String> = emptyList()
    @Volatile private var lastErrorShot = 0L
    /** Requests being answered: not taken again before their line is removed. */
    private val answering = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** The screen on show, as the app names it. */
    @Volatile
    var screen: String = "Start"
        private set

    private val requestPath get() = "${LogUploader.folder}/request.txt"

    /** Called when the activity comes to the front. */
    fun attach(a: Activity) {
        activity = WeakReference(a)
        if (!started) {
            started = true
            scope.launch {
                while (true) {
                    if (LogUploader.enabled && activity?.get() != null) poll()
                    delay(POLL_MS)
                }
            }
        }
    }

    /** Called when the activity leaves the front. */
    fun detach(a: Activity) {
        if (activity?.get() === a) activity = null
    }

    /** The app moved to [name]: logged, and pictured if a request waits for it. */
    fun onScreen(name: String) {
        if (name == screen) return
        screen = name
        AppLog.i("UI", "Screen: $name")
        requests.firstOrNull { it.equals(name, ignoreCase = true) && answering.add(it.lowercase()) }?.let { line ->
            // Lets the screen draw first.
            main.postDelayed({ capture("asked for $name", line) }, 1_500)
        }
    }

    /** An error was logged: a picture of where it happened. */
    fun onError(tag: String) {
        if (!LogUploader.enabled || activity?.get() == null) return
        val now = System.currentTimeMillis()
        if (now - lastErrorShot < 60_000) return
        lastErrorShot = now
        main.postDelayed({ capture("error in $tag", null) }, 500)
    }

    private suspend fun poll() {
        val lines = LogUploader.read(requestPath)?.first.orEmpty()
            .lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        requests = lines
        lines.firstOrNull { (it.equals("now", true) || it.equals(screen, true)) && answering.add(it.lowercase()) }?.let { line ->
            main.post { capture(if (line.equals("now", true)) "asked for now" else "asked for $line", line) }
        }
    }

    /** Takes the picture of what is on screen and uploads it; [request] is the line it answers. */
    private fun capture(reason: String, request: String?) {
        val a = activity?.get()
        val view = a?.window?.decorView
        if (a == null || view == null || view.width <= 0 || view.height <= 0) {
            request?.let { answering.remove(it.lowercase()) }
            return
        }
        val full = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val shown = screen
        try {
            PixelCopy.request(a.window, full, { result ->
                if (result != PixelCopy.SUCCESS) {
                    AppLog.w(TAG, "Could not take a picture of $shown: PixelCopy $result")
                    full.recycle()
                    request?.let { answering.remove(it.lowercase()) }
                    return@request
                }
                scope.launch { upload(full, shown, reason, request) }
            }, main)
        } catch (e: Exception) {
            AppLog.w(TAG, "Could not take a picture of $shown: ${e.message}")
            request?.let { answering.remove(it.lowercase()) }
        }
    }

    private suspend fun upload(full: Bitmap, shown: String, reason: String, request: String?) {
        try { uploadLocked(full, shown, reason, request) } finally { request?.let { answering.remove(it.lowercase()) } }
    }

    private suspend fun uploadLocked(full: Bitmap, shown: String, reason: String, request: String?) = lock.withLock {
        val scaled = if (full.width > WIDTH) {
            Bitmap.createScaledBitmap(full, WIDTH, full.height * WIDTH / full.width, true).also { full.recycle() }
        } else full
        val bytes = ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
            out.toByteArray()
        }
        scaled.recycle()
        val time = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val name = "$time-${shown.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-')}.jpg"
        val path = "${LogUploader.folder}/screens/$name"
        if (!LogUploader.putBytes(path, bytes, "Screen of ${android.os.Build.MODEL}: $shown")) {
            AppLog.w(TAG, "Could not upload the picture of $shown")
            return@withLock
        }
        AppLog.i(TAG, "Picture of $shown ($reason) uploaded: $path, ${bytes.size / 1024} KB")
        if (request != null) {
            // The request is answered: take its line out.
            LogUploader.read(requestPath)?.let { (text, _) ->
                val lines = text.lines()
                val i = lines.indexOfFirst { it.trim().equals(request, true) }
                if (i >= 0) {
                    val rest = lines.filterIndexed { n, _ -> n != i }.joinToString("\n").trim()
                    if (rest.isEmpty()) LogUploader.read(requestPath)?.second?.let { LogUploader.remove(requestPath, it) }
                    else LogUploader.putBytes(requestPath, (rest + "\n").toByteArray(), "Request answered")
                    requests = rest.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
                }
            }
        }
        // Keeps the newest pictures only.
        val all = LogUploader.list("${LogUploader.folder}/screens")
        all.dropLast(KEEP).forEach { (file, sha) -> LogUploader.remove("${LogUploader.folder}/screens/$file", sha) }
    }
}
