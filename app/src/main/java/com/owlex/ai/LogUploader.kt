package com.owlex.ai

import android.content.Context
import android.os.Build
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Keeps a copy of the logs in a GitHub repository: one folder per device, holding one file
 * per launch, for the last [AppLog.KEEP_SESSIONS] launches (older files are deleted).
 *
 * It uploads a minute after something new was logged and when the app goes to the
 * background. At start it also uploads the previous launch once more, so a crash at its
 * end is not lost. The token comes from the build ([BuildConfig.LOG_TOKEN], set from the
 * LOG_UPLOAD_TOKEN repository secret); without it, or when turned off in Settings,
 * uploading is off.
 *
 * The token ends up inside the APK, so it must only be able to write to the logs
 * repository, never to the app's own.
 */
object LogUploader {
    private const val TAG = "LogUploader"
    const val REPO = "Owlex-Development/Dev-App-OwlexAi-Logs"
    private const val INTERVAL_MS = 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val _status = MutableStateFlow("Not uploaded yet")
    val status: StateFlow<String> = _status.asStateFlow()

    private lateinit var app: Context
    /** This device's folder in [REPO]: logs/<model>-<id>. */
    lateinit var folder: String
        private set
    private var uploadedRevision = -1L
    private var started = false

    val hasToken: Boolean get() = BuildConfig.LOG_TOKEN.isNotEmpty()

    /** Uploading needs a token in the build and the Settings switch on. */
    val enabled: Boolean get() = hasToken && Settings.logUpload(app)

    fun init(context: Context) {
        app = context.applicationContext
        folder = "logs/${deviceName()}-${deviceId()}"
        refresh()
    }

    /** Starts or stops uploading after the Settings switch changed. */
    fun refresh() {
        if (!hasToken) {
            _status.value = "Upload to GitHub is off: this build has no log token"
            return
        }
        if (!Settings.logUpload(app)) {
            _status.value = "Upload to GitHub is off in Settings"
            return
        }
        _status.value = "Not uploaded yet"
        if (started) {
            uploadNow()
            return
        }
        started = true
        scope.launch {
            lock.withLock {
                // The previous launch, as it ended (a crash may have been written after its
                // last upload), then remove what is beyond the kept launches.
                AppLog.sessions().getOrNull(1)?.let { put(pathOf(it), AppLog.report(app, it)) }
                runCatching { prune() }.onFailure { android.util.Log.w(TAG, "Could not remove old logs", it) }
            }
            while (true) {
                delay(INTERVAL_MS)
                if (enabled && AppLog.revision != uploadedRevision) uploadNow()
            }
        }
    }

    private fun pathOf(session: AppLog.Session) = "$folder/${session.name}"

    /** Uploads this launch's log now (in the background). */
    fun uploadNow() {
        if (!enabled) return
        val session = AppLog.current() ?: return
        scope.launch {
            lock.withLock {
                val revision = AppLog.revision
                val path = pathOf(session)
                if (put(path, AppLog.buildReport(app))) {
                    uploadedRevision = revision
                    val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
                    _status.value = "Uploaded to GitHub at $time · $path"
                }
            }
        }
    }

    /**
     * Deletes this device's files that are not one of the kept launches, and the single
     * file per device that older versions wrote.
     */
    private fun prune() {
        val keep = AppLog.sessions().map { it.name }.toSet()
        val listing = open(api(folder), "GET")
        if (listing.responseCode == 200) {
            val files = JSONArray(listing.inputStream.bufferedReader().use { it.readText() })
            for (i in 0 until files.length()) {
                val entry = files.getJSONObject(i)
                val name = entry.getString("name")
                // Only old launch logs: request.txt and the screens folder stay.
                if (entry.optString("type") == "file" && name.endsWith(".log") && name !in keep) {
                    delete("$folder/$name", entry.getString("sha"))
                }
            }
        }
        listOf("$folder.log", "$folder-last-crash.log").forEach { legacy ->
            currentSha(api(legacy))?.let { delete(legacy, it) }
        }
    }

    private fun api(path: String) = "https://api.github.com/repos/$REPO/contents/$path"

