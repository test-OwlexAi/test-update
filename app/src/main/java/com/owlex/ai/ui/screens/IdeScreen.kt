package com.owlex.ai.ui.screens

import android.app.Activity
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.owlex.ai.AppLog
import com.owlex.ai.files.FileKind
import com.owlex.ai.files.FileKinds
import com.owlex.ai.ide.Languages
import com.owlex.ai.ide.RunSession
import com.owlex.ai.linux.LinuxEnv
import com.owlex.ai.ui.markdown.MarkdownView
import com.owlex.ai.ui.theme.Iconsax
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "Code"

/** A row of the explorer's tree. */
private data class Node(val path: String, val name: String, val depth: Int, val folder: Boolean, val kind: FileKind?)

private val skipped = setOf(".git", "node_modules", "__pycache__", ".cache", ".venv", "venv", ".gradle", "build", "dist", "target")

private fun listTree(env: LinuxEnv.Env, root: String, expanded: Set<String>): List<Node> {
    val out = ArrayList<Node>()
    fun walk(dir: String, depth: Int) {
        if (out.size > 4000) return
        val host = runCatching { LinuxEnv.hostFile(env, dir) }.getOrNull() ?: return
        val children = host.listFiles().orEmpty()
            .filter { it.name != ".git" && !it.name.startsWith(".l2s.") && !it.name.startsWith(".proot") }
            .map { f ->
                val path = FileKinds.join(dir, f.name)
                val real = if (LinuxEnv.linkTarget(f) != null) runCatching { LinuxEnv.hostFile(env, path) }.getOrDefault(f) else f
                Node(path, f.name, depth, real.isDirectory, if (real.isDirectory) FileKind.Folder else FileKinds.guess(f.name))
            }
            .sortedWith(compareBy<Node> { !it.folder }.thenBy { it.name.lowercase() })
        children.forEach { n ->
            out += n
            if (n.folder && n.path in expanded) walk(n.path, depth + 1)
        }
    }
    walk(root, 0)
    return out
}

/** Every file under [root], for "Go to file". */
private fun allFiles(env: LinuxEnv.Env, root: String): List<String> {
    val out = ArrayList<String>()
    fun walk(dir: String, depth: Int) {
        if (out.size > 5000 || depth > 10) return
        val host = runCatching { LinuxEnv.hostFile(env, dir) }.getOrNull() ?: return
        host.listFiles().orEmpty().sortedBy { it.name }.forEach { f ->
            if (f.name in skipped || f.name.startsWith(".l2s.")) return@forEach
            val path = FileKinds.join(dir, f.name)
            if (LinuxEnv.linkTarget(f) == null && f.isDirectory) walk(path, depth + 1) else if (f.isFile) out += path
        }
    }
    walk(root, 0)
    return out
}

private enum class Panel { None, Output, Preview }

private val LIVE_HEREDOC = Regex("""(?:^|\n)\s*(?:cat|tee)\s*(>>?)?\s*([^\s<>|;&]+)\s*<<-?\s*['"]?(\w+)['"]?[ \t]*\n""")

/**
 * While Owly's reply is still coming: the file its last ```run block is writing with a
 * heredoc, and what it has written so far. Null when it is not writing a file.
 */
internal fun liveWriteOf(reply: String): Pair<String, String>? {
    val start = reply.lastIndexOf("```run")
    if (start < 0) return null
    var block = reply.substring(start + 6).removePrefix("\n")
    val fence = block.indexOf("\n```")
    if (fence >= 0) block = block.substring(0, fence)
    val m = LIVE_HEREDOC.findAll(block).lastOrNull() ?: return null
    var body = block.substring(m.range.last + 1)
    val end = Regex("(^|\n)" + Regex.escape(m.groupValues[3]) + "\\s*(\n|$)").find(body)
    if (end != null) body = body.substring(0, end.range.first)
    return m.groupValues[2] to body
}

