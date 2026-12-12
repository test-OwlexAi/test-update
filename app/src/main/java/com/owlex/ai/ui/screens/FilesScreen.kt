package com.owlex.ai.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.owlex.ai.AppLog
import com.owlex.ai.files.FileKind
import com.owlex.ai.files.FileKinds
import com.owlex.ai.linux.LinuxEnv
import com.owlex.ai.llm.Attachments
import com.owlex.ai.ui.components.MenuEntry
import com.owlex.ai.ui.components.MoreButton
import com.owlex.ai.ui.components.OwlexDialog
import com.owlex.ai.ui.components.OwlexMenu
import com.owlex.ai.ui.components.RoundIconButton
import com.owlex.ai.ui.components.TextFieldBox
import com.owlex.ai.ui.components.TopBar
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexSize
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private const val TAG = "Files"

/** One row of a folder. [file] is the phone's file, links already followed. */
private data class Entry(
    val name: String,
    val path: String,
    val file: File,
    val folder: Boolean,
    val link: String?,
    val size: Long,
    val modified: Long,
    val items: Int,
    val kind: FileKind?
)

private enum class Sort(val label: String) { Name("Name"), Newest("Newest"), Largest("Largest") }

private fun listFolder(env: LinuxEnv.Env, dir: String, hidden: Boolean, sort: Sort): List<Entry> {
    val host = LinuxEnv.hostFile(env, dir)
    val entries = host.listFiles().orEmpty()
        .filter { (hidden || !it.name.startsWith(".")) && !it.name.startsWith(".l2s.") && !it.name.startsWith(".proot") }
        .map { f ->
            val path = FileKinds.join(dir, f.name)
            val link = LinuxEnv.linkTarget(f)
            val real = if (link != null) runCatching { LinuxEnv.hostFile(env, path) }.getOrDefault(f) else f
            val folder = real.isDirectory
            Entry(
                name = f.name, path = path, file = real, folder = folder, link = link,
                size = if (folder) 0 else real.length(),
                modified = real.lastModified(),
                items = if (folder) real.list()?.size ?: 0 else 0,
                kind = if (folder) FileKind.Folder else FileKinds.guess(f.name)
            )
        }
    val bySort = when (sort) {
        Sort.Name -> compareBy<Entry> { it.name.lowercase(Locale.ROOT) }
        Sort.Newest -> compareByDescending { it.modified }
        Sort.Largest -> compareByDescending { it.size }
    }
    return entries.sortedWith(compareBy<Entry> { !it.folder }.then(bySort))
}

private val dateFormat = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.US)

/** Hands a copy of [file] to another app, to view it or to send it somewhere. */
private fun handOver(context: Context, file: File, send: Boolean) {
    runCatching {
        val dir = File(context.cacheDir, "share/" + UUID.randomUUID()).apply { mkdirs() }
        File(context.cacheDir, "share").listFiles()?.filter { it != dir && System.currentTimeMillis() - it.lastModified() > 3_600_000 }
            ?.forEach { it.deleteRecursively() }
        val copy = File(dir, file.name)
        file.copyTo(copy, overwrite = true)
        val uri = FileProvider.getUriForFile(context, Attachments.authority, copy)
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(FileKinds.extensionOf(file.name)) ?: "*/*"
        val intent = if (send) Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
        else Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, if (send) "Share ${file.name}" else "Open ${file.name} with"))
    }.onFailure {
        AppLog.w(TAG, "Could not hand over ${file.name}: ${it.message}")
        Toast.makeText(context, "No app could open it", Toast.LENGTH_SHORT).show()
    }
}

private fun copyText(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("path", text))
    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
}

