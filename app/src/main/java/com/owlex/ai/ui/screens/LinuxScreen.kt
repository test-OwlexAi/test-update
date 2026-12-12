package com.owlex.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.owlex.ai.AppLog
import com.owlex.ai.Settings
import com.owlex.ai.files.FileKinds
import com.owlex.ai.linux.Distros
import com.owlex.ai.linux.LinuxEnv
import com.owlex.ai.mcp.Mcp
import com.owlex.ai.mcp.McpCatalog
import com.owlex.ai.projects.Projects
import com.owlex.ai.ui.components.HintText
import com.owlex.ai.ui.components.PrimaryButton
import com.owlex.ai.ui.components.ScreenTopBar
import com.owlex.ai.ui.components.SecondaryButton
import com.owlex.ai.ui.components.SectionLabel
import com.owlex.ai.ui.components.TextFieldBox
import com.owlex.ai.ui.components.edgeFade
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexRadius
import com.owlex.ai.ui.theme.OwlexSize
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** The Linux app as its own page, opened from the Apps grid. */
@Composable
fun LinuxScreen(onBack: () -> Unit, onOpenTerminal: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .background(OwlexColors.Background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        ScreenTopBar("Ubuntu", onBack, action = Iconsax.Terminal, actionDescription = "Terminal", onAction = onOpenTerminal)
        LinuxContent(onOpenTerminal)
    }
}

/** What was measured in the Linux, read on a background thread. */
private data class Facts(
    val version: String? = null,
    val baseSize: Long? = null,
    val caches: Long? = null,
    val tools: Map<String, String?> = emptyMap()
)

/**
 * Ubuntu's settings: install it, see what it holds and how much room it takes, keep its tools
 * and packages working, the Terminal's preferences, the port of its servers, and remove it.
 * Also shown when Linux is pinned to the tab bar.
 */
