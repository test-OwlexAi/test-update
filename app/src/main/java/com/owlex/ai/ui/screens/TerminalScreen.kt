package com.owlex.ai.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import com.owlex.ai.AppLog
import com.owlex.ai.linux.Distros
import com.owlex.ai.linux.LinuxEnv
import com.owlex.ai.linux.TerminalSessions
import com.owlex.ai.ui.theme.Iconsax
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Termux's own colours: black terminal, dark drawer, cyan for an active CTRL / ALT.
private val TermBlack = Color(0xFF000000)
private val DrawerBg = Color(0xFF212121)
private val DrawerSelected = Color(0xFF424242)
private val KeyText = Color(0xFFFFFFFF)
private val KeyActive = Color(0xFF80DEEA)
private val KeyPressed = Color(0xFF7F7F7F)

/** The terminal as its own full-screen page, opened from the Apps grid or the menu. */
@Composable
fun TerminalScreen(onBack: () -> Unit, onOpenLinux: () -> Unit, env: LinuxEnv.Env? = null) {
    // White status bar icons on the black page, as in Termux.
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val wasLight = controller?.isAppearanceLightStatusBars
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        onDispose {
            if (wasLight != null) {
                controller.isAppearanceLightStatusBars = wasLight
                controller.isAppearanceLightNavigationBars = wasLight
            }
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(TermBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        // The plain system font here, not the app's Comic.
        androidx.compose.material3.ProvideTextStyle(androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.SansSerif)) {
            TerminalContent(onOpenLinux, onExit = onBack, env = env)
        }
    }
}

/**
 * A copy of Termux's look: the terminal on black, the two rows of extra keys below, and
 * the sessions drawer from the left edge. Also shown when Terminal is pinned to the tab bar.
 */
@Composable
fun TerminalContent(onOpenLinux: () -> Unit, onExit: (() -> Unit)? = null, env: LinuxEnv.Env? = null) {
    val selected by LinuxEnv.selected.collectAsState()
    val states by LinuxEnv.states.collectAsState()
    // A project's own Linux when opened from a project; else the Linux in use.
    val target = env ?: Distros.byId(selected)?.takeIf { states[it.id] == LinuxEnv.State.Installed }?.let(LinuxEnv::envOf)
    LaunchedEffect(Unit) { AppLog.i("Terminal", "Opened with ${target?.key ?: "no Linux"}") }
    if (target == null) {
        Column(
            Modifier.fillMaxSize().background(TermBlack).padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                "No Linux installed yet.\nInstall one (Ubuntu, Debian, Alpine…) to use the terminal.",
                color = KeyText, fontFamily = FontFamily.Monospace, fontSize = 14.sp, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))
            Text(
                "OPEN LINUX",
                Modifier.clickable(onClick = onOpenLinux).padding(12.dp),
                color = KeyActive, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold
            )
        }
        return
    }
    Termux(target, onOpenLinux, onExit)
}

