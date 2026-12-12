package com.owlex.ai.update

import android.content.Context
import com.owlex.ai.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Checks GitHub releases of this repository for a newer version. */
object UpdateChecker {
    private const val TAG = "UpdateChecker"

    // Releases are read from this repository (owner/repo).
    private const val GITHUB_REPO = "Owlex-Development/Dev-App-OwlexAi"
    private const val GITHUB_API_URL = "https://api.github.com/repos/$GITHUB_REPO/releases/latest"

    data class UpdateInfo(
        val versionName: String,
        val downloadUrl: String,
        val sizeBytes: Long,
        val releaseNotes: String,
        val publishedAt: String
    )

    /** What a check found. A failed check is not the same thing as being up to date. */
    sealed class CheckResult {
        data class Available(val info: UpdateInfo) : CheckResult()
        object UpToDate : CheckResult()
        data class Failed(val reason: String) : CheckResult()
    }

    private fun describeFailure(e: Exception): String = when (e) {
        is java.net.SocketTimeoutException ->
            "GitHub did not answer in time. Check your internet connection or try another network."
        is java.net.UnknownHostException ->
            "No internet connection (could not resolve GitHub)."
        is java.net.ConnectException ->
            "Could not connect to GitHub. Check your internet connection or try another network."
        else -> "${e.javaClass.simpleName}: ${e.message ?: "unknown error"}"
    }

    suspend fun check(context: Context): CheckResult = withContext(Dispatchers.IO) {
        try {
            val current = currentVersionName(context)
            AppLog.d(TAG, "Checking for updates. Current version: $current")

            val connection = (URL(GITHUB_API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/vnd.github+json")
            }

            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                // A repository without any release answers 404 here.
                AppLog.d(TAG, "No release published yet")
                return@withContext CheckResult.UpToDate
            }
            if (code != HttpURLConnection.HTTP_OK) {
                AppLog.e(TAG, "Update check failed. HTTP $code")
                return@withContext CheckResult.Failed(
                    if (code == 403 || code == 429) {
                        "GitHub is limiting requests from this network (HTTP $code). Try again later."
                    } else {
                        "GitHub answered with HTTP $code."
                    }
                )
            }

            val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            val latest = json.getString("tag_name").removePrefix("v")
            AppLog.d(TAG, "Latest version on GitHub: $latest")

            val assets = json.getJSONArray("assets")
            val apks = (0 until assets.length()).map { assets.getJSONObject(it) }
                .filter { it.getString("name").endsWith(".apk", ignoreCase = true) }
            val chosen = selectAsset(apks.map { it.getString("name") })
                ?.let { name -> apks.first { it.getString("name") == name } }
                ?: return@withContext CheckResult.Failed("The latest release has no APK.")

            if (compareVersions(latest, current) <= 0) {
                AppLog.d(TAG, "App is up to date")
                return@withContext CheckResult.UpToDate
            }

            AppLog.i(TAG, "Update available: $current -> $latest")
            CheckResult.Available(
                UpdateInfo(
                    versionName = latest,
                    downloadUrl = chosen.getString("browser_download_url"),
                    sizeBytes = chosen.optLong("size", -1L),
                    releaseNotes = json.optString("body", ""),
                    publishedAt = json.optString("published_at", "")
                )
            )
        } catch (e: Exception) {
            AppLog.e(TAG, "Error checking for updates", e)
            CheckResult.Failed(describeFailure(e))
        }
    }

    /** Releases name their APK `owlexai-<version>.apk`; any other APK is a fallback. */
    internal fun selectAsset(names: List<String>): String? =
        names.firstOrNull { it.startsWith("owlexai-", ignoreCase = true) } ?: names.firstOrNull()

    fun currentVersionName(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"

    /**
     * Compares two dotted version names numerically, segment by segment. A pre-release
     * suffix ("1.0.3-dev") is ignored.
     *
     * @return a positive number if [a] is newer than [b], 0 if equal, negative if older
     */
    internal fun compareVersions(a: String, b: String): Int {
        val partsA = versionParts(a)
        val partsB = versionParts(b)
        for (i in 0 until maxOf(partsA.size, partsB.size)) {
            val diff = (partsA.getOrNull(i) ?: 0) - (partsB.getOrNull(i) ?: 0)
            if (diff != 0) return diff
        }
        return 0
    }

    private fun versionParts(versionName: String): List<Int> = versionName
        .substringBefore('-')
        .substringBefore('+')
        .trim()
        .split('.')
        .map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
}