@Composable
fun LinuxContent(onOpenTerminal: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val distro = Distros.ubuntu
    val states by LinuxEnv.states.collectAsState()
    val state = states[distro.id] ?: LinuxEnv.State.NotInstalled
    val installed = state == LinuxEnv.State.Installed
    val env = remember(installed) { if (installed) LinuxEnv.envOf(distro) else null }
    val projects by Projects.list.collectAsState()
    val projectSizes by Projects.sizes.collectAsState()

    var refresh by remember { mutableIntStateOf(0) }
    var facts by remember { mutableStateOf(Facts()) }
    // One piece of work at a time: what it is, and its last lines.
    var work by remember { mutableStateOf<String?>(null) }
    val lines = remember { mutableStateListOf<String>() }
    var result by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var forModel by remember { mutableStateOf(Settings.linuxForModel(context)) }

    LaunchedEffect(installed, refresh) {
        if (env == null) { facts = Facts(); return@LaunchedEffect }
        facts = facts.copy(version = LinuxEnv.versionOf(env))
        Projects.refreshSizes(now = true)
        val sizes = withContext(Dispatchers.IO) {
            LinuxEnv.sizeOf(env.rootfs) to (LinuxEnv.cacheSizeOf(env.rootfs) + projects.sumOf { LinuxEnv.cacheSizeOf(Projects.linuxRootOf(it.id)) })
        }
        facts = facts.copy(baseSize = sizes.first, caches = sizes.second)
        val tools = linkedMapOf<String, String?>()
        for (r in McpCatalog.Runtime.values()) { tools[r.label] = runCatching { Mcp.versionOf(env, r) }.getOrNull(); facts = facts.copy(tools = tools.toMap()) }
        tools["Chromium"] = runCatching { Mcp.chromiumVersion(env) }.getOrNull()
        facts = facts.copy(tools = tools.toMap())
    }

    /** Runs [block] as the page's one piece of work, showing its lines. */
    fun start(label: String, block: suspend (onLine: (String) -> Unit) -> String) {
        if (work != null) return
        work = label; lines.clear(); result = null
        AppLog.i("Linux", "Settings: $label")
        scope.launch {
            val onLine: (String) -> Unit = { line ->
                val clean = LinuxEnv.clean(line).trim()
                if (clean.isNotEmpty()) scope.launch { lines.add(clean.take(200)); while (lines.size > 6) lines.removeAt(0) }
            }
            result = runCatching { withContext(Dispatchers.IO) { block(onLine) } }.getOrElse { "Failed: ${it.message}" }
            AppLog.i("Linux", "Settings: $label → $result")
            work = null
            refresh++
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().edgeFade(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = OwlexSpace.lg, vertical = OwlexSize.EdgeFade),
        verticalArrangement = Arrangement.spacedBy(OwlexSpace.sm)
    ) {
        // ---- Status ----
        item {
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(distro.name, style = OwlexType.TopTitle, color = OwlexColors.TextPrimary)
                        Text(
                            when {
                                installed -> (facts.version ?: "Installed") + " · ARM64"
                                state is LinuxEnv.State.Installing -> "Installing…"
                                else -> "Not installed · about ${distro.approxMb} MB to download"
                            },
                            style = OwlexType.Hint, color = OwlexColors.TextTertiary
                        )
                    }
                    if (installed) Pill("Installed")
                }
                Spacer(Modifier.height(OwlexSpace.xs))
                Text("Runs inside OwlexAi without root. Every project gets its own copy, so projects never mix.", style = OwlexType.Body, color = OwlexColors.TextSecondary)
                if (state is LinuxEnv.State.Installing) {
                    Spacer(Modifier.height(OwlexSpace.md))
                    Progress(if (state.total > 0) state.bytes.toFloat() / state.total else 0f)
                    Spacer(Modifier.height(OwlexSpace.xxs))
                    Text(
                        if (state.total > 0) String.format(Locale.US, "%s · %.1f of %.1f MB", state.step, state.bytes / 1e6, state.total / 1e6) else state.step,
                        style = OwlexType.Hint, color = OwlexColors.TextTertiary
                    )
                }
                if (state is LinuxEnv.State.Failed) {
                    Spacer(Modifier.height(OwlexSpace.sm))
                    Text("Install failed: ${state.reason}", style = OwlexType.Hint, color = OwlexColors.Error)
                }
                Spacer(Modifier.height(OwlexSpace.md))
                when (state) {
                    LinuxEnv.State.NotInstalled -> PrimaryButton("Install Ubuntu", { LinuxEnv.install(distro) }, Modifier.fillMaxWidth())
                    is LinuxEnv.State.Failed -> PrimaryButton("Try again", { LinuxEnv.install(distro) }, Modifier.fillMaxWidth())
                    is LinuxEnv.State.Installing -> PrimaryButton("Installing…", {}, Modifier.fillMaxWidth(), enabled = false)
                    LinuxEnv.State.Installed -> PrimaryButton("Open Terminal", { LinuxEnv.select(distro.id); onOpenTerminal() }, Modifier.fillMaxWidth(), icon = Iconsax.Terminal)
                }
            }
        }
        if (!installed || env == null) return@LazyColumn

        // ---- Work in progress, or its result ----
        if (work != null || result != null) item {
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (work != null) androidx.compose.material3.CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 1.5.dp, color = OwlexColors.TextTertiary)
                    else Icon(Iconsax.TickCircleBold, null, Modifier.size(16.dp), tint = OwlexColors.TextTertiary)
                    Spacer(Modifier.width(OwlexSpace.xs))
                    Text(work ?: result.orEmpty(), Modifier.weight(1f), style = OwlexType.Body, color = OwlexColors.TextPrimary)
                    if (work == null) TextButton(onClick = { result = null }) { Text("OK", color = OwlexColors.TextSecondary) }
                }
                if (lines.isNotEmpty() && work != null) {
                    Spacer(Modifier.height(OwlexSpace.xs))
                    Column(Modifier.fillMaxWidth().clip(OwlexRadius.SmallShape).background(OwlexColors.Fill).padding(OwlexSpace.sm)) {
                        lines.forEach { Text(it, style = MonoStyle, color = OwlexColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }

        // ---- Tools ----
        item { SectionLabel("Tools for connectors", Modifier.padding(top = OwlexSpace.md, start = OwlexSpace.xs)) }
        item {
            Card(padding = false) {
                val all = McpCatalog.Runtime.values().map { it.label to it } + listOf("Chromium" to null)
                all.forEachIndexed { i, (label, runtime) ->
                    val version = facts.tools[label]
                    val measured = facts.tools.containsKey(label)
                    SettingRow(
                        if (runtime == null) Iconsax.Global else Iconsax.Code, label,
                        when {
                            !measured -> "Checking…"
                            version != null -> version
                            runtime == null -> "Not installed · for Playwright (about 150 MB)"
                            else -> "Not installed"
                        }
                    ) {
                        SmallButton(if (version == null && measured) "Install" else "Reinstall", enabled = work == null && measured) {
                            start(if (runtime == null) "Installing Chromium" else "Reinstalling $label") { onLine ->
                                val ok = if (runtime == null) Mcp.installChromium(env, onLine) else Mcp.reinstall(env, runtime, onLine)
                                if (ok) "$label is ready" else "$label could not be installed (see the Log)"
                            }
                        }
                    }
                    if (i < all.lastIndex) RowDivider()
                }
            }
        }

        // ---- Space ----
        item { SectionLabel("Space", Modifier.padding(top = OwlexSpace.md, start = OwlexSpace.xs)) }
        item {
            Card(padding = false) {
                SettingRow(Iconsax.Driver, "Ubuntu", facts.baseSize?.let(FileKinds::sizeText) ?: "Measuring…")
                projects.forEach { p ->
                    RowDivider()
                    SettingRow(Iconsax.Folder, p.name, projectSizes[p.id]?.let(FileKinds::sizeText) ?: "Measuring…")
                }
                RowDivider()
                SettingRow(Iconsax.Trash, "Downloaded files", (facts.caches?.let(FileKinds::sizeText) ?: "Measuring…") + " · npm, uv, pip and apt; they come again when needed") {
                    SmallButton("Clean", enabled = work == null && (facts.caches ?: 0) > 0) {
                        start("Cleaning downloaded files") {
                            val freed = LinuxEnv.cleanCaches(env.rootfs) + projects.sumOf { LinuxEnv.cleanCaches(Projects.linuxRootOf(it.id)) }
                            "Freed ${FileKinds.sizeText(freed)}"
                        }
                    }
                }
            }
        }

        // ---- Maintenance ----
        item { SectionLabel("Maintenance", Modifier.padding(top = OwlexSpace.md, start = OwlexSpace.xs)) }
        item {
            Card(padding = false) {
                SettingRow(Iconsax.Setting, "Repair", "Installs missing tools again and mends broken links") {
                    SmallButton("Repair", enabled = work == null) {
                        start("Repairing Ubuntu") { onLine ->
                            val links = LinuxEnv.repairCopiedLinks(env.rootfs) + projects.sumOf { LinuxEnv.repairCopiedLinks(Projects.linuxRootOf(it.id)) }
                            Mcp.prepareRuntimes(env, onLine)
                            "Repaired" + if (links > 0) " ($links links mended)" else ""
                        }
                    }
                }
                RowDivider()
                SettingRow(Iconsax.Refresh, "Update packages", "apt update and upgrade: newer versions of what is installed") {
                    SmallButton("Update", enabled = work == null) {
                        start("Updating packages") { onLine ->
                            val ok = Mcp.runFor(env, "export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get -y upgrade", 3600, onLine)
                            if (ok) "Packages are up to date" else "Update failed (see the Log)"
                        }
                    }
                }
            }
        }

        // ---- Terminal ----
        item { SectionLabel("Terminal", Modifier.padding(top = OwlexSpace.md, start = OwlexSpace.xs)) }
        item {
            Card(padding = false) {
                var font by remember { mutableIntStateOf(Settings.terminalFontSp(context)) }
                SettingRow(Iconsax.TextIcon, "Text size", "$font") {
                    SmallButton("−", enabled = font > 7) { font--; Settings.setTerminalFontSp(context, font) }
                    Spacer(Modifier.width(OwlexSpace.xs))
                    SmallButton("+", enabled = font < 30) { font++; Settings.setTerminalFontSp(context, font) }
                }
                RowDivider()
                var folder by remember { mutableStateOf(Settings.terminalFolder(context)) }
                Column(Modifier.padding(OwlexSpace.md)) {
                    Text("Start folder", style = OwlexType.Row, color = OwlexColors.TextPrimary)
                    Spacer(Modifier.height(OwlexSpace.xs))
                    TextFieldBox(folder, { folder = it; Settings.setTerminalFolder(context, it) }, "/root")
                }
                RowDivider()
                SettingRow(Iconsax.MagicStar, "Owly may use Ubuntu", "Lets the chat run commands here") {
                    Switch(
                        checked = forModel,
                        onCheckedChange = { forModel = it; Settings.setLinuxForModel(context, it) },
                        colors = SwitchDefaults.colors(checkedTrackColor = OwlexColors.Primary)
                    )
                }
            }
        }

        // ---- Network ----
        item { SectionLabel("Network", Modifier.padding(top = OwlexSpace.md, start = OwlexSpace.xs)) }
        item {
            Card {
                var port by remember { mutableStateOf(Settings.linuxPort(context)?.toString() ?: "") }
                Text("Port for servers", style = OwlexType.Row, color = OwlexColors.TextPrimary)
                Text(
                    "The PORT servers listen on. Empty: its own (${8100 + Math.floorMod(env.key.hashCode(), 800)}). Projects keep their own port.",
                    style = OwlexType.Hint, color = OwlexColors.TextTertiary
                )
                Spacer(Modifier.height(OwlexSpace.xs))
                TextFieldBox(port, { v ->
                    port = v.filter(Char::isDigit).take(5)
                    Settings.setLinuxPort(context, port.toIntOrNull()?.takeIf { it in 1024..65535 })
                }, "Automatic")
            }
        }

        // ---- Danger ----
        item { SectionLabel("Danger zone", Modifier.padding(top = OwlexSpace.md, start = OwlexSpace.xs)) }
        item {
            Card(padding = false) {
                SettingRow(Iconsax.Refresh, "Reinstall Ubuntu", "A fresh Ubuntu: what you installed in it is deleted. Projects keep theirs.", danger = true) {
                    SmallButton("Reinstall", enabled = work == null, danger = true) { confirm = "reinstall" }
                }
                RowDivider()
                SettingRow(Iconsax.Trash, "Delete Linux", "Removes Ubuntu and everything in it", danger = true) {
                    SmallButton("Delete", enabled = work == null, danger = true) { confirm = "delete" }
                }
            }
        }
        item { Spacer(Modifier.height(OwlexSpace.lg)) }
    }

    confirm?.let { what ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            containerColor = OwlexColors.Surface,
            title = { Text(if (what == "reinstall") "Reinstall Ubuntu?" else "Delete Linux?", style = OwlexType.CardTitle, color = OwlexColors.TextPrimary) },
            text = {
                Text(
                    if (what == "reinstall") "Ubuntu is deleted and downloaded again. Everything you installed or saved in it is lost; projects keep their own copies."
                    else "Deletes Ubuntu and everything you installed or saved in it.",
                    style = OwlexType.Body, color = OwlexColors.TextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    if (what == "reinstall") LinuxEnv.reinstall(distro) else LinuxEnv.uninstall(distro)
                }) { Text(if (what == "reinstall") "Reinstall" else "Delete", color = OwlexColors.Error) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel", color = OwlexColors.TextPrimary) } }
        )
    }
}

@Composable
private fun Card(padding: Boolean = true, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(OwlexRadius.CardShape)
            .background(OwlexColors.Surface)
            .border(OwlexSize.Hairline, OwlexColors.Border, OwlexRadius.CardShape)
            .then(if (padding) Modifier.padding(OwlexSpace.lg) else Modifier)
    ) { content() }
}