@Composable
private fun Termux(env: LinuxEnv.Env, onOpenLinux: () -> Unit, onExit: (() -> Unit)?) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var titles by remember { mutableIntStateOf(0) } // bumped when a title changes
    var terminalView by remember { mutableStateOf<TerminalView?>(null) }
    var fontPx by remember { mutableIntStateOf(with(density) { com.owlex.ai.Settings.terminalFontSp(context).sp.toPx() }.roundToInt().let { it - it % 2 }) }

    if (TerminalSessions.sessions.isEmpty()) TerminalSessions.create(env)
    // Another Linux or project: go to one of its sessions, or start one.
    LaunchedEffect(env.key) {
        if (TerminalSessions.currentEntry()?.env?.key != env.key) {
            val existing = TerminalSessions.sessions.indexOfFirst { it.env.key == env.key }
            if (existing >= 0) TerminalSessions.select(existing) else TerminalSessions.create(env)
        }
    }
    val entry = TerminalSessions.currentEntry()

    fun showKeyboard() {
        val v = terminalView ?: return
        v.requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
    }

    fun closeSession(session: TerminalSession) {
        TerminalSessions.sessions.firstOrNull { it.session === session }?.let(TerminalSessions::close)
        if (TerminalSessions.sessions.isEmpty()) {
            if (onExit != null) onExit() else TerminalSessions.create(env)
        }
    }

    val sessionClient = remember {
        object : TerminalSessionClient {
            override fun onTextChanged(changedSession: TerminalSession) {
                if (terminalView?.currentSession === changedSession) terminalView?.onScreenUpdated()
            }
            override fun onTitleChanged(changedSession: TerminalSession) { titles++ }
            override fun onSessionFinished(finishedSession: TerminalSession) { terminalView?.invalidate() }
            override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Terminal", text.orEmpty()))
            }
            override fun onPasteTextFromClipboard(session: TerminalSession?) {
                val text = context.getSystemService(ClipboardManager::class.java)
                    ?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: return
                session?.emulator?.paste(text)
            }
            override fun onBell(session: TerminalSession) = Unit
            override fun onColorsChanged(session: TerminalSession) { terminalView?.invalidate() }
            override fun onTerminalCursorStateChange(state: Boolean) = Unit
            override fun setTerminalShellPid(session: TerminalSession, pid: Int) = Unit
            override fun getTerminalCursorStyle(): Int? = null
            override fun logError(tag: String?, message: String?) { AppLog.e("Terminal", message.orEmpty()) }
            override fun logWarn(tag: String?, message: String?) { AppLog.w("Terminal", message.orEmpty()) }
            override fun logInfo(tag: String?, message: String?) = Unit
            override fun logDebug(tag: String?, message: String?) = Unit
            override fun logVerbose(tag: String?, message: String?) = Unit
            override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) { AppLog.e("Terminal", message.orEmpty(), e) }
            override fun logStackTrace(tag: String?, e: Exception?) { AppLog.e("Terminal", "Error", e) }
        }
    }
    DisposableEffect(Unit) {
        TerminalSessions.client = sessionClient
        onDispose { if (TerminalSessions.client === sessionClient) TerminalSessions.client = null }
    }

    val viewClient = remember {
        object : TerminalViewClient {
            override fun onScale(scale: Float): Float {
                if (scale < 0.9f || scale > 1.1f) {
                    val step = with(density) { 2.dp.toPx() }.roundToInt().coerceAtLeast(2)
                    fontPx = (fontPx + if (scale > 1f) step else -step).coerceIn(12, 96)
                    terminalView?.setTextSize(fontPx)
                    com.owlex.ai.Settings.setTerminalFontSp(context, with(density) { fontPx.toSp().value }.roundToInt())
                    return 1f
                }
                return scale
            }
            override fun onSingleTapUp(e: MotionEvent?) = showKeyboard()
            override fun shouldBackButtonBeMappedToEscape() = false
            override fun shouldEnforceCharBasedInput() = true
            override fun shouldUseCtrlSpaceWorkaround() = false
            override fun isTerminalViewSelected() = true
            override fun copyModeChanged(copyMode: Boolean) = Unit
            override fun onKeyDown(keyCode: Int, e: KeyEvent?, session: TerminalSession?): Boolean {
                // As in Termux: after "[Process completed]", Enter closes the session.
                if (session != null && !session.isRunning && keyCode == KeyEvent.KEYCODE_ENTER) {
                    closeSession(session)
                    return true
                }
                return false
            }
            override fun onKeyUp(keyCode: Int, e: KeyEvent?) = false
            override fun onLongPress(event: MotionEvent?) = false
            override fun readControlKey(): Boolean = ctrl.also { if (it) ctrl = false }
            override fun readAltKey(): Boolean = alt.also { if (it) alt = false }
            override fun readShiftKey() = false
            override fun readFnKey() = false
            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?): Boolean {
                if (session != null && !session.isRunning && codePoint == '\r'.code) {
                    closeSession(session)
                    return true
                }
                return false
            }
            override fun onEmulatorSet() = Unit
            override fun logError(tag: String?, message: String?) { AppLog.e("Terminal", message.orEmpty()) }
            override fun logWarn(tag: String?, message: String?) { AppLog.w("Terminal", message.orEmpty()) }
            override fun logInfo(tag: String?, message: String?) = Unit
            override fun logDebug(tag: String?, message: String?) = Unit
            override fun logVerbose(tag: String?, message: String?) = Unit
            override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) { AppLog.e("Terminal", message.orEmpty(), e) }
            override fun logStackTrace(tag: String?, e: Exception?) { AppLog.e("Terminal", "Error", e) }
        }
    }

    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }

    // Open the keyboard when the terminal appears, as Termux does.
    LaunchedEffect(terminalView, entry) {
        delay(250)
        showKeyboard()
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        scrimColor = Color(0x99000000),
        drawerContent = {
            ModalDrawerSheet(
                drawerShape = RectangleShape,
                drawerContainerColor = DrawerBg,
                modifier = Modifier.width(260.dp)
            ) {
                Column(Modifier.fillMaxHeight()) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(env.label, Modifier.weight(1f), color = KeyText.copy(alpha = 0.7f), fontSize = 13.sp)
                        Box(
                            Modifier.size(44.dp).clickable { scope.launch { drawer.close() }; onOpenLinux() },
                            contentAlignment = Alignment.Center
                        ) { Icon(Iconsax.Setting, "Linux", Modifier.size(22.dp), tint = KeyText) }
                    }
                    val t = titles // re-read titles when one changes
                    LazyColumn(Modifier.weight(1f)) {
                        itemsIndexed(TerminalSessions.sessions) { index, item ->
                            val title = item.session.title?.takeIf { it.isNotBlank() } ?: "~"
                            SessionRow(
                                "[${index + 1}] $title${if (t < 0) "" else ""}",
                                item.env.label,
                                selected = index == TerminalSessions.current,
                                onClick = {
                                    TerminalSessions.select(index)
                                    scope.launch { drawer.close() }
                                },
                                onLongClick = {
                                    TerminalSessions.close(item)
                                    Toast.makeText(context, "Session closed", Toast.LENGTH_SHORT).show()
                                    if (TerminalSessions.sessions.isEmpty()) TerminalSessions.create(env)
                                }
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth()) {
                        DrawerButton("KEYBOARD", Modifier.weight(1f)) {
                            scope.launch { drawer.close() }
                            showKeyboard()
                        }
                        DrawerButton("NEW SESSION", Modifier.weight(1f)) {
                            TerminalSessions.create(env)
                            scope.launch { drawer.close() }
                        }
                    }
                }
            }
        }
    ) {
        Box(Modifier.fillMaxSize().background(TermBlack)) {
            Column(Modifier.fillMaxSize()) {
                AndroidView(
                    factory = { ctx ->
                        TerminalView(ctx, null).apply {
                            setTerminalViewClient(viewClient)
                            setTextSize(fontPx)
                            // The same plain font as Owly's terminal; each letter still keeps its column.
                            setTypeface(Typeface.SANS_SERIF)
                            isFocusable = true
                            isFocusableInTouchMode = true
                            keepScreenOn = true
                            setBackgroundColor(android.graphics.Color.BLACK)
                            terminalView = this
                        }
                    },
                    update = { v ->
                        val s = TerminalSessions.currentEntry()?.session
                        if (s != null && v.currentSession !== s) {
                            v.attachSession(s)
                            v.onScreenUpdated()
                        }
                    },
                    // Termux keeps the text off the screen edges; a little more here so no
                    // letter touches a rounded corner.
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp)
                )
                ExtraKeys(
                    ctrl = ctrl,
                    alt = alt,
                    onToggleCtrl = { ctrl = !ctrl },
                    onToggleAlt = { alt = !alt },
                    onKey = { key -> terminalView?.let { sendKey(it, key, ctrl, alt); ctrl = false; alt = false } }
                )
            }
            // Swiping from the left edge opens the sessions drawer, as in Termux.
            Box(
                Modifier
                    .fillMaxHeight()
                    .width(18.dp)
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures { _, dx -> if (dx > 8) scope.launch { drawer.open() } }
                    }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SessionRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (selected) DrawerSelected else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(title, color = KeyText, fontFamily = FontFamily.SansSerif, fontSize = 15.sp, maxLines = 1)
        Text(subtitle, color = KeyText.copy(alpha = 0.5f), fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
private fun DrawerButton(text: String, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.height(48.dp).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(text, color = KeyText, fontFamily = FontFamily.SansSerif, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

/** A key of the extra keys rows. */
private sealed interface XKey {
    val label: String
    data class Code(override val label: String, val keyCode: Int) : XKey
    data class Chars(override val label: String, val text: String) : XKey
    object Ctrl : XKey { override val label = "CTRL" }
    object Alt : XKey { override val label = "ALT" }
}

/** Termux's default extra keys: ESC / - HOME ↑ END PGUP, then TAB CTRL ALT ← ↓ → PGDN. */
private val EXTRA_KEYS = listOf(
    listOf(
        XKey.Code("ESC", KeyEvent.KEYCODE_ESCAPE),
        XKey.Chars("/", "/"),
        XKey.Chars("-", "-"),
        XKey.Code("HOME", KeyEvent.KEYCODE_MOVE_HOME),
        XKey.Code("↑", KeyEvent.KEYCODE_DPAD_UP),
        XKey.Code("END", KeyEvent.KEYCODE_MOVE_END),
        XKey.Code("PGUP", KeyEvent.KEYCODE_PAGE_UP)
    ),
    listOf(
        XKey.Code("TAB", KeyEvent.KEYCODE_TAB),
        XKey.Ctrl,
        XKey.Alt,
        XKey.Code("←", KeyEvent.KEYCODE_DPAD_LEFT),
        XKey.Code("↓", KeyEvent.KEYCODE_DPAD_DOWN),
        XKey.Code("→", KeyEvent.KEYCODE_DPAD_RIGHT),
        XKey.Code("PGDN", KeyEvent.KEYCODE_PAGE_DOWN)
    )
)

@Composable
private fun ExtraKeys(
    ctrl: Boolean,
    alt: Boolean,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onKey: (XKey) -> Unit
) {
    Column(Modifier.fillMaxWidth().background(TermBlack)) {
        EXTRA_KEYS.forEach { row ->
            Row(Modifier.fillMaxWidth().height(38.dp)) {
                row.forEach { key ->
                    val active = (key == XKey.Ctrl && ctrl) || (key == XKey.Alt && alt)
                    val interaction = remember { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(if (pressed) KeyPressed else TermBlack)
                            .clickable(interactionSource = interaction, indication = null) {
                                when (key) {
                                    XKey.Ctrl -> onToggleCtrl()
                                    XKey.Alt -> onToggleAlt()
                                    else -> onKey(key)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            key.label,
                            color = if (active) KeyActive else KeyText,
                            // Termux's keys are plain Material buttons: the system font, medium weight.
                            fontSize = 14.sp,
                            fontFamily = FontFamily.SansSerif,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

/** Sends an extra key to the terminal the way Termux's extra keys do. */
private fun sendKey(view: TerminalView, key: XKey, ctrl: Boolean, alt: Boolean) {
    when (key) {
        is XKey.Code -> {
            var meta = 0
            if (ctrl) meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            if (alt) meta = meta or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
            view.onKeyDown(key.keyCode, KeyEvent(0, 0, KeyEvent.ACTION_UP, key.keyCode, 0, meta))
        }
        is XKey.Chars -> key.text.codePoints().forEach { cp ->
            view.inputCodePoint(TerminalView.KEY_EVENT_SOURCE_VIRTUAL_KEYBOARD, cp, ctrl, alt)
        }
        else -> Unit
    }
}