/**
 * Code: an editor in the style of a desktop code editor, dark. Files of one Linux (a
 * project's own, or the Linux in use) in a tree on the left, open files as tabs, the path
 * above the text, line numbers, colours, suggestions while typing, find and replace, a
 * key bar over the keyboard, a status bar, and Run, which runs the file in the Linux and
 * shows its output (or draws a page or Markdown).
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun IdeScreen(envKey: String?, onBack: () -> Unit, onOpenTerminal: (LinuxEnv.Env) -> Unit, startFile: String? = null) {
    val env = envFor(envKey)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Light icons on the dark bars.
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

    var root by rememberSaveable(env?.key) { mutableStateOf("/root") }
    val docs = remember(env?.key) { mutableStateListOf<Doc>() }
    var active by remember(env?.key) { mutableIntStateOf(0) }
    val doc = docs.getOrNull(active)
    var explorer by remember { mutableStateOf(false) }
    val expanded = remember(env?.key) { mutableStateListOf<String>() }
    var tree by remember { mutableStateOf<List<Node>>(emptyList()) }
    var treeTick by remember { mutableIntStateOf(0) }
    var panel by remember { mutableStateOf(Panel.None) }
    val find = remember { FindState() }
    var fontSize by rememberSaveable { mutableStateOf(13f) }
    var wrap by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var quickOpen by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<Triple<String, String, String>?>(null) }   // kind, folder, old name
    var nameDraft by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<Node?>(null) }
    var closing by remember { mutableStateOf<Doc?>(null) }
    var folderDraft by remember { mutableStateOf<String?>(null) }
    val session = remember { RunSession() }
    var panelHeight by rememberSaveable { mutableStateOf(260f) }
    // The file Owly is writing right now, shown live and locked.
    var liveDoc by remember { mutableStateOf<Doc?>(null) }
    var viewingLive by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    DisposableEffect(Unit) { onDispose { session.stop() } }

    LaunchedEffect(env?.key, root, expanded.toList(), treeTick) {
        val e = env ?: return@LaunchedEffect
        tree = withContext(Dispatchers.IO) { runCatching { listTree(e, root, expanded.toSet()) }.getOrDefault(emptyList()) }
    }

    // A file Owly (or the terminal) changed is reloaded, unless it has unsaved changes.
    LaunchedEffect(env?.key) {
        while (true) {
            delay(2000)
            docs.toList().forEach { d ->
                if (d.dirty || d.kind != FileKind.Text) return@forEach
                val changed = withContext(Dispatchers.IO) {
                    val m = d.file.lastModified()
                    if (m != d.loadedAt && d.file.isFile && d.file.length() <= 2_000_000) m to d.file.readText() else null
                }
                if (changed != null && !d.dirty) {
                    val (m, text) = changed
                    d.loadedAt = m
                    if (text != d.value.text) {
                        d.value = TextFieldValue(text, TextRange(d.value.selection.end.coerceAtMost(text.length)))
                        d.saved = text
                        AppLog.i(TAG, "Reloaded ${d.path}: changed outside the editor")
                    }
                }
            }
        }
    }

    val branch by androidx.compose.runtime.produceState<String?>(null, env?.key, root) {
        val e = env ?: return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                LinuxEnv.hostFile(e, "$root/.git/HEAD").takeIf { it.isFile }?.readText()?.trim()
                    ?.let { if (it.startsWith("ref:")) it.substringAfterLast('/') else it.take(7) }
            }.getOrNull()
        }
    }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    fun open(path: String) {
        val e = env ?: return
        val existing = docs.indexOfFirst { it.path == path }
        if (existing >= 0) { active = existing; explorer = false; quickOpen = false; return }
        scope.launch {
            val opened = withContext(Dispatchers.IO) {
                runCatching {
                    val f = LinuxEnv.hostFile(e, path)
                    val kind = FileKinds.of(f)
                    when {
                        kind.isText || kind == FileKind.Text -> {
                            if (f.length() > 2_000_000) error("Too large to edit here (${FileKinds.sizeText(f.length())}); open it in Files")
                            Doc(path, f, f.readText().replace("\r\n", "\n"), FileKind.Text)
                        }
                        else -> Doc(path, f, "", kind)
                    }
                }
            }
            opened.onSuccess {
                docs += it
                active = docs.lastIndex
                explorer = false
                quickOpen = false
                AppLog.i(TAG, "Opened ${it.path}")
            }.onFailure { toast(it.message ?: "Could not open it") }
        }
    }

    fun save(d: Doc, quiet: Boolean = false) {
        if (d.kind != FileKind.Text) return
        val text = d.value.text
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { d.file.writeText(text) }.isSuccess }
            if (ok) {
                d.saved = text
                d.loadedAt = d.file.lastModified()
                AppLog.i(TAG, "Saved ${d.path}")
                if (!quiet) toast("Saved")
            } else toast("Could not save ${d.name}")
        }
    }

    fun saveAll() = docs.filter { it.dirty }.forEach { save(it, quiet = true) }

    fun close(d: Doc) {
        val i = docs.indexOf(d)
        if (i < 0) return
        docs.removeAt(i)
        if (active >= docs.size) active = (docs.size - 1).coerceAtLeast(0) else if (i < active) active--
    }

    fun runFile() {
        val d = doc
        if (d == null) { toast("Open a file to run it"); return }
        val e = env ?: return
        if (d.dirty) save(d, quiet = true)
        val lang = d.language
        if (lang.preview) { panel = Panel.Preview; return }
        val command = Languages.runCommand(lang, d.path)
        panel = Panel.Output
        if (command == null) { toast("No run command for ${lang.name}: type one in the panel"); return }
        scope.launch {
            delay(150)  // the save lands first
            session.start(e, command, "${lang.name} · ${d.name}")
        }
    }

    fun runLine(line: String) {
        val e = env ?: return
        if (session.running) { session.send(line); return }
        val dir = doc?.path?.let(FileKinds::parentOf) ?: root
        session.start(e, "cd ${Languages.quote(dir)} && $line", line)
    }

    fun up() {
        when {
            quickOpen -> quickOpen = false
            explorer -> explorer = false
            find.open -> find.open = false
            doc != null && doc.suggestions.isNotEmpty() -> doc.suggestions = emptyList()
            panel != Panel.None -> panel = Panel.None
            else -> {
                val dirty = docs.count { it.dirty }
                if (dirty > 0) { saveAll(); toast(if (dirty == 1) "Saved 1 file" else "Saved $dirty files") }
                onBack()
            }
        }
    }
    BackHandler(onBack = ::up)

    // A file asked for (from Files) opens once the Linux is there.
    LaunchedEffect(env?.key, startFile) {
        if (env != null && startFile != null) open(startFile)
    }

    // Owly's chat in this project: while its reply writes a file, that file shows here.
    val projects by com.owlex.ai.projects.Projects.list.collectAsState()
    // Opened on a project: that project's chat. Otherwise any project's, so a file Owly writes
    // shows here however Code was opened.
    val watched = remember(env?.key, projects) {
        val own = env?.key?.takeIf { it.startsWith("project-") }?.let { k -> projects.filter { "project-${it.id}" == k } }
        (own ?: projects).mapNotNull { p -> com.owlex.ai.projects.Projects.envOf(p)?.let { it to com.owlex.ai.projects.Projects.chatOf(p) } }
    }
    val writing by remember(watched) {
        androidx.compose.runtime.derivedStateOf {
            watched.firstNotNullOfOrNull { (where, chat) ->
                chat.messages.lastOrNull()?.takeIf { !it.fromUser && it.streaming }?.let { liveWriteOf(it.text) }?.let { where to it }
            }
        }
    }
    // A file Owly changed with its file tools: it opens here (or reloads) with the new lines marked.
    val fileChange by com.owlex.ai.llm.FileActivity.last.collectAsState()
    LaunchedEffect(fileChange) {
        val c = fileChange ?: return@LaunchedEffect
        if (System.currentTimeMillis() - c.at > 60_000) return@LaunchedEffect
        val watchedHere = env?.key == c.envKey || watched.any { it.first.key == c.envKey }
        if (env?.key != c.envKey || !watchedHere) return@LaunchedEffect
        treeTick++
        val i = docs.indexOfFirst { it.path == c.path }
        if (i >= 0) {
            val d = docs[i]
            if (!d.dirty) {
                val text = withContext(Dispatchers.IO) { runCatching { d.file.readText().replace("\r\n", "\n") }.getOrNull() }
                if (text != null) { d.value = TextFieldValue(text); d.saved = text; d.loadedAt = d.file.lastModified() }
            }
            active = i
        } else {
            if (withContext(Dispatchers.IO) { LinuxEnv.hostFile(env!!, c.path).isFile }) open(c.path)
            var tries = 0
            while (docs.none { it.path == c.path } && tries++ < 20) delay(100)
        }
        docs.firstOrNull { it.path == c.path }?.let { d ->
            explorer = false
            d.changed = c.addedLines
            AppLog.i(TAG, "Owly changed ${c.path}: ${c.addedLines.size} new lines marked")
            delay(10_000)
            d.changed = emptySet()
        }
    }
    var liveEnvKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(writing) {
        val pair = writing
        if (pair != null) {
            val e = pair.first
            liveEnvKey = e.key
            val (relative, content) = pair.second
            val path = if (relative.startsWith("/")) relative else FileKinds.join(LinuxEnv.modelCwd(e.key), relative.removePrefix("./"))
            var d = liveDoc
            if (d == null || d.path != path) {
                d = Doc(path, runCatching { LinuxEnv.hostFile(e, path) }.getOrElse { File(path) }, "")
                liveDoc = d
                viewingLive = true
                explorer = false
                AppLog.i(TAG, "Showing Owly writing $path")
            }
            val shown = "$content▌"
            d.value = TextFieldValue(shown, TextRange(shown.length))
        } else liveDoc?.let { d ->
            // Done: the real file opens once the command has written it.
            liveDoc = null
            val wasViewing = viewingLive
            viewingLive = false
            delay(1500)
            treeTick++
            if (wasViewing && liveEnvKey == env?.key) {
                val i = docs.indexOfFirst { it.path == d.path }
                if (i >= 0) active = i else if (withContext(Dispatchers.IO) { d.file.isFile }) open(d.path)
            }
        }
    }

    // ---- Dialogs ----
    naming?.let { (what, folder, old) ->
        DarkDialog(
            title = when (what) { "file" -> "New file"; "folder" -> "New folder"; else -> "Rename" },
            confirm = if (what == "rename") "Rename" else "Create",
            onDismiss = { naming = null },
            onConfirm = {
                val e = env ?: return@DarkDialog
                val name = nameDraft.trim()
                if (!FileKinds.isValidName(name)) return@DarkDialog
                naming = null
                scope.launch {
                    val error = withContext(Dispatchers.IO) {
                        runCatching {
                            val parent = LinuxEnv.hostFile(e, folder)
                            val dest = File(parent, name)
                            if (dest.exists() && !(what == "rename" && old == name)) error("“$name” is already there")
                            when (what) {
                                "file" -> { parent.mkdirs(); if (!dest.createNewFile()) error("Could not create it") }
                                "folder" -> if (!dest.mkdirs()) error("Could not create it")
                                else -> if (!File(parent, old).renameTo(dest)) error("Could not rename it")
                            }
                        }.exceptionOrNull()?.message
                    }
                    if (error != null) toast(error) else {
                        val path = FileKinds.join(folder, name)
                        if (folder != root && folder !in expanded) expanded += folder
                        treeTick++
                        when (what) {
                            "file" -> open(path)
                            "rename" -> {
                                val i = docs.indexOfFirst { it.path == FileKinds.join(folder, old) }
                                if (i >= 0) { docs.removeAt(i); if (active >= docs.size) active = (docs.size - 1).coerceAtLeast(0); open(path) }
                            }
                        }
                    }
                }
            }
        ) {
            DarkField(nameDraft, { nameDraft = it }, if (what == "folder") "folder name" else "name.py", autoFocus = true)
        }
    }
    deleting?.let { n ->
        DarkDialog(
            title = "Delete “${n.name}”?",
            confirm = "Delete",
            danger = true,
            onDismiss = { deleting = null },
            onConfirm = {
                val e = env
                deleting = null
                if (e != null) scope.launch {
                    withContext(Dispatchers.IO) { runCatching { LinuxEnv.deleteTree(LinuxEnv.hostFile(e, n.path, followLast = false)) } }
                    AppLog.i(TAG, "Deleted ${n.path}")
                    docs.filter { it.path == n.path || it.path.startsWith(n.path + "/") }.forEach(::close)
                    treeTick++
                }
            }
        ) {
            Text(if (n.folder) "The folder and everything in it are deleted for good." else "The file is deleted for good.", color = Ide.TextDim, fontSize = 14.sp)
        }
    }
    closing?.let { d ->
        DarkDialog(
            title = "Save changes to ${d.name}?",
            confirm = "Save",
            onDismiss = { closing = null },
            onConfirm = { save(d, quiet = true); close(d); closing = null }
        ) {
            Text("Your changes are lost if you don't save them.", color = Ide.TextDim, fontSize = 14.sp)
            Spacer(Modifier.height(12.dp))
            Text(
                "Don't save",
                Modifier.clip(RoundedCornerShape(4.dp)).clickable { close(d); closing = null }.padding(vertical = 6.dp),
                color = Color(0xFFF48771), fontSize = 14.sp
            )
        }
    }
    folderDraft?.let { draft ->
        DarkDialog(
            title = "Open folder",
            confirm = "Open",
            onDismiss = { folderDraft = null },
            onConfirm = {
                val e = env ?: return@DarkDialog
                val path = "/" + draft.trim().trim('/')
                folderDraft = null
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { runCatching { LinuxEnv.hostFile(e, path).isDirectory }.getOrDefault(false) }
                    if (ok) { root = path; expanded.clear(); explorer = true; AppLog.i(TAG, "Opened folder $path") } else toast("No folder at $path")
                }
            }
        ) {
            DarkField(draft, { folderDraft = it }, "/root/my-app", autoFocus = true)
        }
    }

    val imeVisible = WindowInsets.isImeVisible
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Ide.TitleBar)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            val maxPanel = (maxHeight.value - 170f).coerceAtLeast(120f)
            Column(Modifier.fillMaxSize()) {
                // ---- Title bar ----
                Row(
                    Modifier.fillMaxWidth().height(48.dp).background(Ide.TitleBar).padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IdeIcon(Iconsax.ArrowLeft, "Back") { up() }
                    IdeIcon(Iconsax.Hierarchy, "Explorer") { explorer = !explorer }
                    Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                        Text((if (viewingLive) liveDoc?.name else null) ?: doc?.name ?: "Code", color = Ide.TextBright, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(env?.label, root.substringAfterLast('/').ifEmpty { "/" }).joinToString(" · "),
                            color = Ide.TextMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    IdeIcon(Iconsax.Search, "Go to file") { quickOpen = true }
                    if (session.running) IdeIcon(Iconsax.StopBold, "Stop", tint = Color(0xFFF48771)) { session.stop() }
                    else IdeIcon(Iconsax.Play, "Run", tint = Ide.Green) { runFile() }
                    Box {
                        IdeIcon(null, "More", label = "⋮") { menu = true }
                        DarkMenu(menu, { menu = false }, listOfNotNull(
                            "New file" to { nameDraft = ""; naming = Triple("file", root, "") },
                            "New folder" to { nameDraft = ""; naming = Triple("folder", root, "") },
                            "Go to file…" to { quickOpen = true },
                            "Open folder…" to { folderDraft = root },
                            doc?.takeIf { it.kind == FileKind.Text }?.let { "Find" to { find.open = true; find.replacing = false } },
                            doc?.takeIf { it.kind == FileKind.Text }?.let { "Replace" to { find.open = true; find.replacing = true } },
                            doc?.takeIf { it.dirty }?.let { d -> "Save" to { save(d) } },
                            if (docs.any { it.dirty }) "Save all" to { saveAll(); toast("Saved") } else null,
                            (if (wrap) "Word wrap: on" else "Word wrap: off") to { wrap = !wrap },
                            "Zoom in" to { fontSize = (fontSize + 1).coerceAtMost(24f) },
                            "Zoom out" to { fontSize = (fontSize - 1).coerceAtLeast(9f) },
                            (if (panel == Panel.None) "Show panel" else "Hide panel") to { panel = if (panel == Panel.None) Panel.Output else Panel.None },
                            env?.let { e -> "Open terminal" to { saveAll(); onOpenTerminal(e) } },
                            if (docs.isNotEmpty()) "Close all" to { if (docs.none { it.dirty }) docs.clear() else { saveAll(); docs.clear() }; active = 0 } else null
                        ))
                    }
                }

                // ---- Tabs ----
                if (docs.isNotEmpty() || liveDoc != null) {
                    LazyRow(Modifier.fillMaxWidth().height(36.dp).background(Ide.TabBorder)) {
                        liveDoc?.let { live ->
                            item(key = "live") {
                                Row(
                                    Modifier
                                        .fillMaxHeight()
                                        .background(if (viewingLive) Ide.Editor else Ide.TabInactive)
                                        .drawBehind {
                                            if (viewingLive) drawRect(Ide.Green, Offset.Zero, androidx.compose.ui.geometry.Size(size.width, 1.5.dp.toPx()))
                                        }
                                        .clickable { viewingLive = true }
                                        .padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Iconsax.Lock, null, Modifier.size(13.dp), tint = Ide.Green)
                                    Spacer(Modifier.width(6.dp))
                                    Text(live.name, color = if (viewingLive) Ide.TextBright else Ide.TextMuted, fontSize = 13.sp, maxLines = 1)
                                    Spacer(Modifier.width(6.dp))
                                    BlinkingDot(Modifier.size(7.dp))
                                }
                            }
                        }
                        itemsIndexed(docs, key = { _, d -> d.path }) { i, d ->
                            val selected = i == active && !viewingLive
                            Row(
                                Modifier
                                    .fillMaxHeight()
                                    .background(if (selected) Ide.Editor else Ide.TabInactive)
                                    .drawBehind {
                                        if (selected) drawRect(Ide.AccentBright, Offset.Zero, androidx.compose.ui.geometry.Size(size.width, 1.5.dp.toPx()))
                                        drawRect(Ide.TabBorder, Offset(size.width - 1.dp.toPx(), 0f), androidx.compose.ui.geometry.Size(1.dp.toPx(), size.height))
                                    }
                                    .clickable { active = i; viewingLive = false }
                                    .padding(start = 10.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val kind = if (d.kind == FileKind.Text) FileKinds.guess(d.name) ?: FileKind.Text else d.kind
                                Icon(iconOf(kind), null, Modifier.size(14.dp), tint = tintOf(kind))
                                Spacer(Modifier.width(6.dp))
                                Text(d.name, color = if (selected) Ide.TextBright else Ide.TextMuted, fontSize = 13.sp, maxLines = 1)
                                Box(
                                    Modifier.size(28.dp).clip(RoundedCornerShape(4.dp)).clickable { if (d.dirty) closing = d else close(d) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (d.dirty) Box(Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(if (selected) Ide.TextBright else Ide.TextMuted))
                                    else Text("×", color = if (selected) Ide.TextDim else Ide.TextMuted, fontSize = 17.sp)
                                }
                            }
                        }
                    }
                    // Breadcrumbs: where the file is.
                    (if (viewingLive) liveDoc else doc)?.let { d ->
                        val parts = d.path.removePrefix(root).trim('/').split('/').filter { it.isNotEmpty() }
                        Row(
                            Modifier.fillMaxWidth().background(Ide.Editor).horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            parts.forEachIndexed { i, p ->
                                if (i > 0) Text("  ›  ", color = Ide.TextMuted, fontSize = 12.sp)
                                Text(p, color = if (i == parts.lastIndex) Ide.TextDim else Ide.TextMuted, fontSize = 12.sp, maxLines = 1)
                            }
                        }
                    }
                }

                // ---- Editor ----
                Box(Modifier.weight(1f).fillMaxWidth().background(Ide.Editor)) {
                    val live = liveDoc
                    when {
                        viewingLive && live != null -> Column(Modifier.fillMaxSize()) {
                            Row(
                                Modifier.fillMaxWidth().background(Ide.SideBar).padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Iconsax.Lock, null, Modifier.size(14.dp), tint = Ide.TextDim)
                                Spacer(Modifier.width(8.dp))
                                Text("Owly is writing this file · read-only", color = Ide.TextDim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                BlinkingDot(Modifier.size(8.dp))
                            }
                            key(live.path) { CodeEditor(live, fontSize, wrap, find, focus, Modifier.fillMaxSize(), readOnly = true) }
                        }
                        env == null -> Welcome(null, {}, {}, {})
                        doc == null -> Welcome(
                            env.label,
                            onNewFile = { nameDraft = ""; naming = Triple("file", root, "") },
                            onGoTo = { quickOpen = true },
                            onExplorer = { explorer = true }
                        )
                        doc.kind != FileKind.Text -> FileReader(
                            file = doc.file, kind = doc.kind, readAs = ReadAs.Own, raw = false, guestPath = doc.path,
                            guestFile = { p -> runCatching { LinuxEnv.hostFile(env, p) }.getOrNull() },
                            onExtract = { toast("Open it in Files to extract it") },
                            onOpenElsewhere = {}
                        )
                        else -> key(doc.path) { CodeEditor(doc, fontSize, wrap, find, focus, Modifier.fillMaxSize()) }
                    }
                    if (find.open && doc != null && doc.kind == FileKind.Text) {
                        FindWidget(doc, find, Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 8.dp))
                    }
                }

                // ---- Panel ----
                if (panel != Panel.None && doc?.let { panel == Panel.Preview && !it.language.preview } != true) {
                    OutputPanel(
                        panel = panel,
                        doc = doc,
                        session = session,
                        env = env,
                        onPanel = { panel = it },
                        onRunLine = ::runLine,
                        onDrag = { dy -> panelHeight = (panelHeight - dy).coerceIn(90f, maxPanel) },
                        onToggle = { panelHeight = if (panelHeight < maxPanel - 40f) maxPanel else 260f.coerceAtMost(maxPanel) },
                        modifier = Modifier.fillMaxWidth().height(panelHeight.coerceIn(90f, maxPanel).dp)
                    )
                } else if (panel == Panel.Preview) {
                    LaunchedEffect(Unit) { panel = Panel.Output }
                }

                // ---- Key bar (typing) or status bar ----
                if (imeVisible && !viewingLive && doc != null && doc.kind == FileKind.Text) {
                    KeyBar(doc, onSave = { save(doc) }, onFind = { find.open = !find.open })
                } else {
                    StatusBar(if (viewingLive) liveDoc else doc, branch, session.running)
                }
            }
            }

            // ---- Explorer ----
            AnimatedVisibility(explorer, enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.fillMaxSize().background(Color(0x66000000)).clickable(remember { MutableInteractionSource() }, null) { explorer = false })
            }
            AnimatedVisibility(explorer, enter = slideInHorizontally { -it }, exit = slideOutHorizontally { -it }) {
                Explorer(
                    root = root,
                    tree = tree,
                    expanded = expanded,
                    activePath = doc?.path,
                    onOpen = { n ->
                        if (n.folder) { if (n.path in expanded) expanded.removeAll { it == n.path || it.startsWith(n.path + "/") } else expanded += n.path }
                        else open(n.path)
                    },
                    onNewFile = { folder -> nameDraft = ""; naming = Triple("file", folder, "") },
                    onNewFolder = { folder -> nameDraft = ""; naming = Triple("folder", folder, "") },
                    onRename = { n -> nameDraft = n.name; naming = Triple("rename", FileKinds.parentOf(n.path), n.name) },
                    onDelete = { deleting = it },
                    onRefresh = { treeTick++ },
                    onCollapse = { expanded.clear() },
                    modifier = Modifier.fillMaxHeight().width(300.dp)
                )
            }

            if (quickOpen && env != null) QuickOpen(env, root, onOpen = { open(it) }, onDismiss = { quickOpen = false })
        }
    }
}

@Composable
private fun key(k: Any, content: @Composable () -> Unit) = androidx.compose.runtime.key(k) { content() }

@Composable
private fun IdeIcon(icon: ImageVector?, description: String, tint: Color = Ide.TextDim, label: String? = null, onClick: () -> Unit) {
    Box(
        Modifier.size(42.dp).clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (icon != null) Icon(icon, description, Modifier.size(20.dp), tint = tint)
        else Text(label ?: "", color = tint, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun DarkMenu(expanded: Boolean, onDismiss: () -> Unit, entries: List<Pair<String, () -> Unit>>) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = Ide.Widget,
        shape = RoundedCornerShape(6.dp),
        modifier = Modifier.border(1.dp, Ide.WidgetBorder, RoundedCornerShape(6.dp))
    ) {
        entries.forEach { (label, action) ->
            DropdownMenuItem(
                text = { Text(label, color = Ide.TextDim, fontSize = 14.sp) },
                onClick = { onDismiss(); action() },
                modifier = Modifier.height(38.dp)
            )
        }
    }
}

@Composable
private fun DarkDialog(
    title: String,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    danger: Boolean = false,
    content: @Composable () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Ide.Widget,
        shape = RoundedCornerShape(8.dp),
        title = { Text(title, color = Ide.TextBright, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
        text = { Column { content() } },
        confirmButton = {
            Box(
                Modifier.clip(RoundedCornerShape(4.dp)).background(if (danger) Color(0xFFC72E2E) else Ide.AccentBright)
                    .clickable(onClick = onConfirm).padding(horizontal = 14.dp, vertical = 7.dp)
            ) { Text(confirm, color = Color.White, fontSize = 14.sp) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Ide.TextDim, fontSize = 14.sp) } }
    )
}

@Composable
private fun DarkField(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, autoFocus: Boolean = false, onDone: (() -> Unit)? = null) {
    val focus = remember { FocusRequester() }
    if (autoFocus) LaunchedEffect(Unit) { delay(150); runCatching { focus.requestFocus() } }
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(3.dp))
            .background(Ide.Input)
            .border(1.dp, Ide.AccentBright.copy(alpha = 0.6f), RoundedCornerShape(3.dp))
            .padding(horizontal = 8.dp, vertical = 7.dp)
    ) {
        if (value.isEmpty()) Text(placeholder, color = Ide.TextMuted, fontSize = 13.sp)
        BasicTextField(
            value, onChange,
            singleLine = true,
            textStyle = TextStyle(color = Ide.TextBright, fontSize = 13.sp, fontFamily = Ide.Mono),
            cursorBrush = SolidColor(Ide.TextBright),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = if (onDone != null) ImeAction.Go else ImeAction.Default),
            keyboardActions = KeyboardActions(onGo = { onDone?.invoke() }),
            modifier = Modifier.fillMaxWidth().focusRequester(focus)
        )
    }
}

@Composable
private fun Welcome(label: String?, onNewFile: () -> Unit, onGoTo: () -> Unit, onExplorer: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Spacer(Modifier.height(24.dp))
        Text("Code", color = Ide.TextBright, fontSize = 34.sp, fontWeight = FontWeight.Light)
        Text(label?.let { "Editing in $it" } ?: "No Linux yet: install one, or open a project.", color = Ide.TextMuted, fontSize = 15.sp)
        if (label == null) return@Column
        Spacer(Modifier.height(24.dp))
        Text("Start", color = Ide.TextDim, fontSize = 17.sp)
        Spacer(Modifier.height(4.dp))
        WelcomeLink(Iconsax.NoteAdd, "New file…", onNewFile)
        WelcomeLink(Iconsax.Search, "Go to file…", onGoTo)
        WelcomeLink(Iconsax.Hierarchy, "Explorer", onExplorer)
        Spacer(Modifier.height(24.dp))
        Text("Tips", color = Ide.TextDim, fontSize = 17.sp)
        listOf(
            "▶ runs the open file in the Linux; its output shows in the panel.",
            "Suggestions appear while you type; ⇥ on the key bar takes the first.",
            "Brackets and quotes close by themselves; Enter keeps the indent.",
            "Files Owly changes reload here by themselves."
        ).forEach { Text(it, color = Ide.TextMuted, fontSize = 13.sp) }
    }
}

@Composable
private fun WelcomeLink(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(4.dp)).clickable(onClick = onClick).padding(vertical = 6.dp, horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(18.dp), tint = Color(0xFF3794FF))
        Spacer(Modifier.width(10.dp))
        Text(label, color = Color(0xFF3794FF), fontSize = 15.sp)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Explorer(
    root: String,
    tree: List<Node>,
    expanded: List<String>,
    activePath: String?,
    onOpen: (Node) -> Unit,
    onNewFile: (String) -> Unit,
    onNewFolder: (String) -> Unit,
    onRename: (Node) -> Unit,
    onDelete: (Node) -> Unit,
    onRefresh: () -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier
) {
    Column(modifier.background(Ide.SideBar)) {
        Row(Modifier.fillMaxWidth().height(40.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("EXPLORER", color = Ide.TextDim, fontSize = 11.sp, letterSpacing = 0.8.sp, modifier = Modifier.weight(1f))
            IdeIcon(Iconsax.NoteAdd, "New file") { onNewFile(root) }
            IdeIcon(Iconsax.FolderAdd, "New folder") { onNewFolder(root) }
            IdeIcon(Iconsax.Refresh, "Refresh", onClick = onRefresh)
            IdeIcon(null, "Collapse", label = "⊟", onClick = onCollapse)
        }
        Text(
            "⌄  " + (root.substringAfterLast('/').ifEmpty { "/" }).uppercase(),
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            color = Ide.TextBright, fontSize = 11.sp, fontWeight = FontWeight.Bold
        )
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
            items(tree, key = { it.path }) { n ->
                var menu by remember { mutableStateOf(false) }
                Box {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(30.dp)
                            .background(if (n.path == activePath) Ide.ListActive else Color.Transparent)
                            .combinedClickable(onClick = { onOpen(n) }, onLongClick = { menu = true })
                            .padding(start = (10 + n.depth * 14).dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.width(14.dp), contentAlignment = Alignment.Center) {
                            if (n.folder) Text(if (n.path in expanded) "⌄" else "›", color = Ide.TextDim, fontSize = 14.sp)
                        }
                        Spacer(Modifier.width(4.dp))
                        val kind = n.kind ?: FileKind.Text
                        Icon(iconOf(kind), null, Modifier.size(16.dp), tint = tintOf(kind))
                        Spacer(Modifier.width(6.dp))
                        Text(n.name, color = Ide.TextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    DarkMenu(menu, { menu = false }, listOfNotNull(
                        if (n.folder) "New file here" to { onNewFile(n.path) } else null,
                        if (n.folder) "New folder here" to { onNewFolder(n.path) } else null,
                        "Rename" to { onRename(n) },
                        "Delete" to { onDelete(n) }
                    ))
                }
            }
        }
    }
}

@Composable
private fun QuickOpen(env: LinuxEnv.Env, root: String, onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val files by androidx.compose.runtime.produceState<List<String>?>(null, env.key, root) {
        value = withContext(Dispatchers.IO) { runCatching { allFiles(env, root) }.getOrDefault(emptyList()) }
    }
    Box(Modifier.fillMaxSize().background(Color(0x55000000)).clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss)) {
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = 56.dp, start = 10.dp, end = 10.dp)
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(Ide.Widget)
                .border(1.dp, Ide.WidgetBorder, RoundedCornerShape(6.dp))
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(6.dp)
        ) {
            val shown = remember(files, query) {
                val all = files.orEmpty()
                val q = query.trim()
                if (q.isEmpty()) all.take(60)
                else all.filter { it.substringAfterLast('/').contains(q, true) || it.contains(q, true) }
                    .sortedBy { if (it.substringAfterLast('/').startsWith(q, true)) 0 else 1 }.take(60)
            }
            DarkField(query, { query = it }, "Search files by name", autoFocus = true, onDone = { shown.firstOrNull()?.let(onOpen) })
            Spacer(Modifier.height(4.dp))
            if (files == null) Text("Looking…", color = Ide.TextMuted, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                items(shown) { p ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(p) }.padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val kind = FileKinds.guess(p.substringAfterLast('/')) ?: FileKind.Text
                        Icon(iconOf(kind), null, Modifier.size(16.dp), tint = tintOf(kind))
                        Spacer(Modifier.width(8.dp))
                        Text(p.substringAfterLast('/'), color = Ide.TextBright, fontSize = 13.sp, maxLines = 1)
                        Spacer(Modifier.width(8.dp))
                        Text(FileKinds.parentOf(p).removePrefix(root).trimStart('/'), color = Ide.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun FindWidget(doc: Doc, find: FindState, modifier: Modifier) {
    val count = remember(doc.value.text, find.query, find.matchCase, find.regex) { find.matches(doc.value.text).size }
    LaunchedEffect(find.query, find.matchCase, find.regex) {
        if (find.query.isEmpty()) return@LaunchedEffect
        // The first match after the cursor.
        val all = find.matches(doc.value.text)
        val at = all.indexOfFirst { it.first >= minOf(doc.value.selection.start, doc.value.selection.end) }.let { if (it < 0) 0 else it }
        if (all.isNotEmpty()) doc.selectMatch(find, at)
    }
    Column(
        modifier
            .widthIn(max = 360.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(Ide.Widget)
            .border(1.dp, Ide.WidgetBorder, RoundedCornerShape(4.dp))
            .padding(4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SmallKey(if (find.replacing) "⌄" else "›") { find.replacing = !find.replacing }
            DarkField(find.query, { find.query = it; find.index = 0 }, "Find", Modifier.weight(1f), autoFocus = true, onDone = { doc.selectMatch(find, find.index + 1) })
            SmallKey("Aa", on = find.matchCase) { find.matchCase = !find.matchCase }
            SmallKey(".*", on = find.regex) { find.regex = !find.regex }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(30.dp))
            Text(
                if (find.query.isEmpty()) "No results" else if (count == 0) "No results" else "${find.index + 1} of $count",
                color = if (find.query.isNotEmpty() && count == 0) Color(0xFFF48771) else Ide.TextMuted,
                fontSize = 12.sp, modifier = Modifier.weight(1f)
            )
            SmallKey("↑") { doc.selectMatch(find, find.index - 1) }
            SmallKey("↓") { doc.selectMatch(find, find.index + 1) }
            SmallKey("×") { find.open = false }
        }
        if (find.replacing) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(30.dp))
                DarkField(find.replacement, { find.replacement = it }, "Replace", Modifier.weight(1f))
                SmallKey("⇄") { doc.replaceCurrent(find) }
                SmallKey("⇶") { doc.replaceAll(find) }
            }
        }
    }
}

@Composable
private fun SmallKey(label: String, on: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier
            .size(30.dp)
            .padding(2.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(if (on) Ide.AccentBright.copy(alpha = 0.45f) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Text(label, color = Ide.TextDim, fontSize = 13.sp, fontFamily = Ide.Mono) }
}

@Composable
private fun OutputPanel(
    panel: Panel,
    doc: Doc?,
    session: RunSession,
    env: LinuxEnv.Env?,
    onPanel: (Panel) -> Unit,
    onRunLine: (String) -> Unit,
    onDrag: (Float) -> Unit,
    onToggle: () -> Unit,
    modifier: Modifier
) {
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    Column(modifier.background(Ide.Editor)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ide.Border))
        // Drag the header up or down to resize the panel; double tap to make it tall or small.
        Box(
            Modifier.fillMaxWidth().height(14.dp)
                .pointerInput(Unit) { detectVerticalDragGestures { _, dy -> onDrag(dy / density) } }
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onToggle() }) },
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Ide.WidgetBorder))
        }
        Row(
            Modifier.fillMaxWidth().height(30.dp)
                .pointerInput(Unit) { detectVerticalDragGestures { _, dy -> onDrag(dy / density) } }
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onToggle() }) }
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PanelTab("OUTPUT", panel == Panel.Output) { onPanel(Panel.Output) }
            if (doc?.language?.preview == true) PanelTab("PREVIEW", panel == Panel.Preview) { onPanel(Panel.Preview) }
            Spacer(Modifier.weight(1f))
            if (panel == Panel.Output) SmallKey("⌫") { session.clear() }
            if (session.running) SmallKey("■") { session.stop() }
            SmallKey("×") { onPanel(Panel.None) }
        }
        when (panel) {
            Panel.Preview -> if (doc != null && env != null) {
                if (doc.language.id == "markdown") {
                    Box(Modifier.fillMaxSize().background(Color.White).verticalScroll(rememberScrollState()).padding(12.dp)) {
                        MarkdownView(doc.value.text, color = Color(0xFF1F1F1F))
                    }
                } else {
                    key(doc.saved) { PageReader(doc.path) { p -> runCatching { LinuxEnv.hostFile(env, p) }.getOrNull() } }
                }
            }
            else -> {
                val scroll = rememberScrollState()
                LaunchedEffect(session.output.length) { scroll.scrollTo(scroll.maxValue) }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    SelectionContainer {
                        Text(
                            session.output.ifEmpty { "Run a file with ▶, or type a command below." },
                            Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 12.dp, vertical = 6.dp),
                            color = if (session.output.isEmpty()) Ide.TextMuted else Ide.Text,
                            fontSize = 12.sp, fontFamily = Ide.Mono, lineHeight = 17.sp
                        )
                    }
                }
                var line by remember { mutableStateOf("") }
                Row(
                    Modifier.fillMaxWidth().background(Ide.SideBar).padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (session.running) "›" else "$", color = Ide.Green, fontSize = 14.sp, fontFamily = Ide.Mono)
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.weight(1f)) {
                        if (line.isEmpty()) Text(if (session.running) "Input for the program" else "Command (runs in the file's folder)", color = Ide.TextMuted, fontSize = 13.sp)
                        BasicTextField(
                            line, { line = it },
                            singleLine = true,
                            textStyle = TextStyle(color = Ide.TextBright, fontSize = 13.sp, fontFamily = Ide.Mono),
                            cursorBrush = SolidColor(Ide.TextBright),
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { if (line.isNotBlank() || session.running) { onRunLine(line); line = "" } }),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick).padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = if (selected) Ide.TextBright else Ide.TextMuted, fontSize = 11.sp, letterSpacing = 0.6.sp, modifier = Modifier.padding(vertical = 6.dp))
        Box(Modifier.width(36.dp).height(1.dp).background(if (selected) Ide.TextBright else Color.Transparent))
    }
}

/** The blue bar at the bottom: branch, running, cursor position, indent, encoding, language. */
@Composable
private fun StatusBar(doc: Doc?, branch: String?, running: Boolean) {
    Row(
        Modifier.fillMaxWidth().height(24.dp).background(Ide.StatusBar).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        val style = TextStyle(color = Color.White, fontSize = 12.sp)
        if (branch != null) Text("⎇ $branch", style = style)
        if (running) Text("▶ Running", style = style)
        if (doc != null && doc.kind == FileKind.Text) {
            val (line, col) = doc.position()
            Text("Ln $line, Col $col", style = style)
            Text("Spaces: ${doc.language.indent}", style = style)
            Text("UTF-8", style = style)
            Text(if (doc.saved.contains("\r\n")) "CRLF" else "LF", style = style)
            Text(doc.language.name, style = style)
            if (doc.dirty) Text("● Unsaved", style = style)
        } else if (doc != null) {
            Text(FileKinds.sizeText(doc.file.length()), style = style)
        }
    }
}
