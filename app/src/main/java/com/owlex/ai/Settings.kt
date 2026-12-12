package com.owlex.ai

import android.content.Context
import com.owlex.ai.ui.theme.ThemeMode

/** The user's settings, kept in SharedPreferences. */
object Settings {
    private const val PREFS = "settings"
    private const val KEY_THEME = "theme"
    private const val KEY_CHAT_MODEL = "chat_model"
    private const val KEY_TEMPERATURE = "temperature"
    private const val KEY_LOG_UPLOAD = "log_upload"
    private const val KEY_LINUX_DISTRO = "linux_distro"
    private const val KEY_LINUX_FOR_MODEL = "linux_for_model"

    /** Choices offered on the Settings page. */
    val TEMPERATURES = listOf(0.2f, 0.5f, 0.7f, 1.0f)
    const val DEFAULT_TEMPERATURE = 0.7f

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun themeMode(context: Context): ThemeMode {
        val saved = prefs(context).getString(KEY_THEME, null)
        return ThemeMode.entries.firstOrNull { it.name == saved } ?: ThemeMode.System
    }

    fun setThemeMode(context: Context, mode: ThemeMode) {
        prefs(context).edit().putString(KEY_THEME, mode.name).apply()
    }

    /**
     * The user's Google AI (Gemini API) keys, in the order they are used: when one's free
     * requests for the day are used up, the next goes on. Kept in the app's private storage only.
     */
    fun googleKeys(context: Context): List<String> {
        val p = prefs(context)
        p.getString("google_keys", null)?.let { saved -> return saved.split('\n').map { it.trim() }.filter { it.isNotEmpty() } }
        return listOfNotNull(p.getString("google_key", null)?.trim()?.takeIf { it.isNotEmpty() })
    }

    fun setGoogleKeys(context: Context, keys: List<String>) {
        val list = keys.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        prefs(context).edit().putString("google_keys", list.joinToString("\n")).putString("google_key", list.firstOrNull()).apply()
    }

    /** The first key: the one programs in Linux get as GEMINI_API_KEY. */
    fun googleKey(context: Context): String? = googleKeys(context).firstOrNull()

    /** Gemini models hidden because they are not free on the user's key. */
    fun geminiHidden(context: Context): Set<String> = prefs(context).getStringSet("gemini_hidden", emptySet()).orEmpty()

    fun setGeminiHidden(context: Context, ids: Set<String>) {
        prefs(context).edit().putStringSet("gemini_hidden", ids).apply()
    }

    /** The Gemini models the key could use when last checked, as JSON. */
    fun geminiModels(context: Context): String? = prefs(context).getString("gemini_models", null)

    fun setGeminiModels(context: Context, json: String?) {
        prefs(context).edit().putString("gemini_models", json).apply()
    }

    fun chatModel(context: Context): String? = prefs(context).getString(KEY_CHAT_MODEL, null)

    fun setChatModel(context: Context, id: String?) {
        prefs(context).edit().putString(KEY_CHAT_MODEL, id).apply()
    }

    /** How creative replies are: low is focused and repeatable, high is varied. */
    fun temperature(context: Context): Float = prefs(context).getFloat(KEY_TEMPERATURE, DEFAULT_TEMPERATURE)

    fun setTemperature(context: Context, value: Float) {
        prefs(context).edit().putFloat(KEY_TEMPERATURE, value).apply()
    }

    /** Whether logs are sent to the logs repository on GitHub. On by default. */
    fun logUpload(context: Context): Boolean = prefs(context).getBoolean(KEY_LOG_UPLOAD, true)

    fun setLogUpload(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOG_UPLOAD, on).apply()
    }

    /** The Linux the Terminal opens and the model uses (a [com.owlex.ai.linux.Distro] id). */
    fun linuxDistro(context: Context): String? = prefs(context).getString(KEY_LINUX_DISTRO, null)

    fun setLinuxDistro(context: Context, id: String?) {
        prefs(context).edit().putString(KEY_LINUX_DISTRO, id).apply()
    }

    /** Whether the chat model may run commands in the selected Linux. On by default. */
    fun linuxForModel(context: Context): Boolean = prefs(context).getBoolean(KEY_LINUX_FOR_MODEL, true)

    fun setLinuxForModel(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_LINUX_FOR_MODEL, on).apply()
    }

    /** The port of the main Linux's servers (PORT); null: its own automatic one. Projects keep theirs. */
    fun linuxPort(context: Context): Int? = prefs(context).getInt("linux_port", 0).takeIf { it in 1024..65535 }

    fun setLinuxPort(context: Context, port: Int?) {
        prefs(context).edit().putInt("linux_port", port ?: 0).apply()
    }

    /** The Terminal's text size, in sp. */
    fun terminalFontSp(context: Context): Int = prefs(context).getInt("terminal_font_sp", 11)

    fun setTerminalFontSp(context: Context, sp: Int) {
        prefs(context).edit().putInt("terminal_font_sp", sp.coerceIn(7, 30)).apply()
    }

    /** The folder the Terminal starts in. */
    fun terminalFolder(context: Context): String = prefs(context).getString("terminal_folder", null) ?: "/root"

    fun setTerminalFolder(context: Context, path: String) {
        prefs(context).edit().putString("terminal_folder", path.trim().ifEmpty { "/root" }).apply()
    }
}
