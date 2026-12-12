package com.owlex.ai

import androidx.compose.runtime.remember
import com.owlex.ai.linux.LinuxEnv
import android.content.ActivityNotFoundException
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import com.owlex.ai.llm.Chats
import com.owlex.ai.ui.screens.ConnectorsScreen
import com.owlex.ai.ui.screens.BrowserScreen
import com.owlex.ai.ui.screens.FilesScreen
import com.owlex.ai.ui.screens.IdeScreen
import com.owlex.ai.ui.screens.HomeScreen
import com.owlex.ai.ui.screens.LogScreen
import com.owlex.ai.ui.screens.ModelTerminalScreen
import com.owlex.ai.ui.screens.Place
import com.owlex.ai.ui.screens.ProjectsScreen
import com.owlex.ai.ui.screens.SettingsScreen
import com.owlex.ai.ui.screens.TerminalScreen
import com.owlex.ai.ui.screens.LinuxScreen
import com.owlex.ai.ui.theme.OwlexTheme
import com.owlex.ai.ui.theme.ThemeMode
import com.owlex.ai.update.UpdateManager

/** Main is the chat with its drawer; the other screens open from the drawer and menus. */
private enum class Screen { Main, Settings, Log, Terminal, Linux, Projects, ModelTerminal, Browser, Files, Code, Connectors, Skills }

open class MainActivity : ComponentActivity() {

    /** True in Owly's floating bubble ([BubbleActivity]). */
    open val inBubble: Boolean get() = false

    /** True in the window opened from the chat head: the app in a card over other apps. */
    open val floatingWindow: Boolean get() = false

    companion object {
        /** The conversation to open, "c:<id>" or "p:<id>". */
        const val EXTRA_TARGET = "target"
    }

    private var themeMode by mutableStateOf(ThemeMode.System)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        themeMode = Settings.themeMode(this)
        // Look for an update on every launch; it downloads in the background.
        if (savedInstanceState == null) UpdateManager.checkAndDownload()