@Composable
private fun SettingRow(icon: ImageVector, title: String, subtitle: String, danger: Boolean = false, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = OwlexSpace.md, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = if (danger) OwlexColors.Error else OwlexColors.Icon)
        Spacer(Modifier.width(OwlexSpace.sm))
        Column(Modifier.weight(1f)) {
            Text(title, style = OwlexType.Row, color = if (danger) OwlexColors.Error else OwlexColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = OwlexType.Hint, color = OwlexColors.TextTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) {
            Spacer(Modifier.width(OwlexSpace.sm))
            Row(verticalAlignment = Alignment.CenterVertically) { trailing() }
        }
    }
}

@Composable
private fun RowDivider() {
    Box(Modifier.fillMaxWidth().padding(start = OwlexSpace.md + 22.dp + OwlexSpace.sm).height(OwlexSize.Hairline).background(OwlexColors.Divider))
}

@Composable
private fun SmallButton(text: String, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
    Text(
        text,
        Modifier
            .clip(OwlexRadius.PillShape)
            .background(OwlexColors.Fill)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        style = OwlexType.Hint,
        color = when { !enabled -> OwlexColors.TextTertiary; danger -> OwlexColors.Error; else -> OwlexColors.TextPrimary }
    )
}

@Composable
private fun Pill(text: String) {
    Text(
        text,
        Modifier.clip(OwlexRadius.PillShape).background(OwlexColors.Primary).padding(horizontal = OwlexSpace.sm, vertical = OwlexSpace.xxs),
        style = OwlexType.Hint, color = OwlexColors.OnPrimary
    )
}

@Composable
private fun Progress(fraction: Float) {
    Box(Modifier.fillMaxWidth().height(6.dp).clip(OwlexRadius.PillShape).background(OwlexColors.Fill)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().clip(OwlexRadius.PillShape).background(OwlexColors.Primary))
    }
}