    /** The text of [path] in [REPO] and its sha, or null when it does not exist. */
    fun read(path: String): Pair<String, String>? = runCatching {
        val connection = open(api(path), "GET")
        if (connection.responseCode != 200) return null
        val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        String(Base64.decode(json.getString("content"), Base64.DEFAULT)) to json.getString("sha")
    }.getOrNull()

    /** The files in the folder [path] of [REPO], name to sha, oldest name first. */
    fun list(path: String): List<Pair<String, String>> = runCatching {
        val connection = open(api(path), "GET")
        if (connection.responseCode != 200) return emptyList()
        val files = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
        (0 until files.length()).map { files.getJSONObject(it) }
            .filter { it.optString("type") == "file" }
            .map { it.getString("name") to it.getString("sha") }
            .sortedBy { it.first }
    }.getOrDefault(emptyList())

    /** Deletes [path] from [REPO]. */
    fun remove(path: String, sha: String) = delete(path, sha)

    /** Creates or overwrites [path] in [REPO] with [bytes]. */
    fun putBytes(path: String, bytes: ByteArray, message: String): Boolean = put(path, bytes, message)

    private fun delete(path: String, sha: String) {
        runCatching {
            val body = JSONObject().put("message", "Remove old log").put("sha", sha)
            val connection = open(api(path), "DELETE").apply {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(body.toString().toByteArray()) }
            }
            android.util.Log.i(TAG, "Deleted $path: HTTP ${connection.responseCode}")
        }.onFailure { android.util.Log.w(TAG, "Could not delete $path", it) }
    }

    /** Creates or overwrites [filePath] in [REPO] through the GitHub contents API. */
    private fun put(filePath: String, text: String): Boolean =
        put(filePath, text.toByteArray(), "Log from ${Build.MANUFACTURER} ${Build.MODEL}")

    /**
     * Two writes to the repository at the same moment (the log and a picture) clash on
     * GitHub (409): the later one is tried again.
     */
    private fun put(filePath: String, bytes: ByteArray, message: String): Boolean {
        repeat(3) { attempt ->
            when (putOnce(filePath, bytes, message)) {
                200, 201 -> return true
                409, 422 -> Thread.sleep(1500L * (attempt + 1))
                else -> return false
            }
        }
        return false
    }

    private fun putOnce(filePath: String, bytes: ByteArray, message: String): Int = try {
        val api = api(filePath)
        val body = JSONObject()
            .put("message", message)
            .put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
        currentSha(api)?.let { body.put("sha", it) }

        val connection = open(api, "PUT").apply {
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = connection.responseCode
        if (code != 200 && code != 201) {
            val error = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty().take(200)
            // Logged to logcat only: writing it to the app log would trigger another upload.
            android.util.Log.w(TAG, "Upload failed: HTTP $code $error")
            _status.value = "Upload failed: HTTP $code"
        }
        code
    } catch (e: Exception) {
        android.util.Log.w(TAG, "Upload failed", e)
        _status.value = "Upload failed: ${e.message ?: e.javaClass.simpleName}"
        -1
    }

    /** The file's current blob sha, needed to overwrite it; null when it does not exist yet. */
    private fun currentSha(api: String): String? {
        val connection = open(api, "GET")
        if (connection.responseCode != 200) return null
        return JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).optString("sha", null)
    }

    private fun open(url: String, method: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("Accept", "application/vnd.github+json")
        setRequestProperty("Authorization", "Bearer ${BuildConfig.LOG_TOKEN}")
        setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
    }

    private fun deviceName(): String =
        "${Build.MANUFACTURER}-${Build.MODEL}".replace(Regex("[^A-Za-z0-9._-]"), "_")

    /** A random id kept for this install, so two phones of the same model get two files. */
    private fun deviceId(): String {
        val prefs = app.getSharedPreferences("log_upload", Context.MODE_PRIVATE)
        return prefs.getString("id", null) ?: UUID.randomUUID().toString().take(8).also {
            prefs.edit().putString("id", it).apply()
        }
    }
}