        // Once: notifications, for the floating bubble and the background notice.
        if (Build.VERSION.SDK_INT >= 33 && !inBubble && !com.owlex.ai.background.Floating.canNotify(this)) {
            val p = getSharedPreferences("floating", MODE_PRIVATE)
            if (!p.getBoolean("asked", false)) {
                p.edit().putBoolean("asked", true).apply()
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
            }
        }
        val versionName = AppLog.versionName(this)
        setContent {
            val dark = when (themeMode) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
            // Status and navigation bar icons follow the app's theme, not the system's:
            // black on the light pages, white on the dark ones.
            DisposableEffect(dark) {
                val style = if (dark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                // No grey scrim behind the 3-button navigation bar.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
                onDispose {}
            }

            OwlexTheme(dark) {
              com.owlex.ai.ui.components.FloatingFrame(floatingWindow, onClose = { finish() }) {
                var stack by rememberSaveable { mutableStateOf(listOf(Screen.Main)) }
                val updateState by UpdateManager.state.collectAsState()
                // The chat on the main page ("c:<id>", or "p:<id>" for a project's), and the
                // Linux the Terminal opens in (a project's own, or null for the Linux in use).
                // The app opens on a new chat.
                var target by rememberSaveable { mutableStateOf(intent?.getStringExtra(EXTRA_TARGET) ?: ("c:" + Chats.newId())) }
                // The bubble opens on the conversation shown last.
                androidx.compose.runtime.LaunchedEffect(target) { com.owlex.ai.background.Floating.lastTarget = target }
                var terminalEnv by remember { mutableStateOf<LinuxEnv.Env?>(null) }
                var modelTermKey by rememberSaveable { mutableStateOf("") }
                var browserEnv by rememberSaveable { mutableStateOf<String?>(null) }
                var browserUrl by rememberSaveable { mutableStateOf<String?>(null) }
                var filesEnv by rememberSaveable { mutableStateOf<String?>(null) }
                var codeEnv by rememberSaveable { mutableStateOf<String?>(null) }
                var codeFile by rememberSaveable { mutableStateOf<String?>(null) }

                // Keeps each screen's state while another screen is on top.
                val saved = rememberSaveableStateHolder()

                fun open(screen: Screen) { stack = stack + screen }
                fun back() {
                    saved.removeState(stack.last().name)
                    stack = stack.dropLast(1)
                }

                if (stack.size > 1) BackHandler { back() }

                // Named for the log and for pictures asked for from GitHub.
                val screenName = when (stack.last()) {
                    Screen.Main -> if (target.startsWith("p:")) "Project chat" else "Chat"
                    Screen.ModelTerminal -> "Model terminal"
                    else -> stack.last().name
                }
                androidx.compose.runtime.LaunchedEffect(screenName) { Screenshots.onScreen(screenName) }

                saved.SaveableStateProvider(stack.last().name) {
                    when (stack.last()) {
                        Screen.Main -> HomeScreen(
                            target = target,
                            onTarget = { target = it },
                            onOpen = { place ->
                                when (place) {
                                    Place.Projects -> open(Screen.Projects)
                                    Place.Linux -> open(Screen.Linux)
                                    // The drawer's terminal and browser stand on their own: the Linux
                                    // in use, not a project's (a project's are in its + sheet).
                                    Place.Terminal -> { terminalEnv = null; open(Screen.Terminal) }
                                    Place.Browser -> {
                                        browserEnv = null
                                        browserUrl = null
                                        open(Screen.Browser)
                                    }
                                    Place.Files -> { filesEnv = null; open(Screen.Files) }
                                    Place.Code -> { codeEnv = null; codeFile = null; open(Screen.Code) }
                                    Place.Connectors -> open(Screen.Connectors)
                                    Place.Skills -> open(Screen.Skills)
                                    Place.Settings -> open(Screen.Settings)
                                }
                            },
                            onOpenTerminal = { env -> terminalEnv = env; open(Screen.Terminal) },
                            onOpenBrowser = { key, url -> browserEnv = key; browserUrl = url; open(Screen.Browser) },
                            onOpenModelTerminal = { key -> modelTermKey = key; open(Screen.ModelTerminal) },
                            onOpenFiles = { key -> filesEnv = key; open(Screen.Files) },
                            onOpenCode = { key -> codeEnv = key; codeFile = null; open(Screen.Code) },
                            updateState = updateState,
                            onInstallUpdate = ::installUpdate
                        )
                        Screen.Projects -> ProjectsScreen(
                            onBack = ::back,
                            onOpenProject = { id -> target = "p:$id"; back() },
                            onOpenLinux = { open(Screen.Linux) }
                        )
                        Screen.Settings -> SettingsScreen(
                            themeMode = themeMode,
                            onThemeModeChange = {
                                themeMode = it
                                Settings.setThemeMode(this, it)
                            },
                            versionName = versionName,
                            updateState = updateState,
                            onCheckUpdates = { UpdateManager.checkAndDownload() },
                            onInstallUpdate = ::installUpdate,
                            onOpenLog = { open(Screen.Log) },
                            onBack = ::back
                        )
                        Screen.Log -> LogScreen(onBack = ::back)
                        Screen.ModelTerminal -> ModelTerminalScreen(
                            envKey = modelTermKey,
                            onBack = ::back,
                            onOpenTerminal = { env -> terminalEnv = env; back(); open(Screen.Terminal) }
                        )
                        Screen.Terminal -> TerminalScreen(onBack = ::back, onOpenLinux = { open(Screen.Linux) }, env = terminalEnv)
                        Screen.Browser -> BrowserScreen(envKey = browserEnv, startUrl = browserUrl, onBack = ::back)
                        Screen.Files -> FilesScreen(
                            envKey = filesEnv, onBack = ::back,
                            onEditInCode = { path -> codeEnv = filesEnv; codeFile = path; open(Screen.Code) }
                        )
                        Screen.Code -> IdeScreen(envKey = codeEnv, startFile = codeFile, onBack = ::back, onOpenTerminal = { env -> terminalEnv = env; open(Screen.Terminal) })
                        Screen.Connectors -> ConnectorsScreen(onBack = ::back)
                        Screen.Skills -> com.owlex.ai.ui.screens.SkillsScreen(onBack = ::back)
                        Screen.Linux -> LinuxScreen(onBack = ::back, onOpenTerminal = { terminalEnv = null; open(Screen.Terminal) })
                    }
                }
              }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        Screenshots.attach(this)
    }

    override fun onPause() {
        Screenshots.detach(this)
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        AppLog.i("App", "${javaClass.simpleName} on screen")
        if (!inBubble) {
            // Keeps working once the user leaves; the bubble goes while the app is on screen.
            com.owlex.ai.background.Floating.start(this)
            com.owlex.ai.background.Floating.hideBubble(this)
        }
    }

    override fun onStop() {
        super.onStop()
        AppLog.i("App", "${javaClass.simpleName} left the screen")
        if (!inBubble && !isChangingConfigurations && !isFinishing) com.owlex.ai.background.Floating.showBubble(this)
        // Leaving the app: make sure GitHub has the latest log.
        LogUploader.uploadNow()
    }

    /** Opens the downloaded update in an external installer app. */
    private fun installUpdate() {
        val intent = UpdateManager.installIntent() ?: return
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            AppLog.e("MainActivity", "No app can install APKs", e)
            Toast.makeText(this, "No installer app found", Toast.LENGTH_LONG).show()
        }
    }
}