/**
 * The files of one Linux: a project's own (from its + sheet) or, from the drawer, the Linux
 * in use. Folders open in place, with the path above as steps to go back up; any file opens
 * in the reader for its kind. Long press a row for rename, delete, share and the rest.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FilesScreen(envKey: String?, onBack: () -> Unit, onEditInCode: (String) -> Unit = {}) {
    val env = envFor(envKey)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dir by rememberSaveable(env?.key) { mutableStateOf("/root") }
    var opened by rememberSaveable(env?.key) { mutableStateOf<String?>(null) }
    var readAs by rememberSaveable { mutableStateOf(ReadAs.Own) }
    var raw by rememberSaveable { mutableStateOf(false) }
    var hidden by rememberSaveable { mutableStateOf(false) }
    var sort by rememberSaveable { mutableStateOf(Sort.Name) }
    var entries by remember { mutableStateOf<List<Entry>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<Pair<String, Entry?>?>(null) }   // "file" / "folder" / "rename"
    var nameDraft by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<Entry?>(null) }
    var draft by remember { mutableStateOf<String?>(null) }                  // the text being edited
    var original by remember { mutableStateOf("") }
    var discarding by remember { mutableStateOf(false) }

    // A folder that is gone (or a Linux with no /root) falls back to the top.
    LaunchedEffect(env?.key, dir, hidden, sort, reload) {
        val e = env ?: return@LaunchedEffect
        val listed = withContext(Dispatchers.IO) {
            runCatching {
                if (!LinuxEnv.hostFile(e, dir).isDirectory) null else listFolder(e, dir, hidden, sort)
            }.getOrNull()
        }
        if (listed == null && dir != "/") dir = "/" else entries = listed ?: emptyList()
    }

    val openFile = remember(env, opened) { opened?.let { p -> env?.let { runCatching { LinuxEnv.hostFile(it, p) }.getOrNull() } } }
    val openKind = remember(openFile) { openFile?.let(FileKinds::of) }

    fun closeFile() { opened = null; draft = null; readAs = ReadAs.Own; raw = false; reload++ }
    fun up() {
        when {
            draft != null && draft != original -> discarding = true
            draft != null -> draft = null
            opened != null -> closeFile()
            dir != "/" -> dir = FileKinds.parentOf(dir)
            else -> onBack()
        }
    }
    BackHandler(onBack = ::up)

    fun open(e: Entry) {
        if (e.folder) { dir = e.path; entries = null } else { opened = e.path; readAs = ReadAs.Own; raw = false }
        AppLog.i(TAG, "Opened ${e.path}")
    }

    fun startEditing() {
        val f = openFile ?: return
        if (f.length() > TEXT_LIMIT) { Toast.makeText(context, "Too large to edit here", Toast.LENGTH_SHORT).show(); return }
        scope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { f.readText() }.getOrNull() }
            if (text == null) Toast.makeText(context, "Could not read it", Toast.LENGTH_SHORT).show()
            else { original = text; draft = text }
        }
    }

    fun save() {
        val f = openFile ?: return
        val text = draft ?: return
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { f.writeText(text) }.isSuccess }
            if (ok) {
                original = text
                draft = null
                AppLog.i(TAG, "Saved ${opened}")
                Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show()
            } else Toast.makeText(context, "Could not save it", Toast.LENGTH_SHORT).show()
        }
    }

    fun extract(archive: File) {
        val path = opened ?: return
        val e = env ?: return
        val name = archive.name.removeSuffix(".tar.gz").substringBeforeLast('.').ifEmpty { archive.name + "-files" }
        scope.launch {
            Toast.makeText(context, "Extracting…", Toast.LENGTH_SHORT).show()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    var target = name
                    var n = 2
                    val parent = FileKinds.parentOf(path)
                    while (LinuxEnv.hostFile(e, FileKinds.join(parent, target)).exists()) target = "$name ${n++}"
                    val folder = FileKinds.join(parent, target)
                    extractArchive(archive, LinuxEnv.hostFile(e, folder).apply { mkdirs() }) to folder
                }
            }
            result.onSuccess { (count, folder) ->
                AppLog.i(TAG, "Extracted $count files into $folder")
                Toast.makeText(context, "$count files extracted", Toast.LENGTH_SHORT).show()
                closeFile()
                dir = folder
            }.onFailure {
                AppLog.w(TAG, "Could not extract $path: ${it.message}")
                Toast.makeText(context, "Could not extract it", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun entryMenu(e: Entry): List<MenuEntry> = listOfNotNull(
        if (!e.folder && (e.kind == null || e.kind.isText)) MenuEntry(Iconsax.Code, "Edit in Code") { onEditInCode(e.path) } else null,
        if (!e.folder) MenuEntry(Iconsax.Document, "Open as text") { opened = e.path; readAs = ReadAs.Text; raw = true } else null,
        if (!e.folder) MenuEntry(Iconsax.Cpu, "Open as bytes") { opened = e.path; readAs = ReadAs.Bytes } else null,
        if (!e.folder) MenuEntry(Iconsax.Export, "Open in another app") { handOver(context, e.file, send = false) } else null,
        if (!e.folder) MenuEntry(Iconsax.Share, "Share") { handOver(context, e.file, send = true) } else null,
        MenuEntry(Iconsax.Edit, "Rename") { nameDraft = e.name; naming = "rename" to e },
        MenuEntry(Iconsax.Copy, "Copy path") { copyText(context, e.path) },
        MenuEntry(Iconsax.Trash, "Delete", danger = true) { deleting = e }
    )

    // ---- Dialogs ----
    naming?.let { (what, target) ->
        OwlexDialog(
            title = when (what) { "file" -> "New file"; "folder" -> "New folder"; else -> "Rename" },
            onDismiss = { naming = null },
            confirm = if (what == "rename") "Rename" else "Create",
            confirmEnabled = FileKinds.isValidName(nameDraft.trim()),
            onConfirm = {
                val e = env ?: return@OwlexDialog
                val name = nameDraft.trim()
                naming = null
                scope.launch {
                    val error = withContext(Dispatchers.IO) {
                        runCatching {
                            val parent = LinuxEnv.hostFile(e, dir)
                            val dest = File(parent, name)
                            if (dest.exists() && !(what == "rename" && target?.name == name)) error("“$name” is already here")
                            when (what) {
                                "file" -> if (!dest.createNewFile()) error("Could not create it")
                                "folder" -> if (!dest.mkdirs()) error("Could not create it")
                                else -> if (!File(parent, target!!.name).renameTo(dest)) error("Could not rename it")
                            }
                        }.exceptionOrNull()?.message
                    }
                    if (error != null) Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
                    else {
                        AppLog.i(TAG, "${what.replaceFirstChar { it.uppercase() }}: ${FileKinds.join(dir, name)}")
                        reload++
                        if (what == "file") { opened = FileKinds.join(dir, name); original = ""; draft = "" }
                    }
                }
            }
        ) {
            TextFieldBox(nameDraft, { nameDraft = it }, placeholder = if (what == "folder") "Folder name" else "name.txt")
        }
    }
    deleting?.let { e ->
        OwlexDialog(
            title = "Delete “${e.name}”?",
            onDismiss = { deleting = null },
            confirm = "Delete",
            danger = true,
            onConfirm = {
                val linux = env
                deleting = null
                if (linux != null) scope.launch {
                    withContext(Dispatchers.IO) { runCatching { LinuxEnv.deleteTree(LinuxEnv.hostFile(linux, e.path, followLast = false)) } }
                    AppLog.i(TAG, "Deleted ${e.path}")
                    if (opened == e.path) closeFile() else reload++
                }
            }
        ) {
            Text(
                if (e.folder) "The folder and everything in it are deleted for good." else "The file is deleted for good.",
                style = OwlexType.Body, color = OwlexColors.TextSecondary
            )
        }
    }
    if (discarding) {
        OwlexDialog(
            title = "Discard your changes?",
            onDismiss = { discarding = false },
            confirm = "Discard",
            danger = true,
            onConfirm = { discarding = false; draft = null }
        ) {
            Text("What you changed in this file is not saved.", style = OwlexType.Body, color = OwlexColors.TextSecondary)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(OwlexColors.Background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        val file = openFile
        TopBar(
            title = when {
                file != null -> file.name.ifEmpty { opened ?: "" }
                else -> "Files"
            },
            subtitle = when {
                draft != null -> if (draft != original) "Editing · not saved" else "Editing"
                file != null -> listOfNotNull(FileKinds.sizeText(file.length()), dateFormat.format(Date(file.lastModified()))).joinToString(" · ")
                else -> env?.label?.let { "$it · isolated" }
            },
            leading = { RoundIconButton(Iconsax.ArrowLeft, "Back", onClick = ::up) },
            trailing = {
                if (draft != null) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(OwlexColors.Primary)
                            .clickable(onClick = ::save)
                            .padding(horizontal = OwlexSpace.md, vertical = 9.dp)
                    ) { Text("Save", style = OwlexType.Button, color = OwlexColors.OnPrimary) }
                } else Box {
                    MoreButton({ menu = true })
                    OwlexMenu(
                        expanded = menu,
                        onDismiss = { menu = false },
                        entries = if (file != null) {
                            val kind = openKind ?: FileKind.Binary
                            val drawn = readAs == ReadAs.Own && kind in setOf(FileKind.Markdown, FileKind.Html, FileKind.Svg, FileKind.Csv, FileKind.Json)
                            listOfNotNull(
                                if (kind.isText || readAs == ReadAs.Text) MenuEntry(Iconsax.Edit, "Edit in Code") { opened?.let(onEditInCode) } else null,
                                if (drawn) MenuEntry(Iconsax.Code, if (raw) "Show it drawn" else "Show the source") { raw = !raw } else null,
                                if (readAs != ReadAs.Own) MenuEntry(Iconsax.Refresh, "Open normally") { readAs = ReadAs.Own; raw = false } else null,
                                if (readAs != ReadAs.Text && !kind.isText) MenuEntry(Iconsax.Document, "Open as text") { readAs = ReadAs.Text; raw = true } else null,
                                if (readAs != ReadAs.Bytes) MenuEntry(Iconsax.Cpu, "Open as bytes") { readAs = ReadAs.Bytes } else null,
                                MenuEntry(Iconsax.Export, "Open in another app") { handOver(context, file, send = false) },
                                MenuEntry(Iconsax.Share, "Share") { handOver(context, file, send = true) },
                                MenuEntry(Iconsax.Copy, "Copy path") { copyText(context, opened ?: "") },
                                MenuEntry(Iconsax.Trash, "Delete", danger = true) {
                                    val p = opened ?: return@MenuEntry
                                    deleting = Entry(file.name, p, file, false, null, file.length(), file.lastModified(), 0, openKind)
                                }
                            )
                        } else listOf(
                            MenuEntry(Iconsax.NoteAdd, "New file") { nameDraft = ""; naming = "file" to null },
                            MenuEntry(Iconsax.FolderAdd, "New folder") { nameDraft = ""; naming = "folder" to null },
                            MenuEntry(Iconsax.Sort, "Sort: ${sort.label}") { sort = Sort.entries[(sort.ordinal + 1) % Sort.entries.size] },
                            MenuEntry(Iconsax.Search, if (hidden) "Hide hidden files" else "Show hidden files") { hidden = !hidden },
                            MenuEntry(Iconsax.Copy, "Copy path") { copyText(context, dir) },
                            MenuEntry(Iconsax.Refresh, "Refresh") { reload++ }
                        )
                    )
                }
            }
        )

        if (file == null) PathSteps(dir) { dir = it; entries = null }
        Box(Modifier.fillMaxWidth().height(OwlexSize.Hairline).background(OwlexColors.Divider))

        // A copy for this frame: the list below is laid out later, when [entries] may
        // already be empty for the next folder.
        val shown = entries
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                env == null -> Empty("No Linux to look in", "Install a Linux, or open a project, first.")
                file != null && draft != null -> TextEditor(draft ?: "") { draft = it }
                file != null && !file.exists() -> Empty("This file is gone", "It was moved or deleted.")
                file != null -> FileReader(
                    file = file,
                    kind = openKind ?: FileKind.Binary,
                    readAs = readAs,
                    raw = raw,
                    guestPath = opened ?: "",
                    guestFile = { p -> runCatching { LinuxEnv.hostFile(env, p) }.getOrNull() },
                    onExtract = ::extract,
                    onOpenElsewhere = { handOver(context, file, send = false) }
                )
                shown == null -> {}
                shown.isEmpty() -> Empty("This folder is empty", "Use ⋮ to make a file or a folder here.")
                else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = OwlexSpace.xs)) {
                    items(shown, key = { it.path }) { e ->
                        var rowMenu by remember { mutableStateOf(false) }
                        Box {
                            FileRow(e, onClick = { open(e) }, onLongClick = { rowMenu = true })
                            OwlexMenu(rowMenu, { rowMenu = false }, entryMenu(e))
                        }
                    }
                }
            }
        }
    }
}

/** "/ › root › app": each step goes back to that folder. */
@Composable
private fun PathSteps(dir: String, onGo: (String) -> Unit) {
    val parts = dir.split('/').filter { it.isNotEmpty() }
    val scroll = rememberScrollState()
    LaunchedEffect(dir) { scroll.animateScrollTo(scroll.maxValue) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = OwlexSpace.sm, vertical = OwlexSpace.xxs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        @Composable
        fun Step(label: String, path: String, last: Boolean) {
            Text(
                label,
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !last) { onGo(path) }
                    .padding(horizontal = OwlexSpace.xs, vertical = 6.dp),
                style = if (last) OwlexType.CardTitle else OwlexType.Label,
                color = if (last) OwlexColors.TextPrimary else OwlexColors.TextTertiary
            )
        }
        Step("/", "/", parts.isEmpty())
        parts.forEachIndexed { i, part ->
            Icon(Iconsax.ArrowRight, null, Modifier.size(12.dp), tint = OwlexColors.TextPlaceholder)
            Step(part, "/" + parts.take(i + 1).joinToString("/"), i == parts.lastIndex)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(e: Entry, onClick: () -> Unit, onLongClick: () -> Unit) {
    val kind = e.kind ?: FileKind.Binary
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = OwlexSpace.md, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val tint = tintOf(kind)
        Box(
            Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(tint.copy(alpha = 0.13f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(if (e.kind == null) Iconsax.Document else iconOf(kind), null, Modifier.size(22.dp), tint = tint)
        }
        Spacer(Modifier.width(OwlexSpace.sm))
        Column(Modifier.weight(1f)) {
            Text(e.name, style = OwlexType.CardTitle, color = OwlexColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val details = listOfNotNull(
                if (e.folder) (if (e.items == 1) "1 item" else "${e.items} items") else FileKinds.sizeText(e.size),
                dateFormat.format(Date(e.modified)),
                e.link?.let { "→ $it" }
            ).joinToString(" · ")
            Text(details, style = OwlexType.Hint, color = OwlexColors.TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (e.folder) Icon(Iconsax.ArrowRight, null, Modifier.size(16.dp), tint = OwlexColors.TextPlaceholder)
    }
}

@Composable
private fun Empty(title: String, hint: String) {
    Column(
        Modifier.fillMaxSize().padding(OwlexSpace.xl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Iconsax.Folder, null, Modifier.size(40.dp), tint = OwlexColors.TextPlaceholder)
        Spacer(Modifier.height(OwlexSpace.sm))
        Text(title, style = OwlexType.CardTitle, color = OwlexColors.TextPrimary)
        Text(hint, style = OwlexType.Hint, color = OwlexColors.TextTertiary)
    }
}
