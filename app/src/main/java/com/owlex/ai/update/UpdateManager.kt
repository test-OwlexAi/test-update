package com.owlex.ai.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.owlex.ai.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app updates from GitHub releases.
 *
 * The app only downloads: the update is fetched in the background and then waits in
 * [State.Ready]. Installing is left to an external installer: [installIntent] hands the
 * APK to whichever app installs APKs on the device (the system package installer, or an
 * installer such as Owlex ApkInstall), and that app does the installation.
 */
object UpdateManager {
    private const val TAG = "UpdateManager"
    private const val UPDATES_DIR = "updates"
    private const val APK_MIME = "application/vnd.android.package-archive"

    sealed interface State {
        object Idle : State
        object Checking : State
        object UpToDate : State
        data class Downloading(val version: String, val progress: Int) : State
        data class Ready(val info: UpdateChecker.UpdateInfo, val file: File) : State
        data class Failed(val reason: String) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private lateinit var app: Context
    private var job: Job? = null

    fun init(context: Context) {
        app = context.applicationContext
        // APKs of the version now installed (or older) are no longer needed.
        val current = UpdateChecker.currentVersionName(app)
        updatesDir().listFiles()?.forEach { file ->
            val version = file.name.removePrefix("owlexai-").substringBefore(".apk").removeSuffix(".part")
            if (UpdateChecker.compareVersions(version, current) <= 0 || file.name.endsWith(".part")) file.delete()
        }
    }

    /** Checks GitHub and, when there is a newer version, downloads it. Safe to call often. */
    fun checkAndDownload() {
        if (job?.isActive == true) return
        job = scope.launch {
            _state.value = State.Checking
            when (val result = UpdateChecker.check(app)) {
                is UpdateChecker.CheckResult.UpToDate -> _state.value = State.UpToDate
                is UpdateChecker.CheckResult.Failed -> _state.value = State.Failed(result.reason)
                is UpdateChecker.CheckResult.Available -> download(result.info)
            }
        }
    }

    /** Downloads the update, starting over a few times when the connection drops. */
    private fun download(info: UpdateChecker.UpdateInfo) {
        repeat(3) { attempt ->
            if (downloadOnce(info, last = attempt == 2)) return
            AppLog.w(TAG, "Download interrupted; trying again (${attempt + 2} of 3)")
            Thread.sleep(3_000L * (attempt + 1))
        }
    }

    private fun downloadOnce(info: UpdateChecker.UpdateInfo, last: Boolean): Boolean {
        val target = File(updatesDir(), "owlexai-${info.versionName}.apk")
        try {
            if (target.exists() && (info.sizeBytes <= 0 || target.length() == info.sizeBytes)) {
                AppLog.d(TAG, "Update ${info.versionName} was already downloaded")
            } else {
                val part = File(target.path + ".part")
                AppLog.i(TAG, "Downloading ${info.versionName} from ${info.downloadUrl}")
                _state.value = State.Downloading(info.versionName, 0)
                val connection = (URL(info.downloadUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 30_000
                    readTimeout = 30_000
                }
                val total = connection.contentLengthLong.takeIf { it > 0 } ?: info.sizeBytes
                connection.inputStream.use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var read = 0L
                        var lastProgress = -1
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            read += n
                            val progress = if (total > 0) (read * 100 / total).toInt() else 0
                            if (progress != lastProgress) {
                                lastProgress = progress
                                _state.value = State.Downloading(info.versionName, progress)
                            }
                        }
                    }
                }
                if (!part.renameTo(target)) error("Could not save the downloaded file")
                AppLog.i(TAG, "Downloaded ${target.length() / 1024} KB")
            }
            _state.value = State.Ready(info, target)
            AppLog.i(TAG, "Update ${info.versionName} is ready; waiting for the user to install it")
            return true
        } catch (e: Exception) {
            if (!last && e is java.io.IOException) {
                AppLog.w(TAG, "Download failed: ${e.message ?: e.javaClass.simpleName}")
                return false
            }
            AppLog.e(TAG, "Download failed", e)
            _state.value = State.Failed("Download failed: ${e.message ?: e.javaClass.simpleName}")
            return true
        }
    }

    /**
     * The intent that hands the downloaded APK to an external installer, or null when no
     * update is ready. Android lets the user pick the installer when there is more than one.
     */
    fun installIntent(): Intent? {
        val ready = _state.value as? State.Ready ?: return null
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.updates", ready.file)
        AppLog.i(TAG, "Handing ${ready.file.name} to an external installer")
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun updatesDir(): File = File(app.filesDir, UPDATES_DIR).apply { mkdirs() }
}
