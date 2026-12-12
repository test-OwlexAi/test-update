package com.owlex.ai.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.owlex.ai.skills.Skills
import com.owlex.ai.ui.components.GroupCard
import com.owlex.ai.ui.components.OwlexDialog
import com.owlex.ai.ui.components.PrimaryButton
import com.owlex.ai.ui.components.RowDivider
import com.owlex.ai.ui.components.ScreenTopBar
import com.owlex.ai.ui.components.SectionLabel
import com.owlex.ai.ui.components.edgeFade
import com.owlex.ai.ui.markdown.MarkdownView
import com.owlex.ai.ui.theme.Brands
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexRadius
import com.owlex.ai.ui.theme.OwlexSize
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val LinkBlue = Color(0xFF2659A8)

/**
 * Skills: folders of instructions (a SKILL.md, and files beside it) that teach Owly a task.
 * Added from GitHub, from a file, or written here; each one has a switch. Owly is told the
 * name and description of those that are on, and reads one when the task needs it.
 */
@Composable
fun SkillsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val skills by Skills.list.collectAsState()
    var adding by remember { mutableStateOf(false) }
    var fromGitHub by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<String?>(null) }
    var uploading by remember { mutableStateOf(false) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        uploading = true
        scope.launch {
            runCatching { Skills.addFile(uri, name) }
                .onSuccess { added ->
                    Toast.makeText(context, addedLine(added), Toast.LENGTH_SHORT).show()
                    if (added.size == 1) opened = added[0].id
                }
                .onFailure { Toast.makeText(context, it.message ?: "Could not add the skill", Toast.LENGTH_LONG).show() }
            uploading = false
        }
    }
    fun upload() = runCatching { pick.launch(arrayOf("*/*")) }

    Column(Modifier.fillMaxSize().background(OwlexColors.Background).statusBarsPadding().navigationBarsPadding()) {
        ScreenTopBar("Skills", onBack, action = Iconsax.Add, actionDescription = "Add a skill", onAction = { adding = true })
        Column(
            Modifier.fillMaxSize().edgeFade().verticalScroll(rememberScrollState()).padding(horizontal = OwlexSpace.lg)
                .padding(top = OwlexSize.EdgeFade / 2, bottom = OwlexSpace.xxl + OwlexSize.EdgeFade)
        ) {
            if (skills.isEmpty()) {
                Spacer(Modifier.height(OwlexSpace.lg))
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    SkillTile(56.dp)
                    Spacer(Modifier.height(OwlexSpace.md))
                    Text("Teach Owly your way of doing things", style = OwlexType.Title, color = OwlexColors.TextPrimary)
                    Spacer(Modifier.height(OwlexSpace.xs))
                    Text(
                        "A skill is a folder with a SKILL.md of instructions, and files it may use. Owly reads it when a task needs it.",
                        style = OwlexType.Body, color = OwlexColors.TextSecondary,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                }
            } else {
                val on = skills.count { it.enabled }
                Spacer(Modifier.height(OwlexSpace.md))
                SectionLabel("Yours · ${skills.size}" + if (on < skills.size) " · $on on" else "")
                GroupCard {
                    skills.sortedBy { it.name.lowercase() }.forEachIndexed { i, s ->
                        if (i > 0) RowDivider(OwlexSpace.md + 40.dp + OwlexSpace.sm)
                        Row(
                            Modifier.fillMaxWidth().clickable { opened = s.id }.padding(start = OwlexSpace.md, end = OwlexSpace.sm, top = OwlexSpace.sm, bottom = OwlexSpace.sm),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SkillTile(40.dp, s.fromGitHub)
                            Spacer(Modifier.width(OwlexSpace.sm))
                            Column(Modifier.weight(1f)) {
                                Text(s.name, style = OwlexType.CardTitle, color = OwlexColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    s.description.ifBlank { s.sourceLabel }, style = OwlexType.Hint, color = OwlexColors.TextTertiary,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(OwlexSpace.xs))
                            SkillSwitch(s.enabled) { Skills.setEnabled(s.id, it) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(OwlexSpace.lg))
            SectionLabel("Add a skill")
            GroupCard {
                AddRow(Brands.GitHub.icon, "From GitHub", "A repository or a folder in it, like anthropics/skills") { fromGitHub = true }
                RowDivider(OwlexSpace.md + 22.dp + OwlexSpace.sm)
                AddRow(Iconsax.DocumentUpload, "Upload a file", "A SKILL.md, or a .zip or .skill with its files", busy = uploading) { upload() }
                RowDivider(OwlexSpace.md + 22.dp + OwlexSpace.sm)
                AddRow(Iconsax.Edit, "Write a skill", "A name, when to use it, and the instructions") { writing = true }
            }
            Spacer(Modifier.height(OwlexSpace.md))
            Text(
                "Owly sees only the name and description of each skill that is on, and reads the whole skill when the task needs it. In a project, its files are copied into the project's Linux.",
                style = OwlexType.Hint, color = OwlexColors.TextTertiary
            )
        }
    }

    if (adding) AddSkillSheet(
        onDismiss = { adding = false },
        onGitHub = { adding = false; fromGitHub = true },
        onUpload = { adding = false; upload() },
        onWrite = { adding = false; writing = true }
    )
    if (fromGitHub) GitHubDialog(onDismiss = { fromGitHub = false }) { added ->
        fromGitHub = false
        if (added.size == 1) opened = added[0].id
    }
    if (writing) SkillEditor(null, onDismiss = { writing = false }) { s -> writing = false; opened = s.id }
    opened?.let { id -> SkillSheet(id, onDismiss = { opened = null }) }
}

private fun addedLine(added: List<Skills.Skill>): String =
    if (added.size == 1) "${added[0].name} added" else "${added.size} skills added"

/** The skill's tile: a lamp, or GitHub's mark for one from there. */
@Composable
private fun SkillTile(size: androidx.compose.ui.unit.Dp, github: Boolean = false) {
    val shape = RoundedCornerShape(size * 0.26f)
    Box(
        Modifier.size(size).clip(shape).background(OwlexColors.Surface).border(OwlexSize.Hairline, OwlexColors.Border, shape),
        contentAlignment = Alignment.Center
    ) {
        if (github) Icon(Brands.GitHub.icon, "GitHub", Modifier.size(size * 0.5f), tint = OwlexColors.TextPrimary)
        else Icon(Iconsax.Lamp, null, Modifier.size(size * 0.55f), tint = Color(0xFFE0A800))
    }
}

@Composable
private fun SkillSwitch(on: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = on, onCheckedChange = onChange,
        colors = SwitchDefaults.colors(checkedTrackColor = OwlexColors.Primary, checkedThumbColor = OwlexColors.OnPrimary)
    )
}

@Composable
private fun AddRow(icon: ImageVector, title: String, subtitle: String, busy: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !busy, onClick = onClick).padding(horizontal = OwlexSpace.md, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = OwlexColors.Icon)
        Spacer(Modifier.width(OwlexSpace.sm))
        Column(Modifier.weight(1f)) {
            Text(title, style = OwlexType.Body, color = OwlexColors.TextPrimary)
            Text(subtitle, style = OwlexType.Hint, color = OwlexColors.TextTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = OwlexColors.TextTertiary)
        else Icon(Iconsax.ArrowRight, null, Modifier.size(18.dp), tint = OwlexColors.IconMuted)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddSkillSheet(onDismiss: () -> Unit, onGitHub: () -> Unit, onUpload: () -> Unit, onWrite: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = OwlexRadius.SheetShape,
        containerColor = OwlexColors.Background
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = OwlexSpace.lg).padding(bottom = OwlexSpace.xxl)) {
            Text("Add a skill", style = OwlexType.Title, color = OwlexColors.TextPrimary)
            Spacer(Modifier.height(OwlexSpace.md))
            GroupCard {
                AddRow(Brands.GitHub.icon, "From GitHub", "A repository or a folder in it", onClick = onGitHub)
                RowDivider(OwlexSpace.md + 22.dp + OwlexSpace.sm)
                AddRow(Iconsax.DocumentUpload, "Upload a file", "A SKILL.md, .zip or .skill", onClick = onUpload)
                RowDivider(OwlexSpace.md + 22.dp + OwlexSpace.sm)
                AddRow(Iconsax.Edit, "Write a skill", "Its name, when to use it, and the instructions", onClick = onWrite)
            }
        }
    }
}

/** A text box of the skill dialogs. */
@Composable
private fun SkillField(
    value: String, onChange: (String) -> Unit, hint: String,
    modifier: Modifier = Modifier, singleLine: Boolean = true, mono: Boolean = false, minHeight: androidx.compose.ui.unit.Dp = 0.dp
) {
    val shape = RoundedCornerShape(12.dp)
    val style = (if (mono) OwlexType.Body.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp) else OwlexType.Body)
    Box(
        modifier.fillMaxWidth().heightIn(min = minHeight).clip(shape).background(OwlexColors.Fill).border(OwlexSize.Hairline, OwlexColors.Border, shape)
            .padding(horizontal = OwlexSpace.md, vertical = 12.dp)
    ) {
        if (value.isEmpty()) Text(hint, style = style, color = OwlexColors.TextPlaceholder)
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = singleLine,
            textStyle = style.copy(color = OwlexColors.TextPrimary),
            cursorBrush = SolidColor(OwlexColors.TextPrimary),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/**
 * From GitHub: a link to a repository or a folder in it. One skill there is added at once;
 * several are listed to pick from.
 */
@Composable
private fun GitHubDialog(onDismiss: () -> Unit, onAdded: (List<Skills.Skill>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var found by remember { mutableStateOf<List<Skills.Found>?>(null) }
    var picked by remember { mutableStateOf(setOf<String>()) }

    fun add(dirs: List<String>) {
        busy = if (dirs.size == 1) "Adding…" else "Adding ${dirs.size} skills…"
        error = null
        scope.launch {
            runCatching { Skills.addFromGitHub(link, dirs) { line -> busy = line } }
                .onSuccess { added ->
                    Toast.makeText(context, addedLine(added), Toast.LENGTH_SHORT).show()
                    onAdded(added)
                }
                .onFailure { error = it.message ?: "Could not add it"; busy = null }
        }
    }
    fun look() {
        busy = "Looking for skills…"
        error = null
        scope.launch {
            runCatching { Skills.look(link) }
                .onSuccess { list ->
                    if (list.size == 1) add(listOf(list[0].path))
                    else { found = list; picked = emptySet(); busy = null }
                }
                .onFailure { error = it.message ?: "Could not read that link"; busy = null }
        }
    }

    val list = found
    OwlexDialog(
        title = if (list == null) "Add from GitHub" else "Pick skills · ${list.size}",
        onDismiss = { if (busy == null) onDismiss() },
        confirm = when {
            list == null -> "Find"
            picked.isEmpty() -> "Add"
            else -> "Add ${picked.size}"
        },
        onConfirm = { if (list == null) look() else add(list.filter { it.path in picked }.map { it.path }) },
        confirmEnabled = busy == null && (if (list == null) link.isNotBlank() else picked.isNotEmpty()),
        dismissEnabled = busy == null
    ) {
        if (list == null) {
            Text("A repository, or a folder in it with a SKILL.md.", style = OwlexType.Hint, color = OwlexColors.TextSecondary)
            Spacer(Modifier.height(OwlexSpace.sm))
            SkillField(link, { link = it.trim(); error = null }, "github.com/owner/repo")
            Spacer(Modifier.height(OwlexSpace.sm))
            Row(horizontalArrangement = Arrangement.spacedBy(OwlexSpace.xs)) {
                listOf("anthropics/skills").forEach { example ->
                    com.owlex.ai.ui.components.Chip(example, { link = "https://github.com/$example"; error = null }, selected = false)
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("From " + (Skills.placeOf(link)?.let { "${it.owner}/${it.repo}" } ?: link), Modifier.weight(1f), style = OwlexType.Hint, color = OwlexColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val all = picked.size == list.size
                Text(
                    if (all) "None" else "All",
                    Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = busy == null) { picked = if (all) emptySet() else list.map { it.path }.toSet() }.padding(6.dp),
                    style = OwlexType.Hint, color = LinkBlue
                )
            }
            Spacer(Modifier.height(OwlexSpace.xs))
            val have = Skills.list.value.map { it.source }
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                list.forEach { f ->
                    val on = f.path in picked
                    val already = have.any { it.startsWith("github:") && it.endsWith(":" + f.path) && Skills.placeOf(link)?.let { p -> it.contains("${p.owner}/${p.repo}@") } == true }
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = busy == null) { picked = if (on) picked - f.path else picked + f.path }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            Modifier.padding(top = 2.dp).size(20.dp).clip(RoundedCornerShape(6.dp))
                                .background(if (on) OwlexColors.Primary else Color.Transparent)
                                .border(1.5.dp, if (on) OwlexColors.Primary else OwlexColors.IconMuted, RoundedCornerShape(6.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (on) Text("✓", style = OwlexType.Hint.copy(fontSize = 13.sp), color = OwlexColors.OnPrimary)
                        }
                        Spacer(Modifier.width(OwlexSpace.sm))
                        Column(Modifier.weight(1f)) {
                            Text(f.name + if (already) " · added" else "", style = OwlexType.Body, color = OwlexColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (f.description.isNotBlank()) Text(f.description, style = OwlexType.Hint, color = OwlexColors.TextTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        busy?.let { line ->
            Spacer(Modifier.height(OwlexSpace.sm))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = OwlexColors.TextTertiary)
                Spacer(Modifier.width(OwlexSpace.xs))
                Text(line, style = OwlexType.Hint, color = OwlexColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        error?.let {
            Spacer(Modifier.height(OwlexSpace.sm))
            Text(it, style = OwlexType.Hint, color = OwlexColors.Error)
        }
    }
}

/**
 * Writes a skill, or edits one. One written here is edited as its name, description and
 * instructions; any other as its whole SKILL.md, so the rest of its front matter is kept.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SkillEditor(editing: Skills.Skill?, onDismiss: () -> Unit, onSaved: (Skills.Skill) -> Unit) {
    val context = LocalContext.current
    val whole = editing != null && editing.source != "written"
    val start = remember(editing?.id) { editing?.let { Skills.parse(Skills.textOf(it)) } }
    var name by remember { mutableStateOf(editing?.name.orEmpty()) }
    var description by remember { mutableStateOf(start?.description ?: editing?.description.orEmpty()) }
    var instructions by remember { mutableStateOf(start?.body.orEmpty()) }
    var text by remember { mutableStateOf(if (whole && editing != null) Skills.textOf(editing) else "") }
    var error by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = OwlexRadius.SheetShape,
        containerColor = OwlexColors.Background
    ) {
        Column(
            Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = OwlexSpace.lg).padding(bottom = OwlexSpace.xxl)
        ) {
            Text(if (editing == null) "Write a skill" else "Edit ${editing.name}", style = OwlexType.Title, color = OwlexColors.TextPrimary)
            Spacer(Modifier.height(OwlexSpace.md))
            if (whole) {
                Text("SKILL.md", style = OwlexType.Label, color = OwlexColors.TextSecondary)
                Spacer(Modifier.height(4.dp))
                SkillField(text, { text = it; error = null }, "---\nname: …\ndescription: …\n---\n\nInstructions", singleLine = false, mono = true, minHeight = 320.dp)
            } else {
                Text("Name", style = OwlexType.Label, color = OwlexColors.TextSecondary)
                Spacer(Modifier.height(4.dp))
                SkillField(name, { name = it; error = null }, "Like: release-notes")
                Spacer(Modifier.height(OwlexSpace.md))
                Text("When to use it", style = OwlexType.Label, color = OwlexColors.TextSecondary)
                Spacer(Modifier.height(4.dp))
                SkillField(description, { description = it; error = null }, "Like: Writing release notes from a list of changes", singleLine = false)
                Spacer(Modifier.height(4.dp))
                Text("Owly decides from this when to read the skill.", style = OwlexType.Hint, color = OwlexColors.TextTertiary)
                Spacer(Modifier.height(OwlexSpace.md))
                Text("Instructions", style = OwlexType.Label, color = OwlexColors.TextSecondary)
                Spacer(Modifier.height(4.dp))
                SkillField(instructions, { instructions = it; error = null }, "The steps, the rules, the style, examples… Markdown is fine.", singleLine = false, minHeight = 240.dp)
            }
            error?.let {
                Spacer(Modifier.height(OwlexSpace.sm))
                Text(it, style = OwlexType.Hint, color = OwlexColors.Error)
            }
            Spacer(Modifier.height(OwlexSpace.lg))
            PrimaryButton("Save", onClick = {
                runCatching {
                    if (whole && editing != null) Skills.saveText(editing, text)
                    else Skills.write(name, description, instructions, editing)
                }.onSuccess { s ->
                    Toast.makeText(context, if (editing == null) "${s.name} added" else "Saved", Toast.LENGTH_SHORT).show()
                    onSaved(s)
                }.onFailure { error = it.message ?: "Could not save it" }
            }, enabled = if (whole) text.isNotBlank() else name.isNotBlank() && instructions.isNotBlank())
        }
    }
}

/** One skill: on or off, what it says, its files; edit, update from GitHub, delete. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SkillSheet(id: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val skills by Skills.list.collectAsState()
    val skill = skills.firstOrNull { it.id == id } ?: run { onDismiss(); return }
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var updating by remember { mutableStateOf(false) }
    var showFiles by remember { mutableStateOf(false) }
    // Read again after an edit or an update.
    val body = remember(skill, editing, updating) { Skills.parse(Skills.textOf(skill)).body }
    val files = remember(skill, updating) { Skills.filesOf(skill) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = OwlexRadius.SheetShape,
        containerColor = OwlexColors.Background
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = OwlexSpace.lg).padding(bottom = OwlexSpace.xxl)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SkillTile(52.dp, skill.fromGitHub)
                Spacer(Modifier.width(OwlexSpace.md))
                Column(Modifier.weight(1f)) {
                    Text(skill.name, style = OwlexType.Title, color = OwlexColors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        skill.sourceLabel + " · added " + SimpleDateFormat("MMM d", Locale.US).format(Date(skill.added)),
                        style = OwlexType.Hint, color = OwlexColors.TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.height(OwlexSpace.md))
            GroupCard {
                Row(
                    Modifier.fillMaxWidth().clickable { Skills.setEnabled(skill.id, !skill.enabled) }.padding(start = OwlexSpace.md, end = OwlexSpace.sm, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(if (skill.enabled) "On" else "Off", style = OwlexType.Body, color = OwlexColors.TextPrimary)
                        Text(
                            if (skill.enabled) "Owly may use it in chats and projects" else "Owly does not see it",
                            style = OwlexType.Hint, color = OwlexColors.TextTertiary
                        )
                    }
                    SkillSwitch(skill.enabled) { Skills.setEnabled(skill.id, it) }
                }
            }
            if (skill.description.isNotBlank()) {
                Spacer(Modifier.height(OwlexSpace.lg))
                SectionLabel("When Owly uses it")
                Text(skill.description, style = OwlexType.Body, color = OwlexColors.TextSecondary)
            }
            Spacer(Modifier.height(OwlexSpace.lg))
            SectionLabel("Instructions")
            val shape = RoundedCornerShape(12.dp)
            Box(
                Modifier.fillMaxWidth().clip(shape).background(OwlexColors.Fill).border(OwlexSize.Hairline, OwlexColors.Border, shape)
                    .heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(OwlexSpace.md)
            ) {
                SelectionContainer { MarkdownView(body.take(20_000).ifBlank { "No instructions" }, color = OwlexColors.TextSecondary) }
            }
            if (files.isNotEmpty()) {
                Spacer(Modifier.height(OwlexSpace.lg))
                Row(Modifier.fillMaxWidth().clickable { showFiles = !showFiles }, verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("Files · ${files.size}", Modifier.weight(1f))
                    Text(if (showFiles) "Hide" else "Show", Modifier.padding(bottom = OwlexSpace.xs), style = OwlexType.Hint, color = LinkBlue)
                }
                if (showFiles) GroupCard {
                    files.take(200).forEachIndexed { i, f ->
                        if (i > 0) RowDivider()
                        Text(
                            f, Modifier.fillMaxWidth().padding(horizontal = OwlexSpace.md, vertical = 10.dp),
                            style = OwlexType.Hint.copy(fontFamily = FontFamily.Monospace), color = OwlexColors.TextSecondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (files.size > 200) Text("…and ${files.size - 200} more", Modifier.padding(OwlexSpace.md), style = OwlexType.Hint, color = OwlexColors.TextTertiary)
                }
            }
            Spacer(Modifier.height(OwlexSpace.lg))
            GroupCard {
                SheetRow(Iconsax.Edit, "Edit") { editing = true }
                if (skill.fromGitHub) {
                    RowDivider(OwlexSpace.md + 22.dp + OwlexSpace.sm)
                    SheetRow(Iconsax.Refresh, if (updating) "Updating…" else "Update from GitHub", busy = updating) {
                        updating = true
                        scope.launch {
                            runCatching { Skills.update(skill) }
                                .onSuccess { Toast.makeText(context, "${it.name} is up to date", Toast.LENGTH_SHORT).show() }
                                .onFailure { Toast.makeText(context, it.message ?: "Could not update it", Toast.LENGTH_LONG).show() }
                            updating = false
                        }
                    }
                    RowDivider(OwlexSpace.md + 22.dp + OwlexSpace.sm)
                    SheetRow(Iconsax.Global, "Open on GitHub") {
                        val rest = skill.source.removePrefix("github:")
                        val repo = rest.substringBefore('@')
                        val ref = rest.substringAfter('@').substringBefore(':')
                        val dir = rest.substringAfter('@').substringAfter(':', "")
                        val url = "https://github.com/$repo" + if (ref.isNotEmpty() || dir.isNotEmpty()) "/tree/${ref.ifEmpty { "HEAD" }}/$dir".trimEnd('/') else ""
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    }
                }
                RowDivider(OwlexSpace.md + 22.dp + OwlexSpace.sm)
                SheetRow(Iconsax.Trash, "Delete", danger = true) { deleting = true }
            }
        }
    }
    if (editing) SkillEditor(skill, onDismiss = { editing = false }) { editing = false }
    if (deleting) OwlexDialog(
        title = "Delete ${skill.name}?",
        onDismiss = { deleting = false },
        confirm = "Delete",
        danger = true,
        onConfirm = {
            deleting = false
            Skills.delete(skill.id)
            Toast.makeText(context, "${skill.name} deleted", Toast.LENGTH_SHORT).show()
            onDismiss()
        }
    ) {
        Text("Its instructions and files are removed from this phone.", style = OwlexType.Body, color = OwlexColors.TextSecondary)
    }
}

@Composable
private fun SheetRow(icon: ImageVector, title: String, danger: Boolean = false, busy: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !busy, onClick = onClick).padding(horizontal = OwlexSpace.md, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = OwlexColors.TextTertiary)
        else Icon(icon, null, Modifier.size(22.dp), tint = if (danger) OwlexColors.Error else OwlexColors.Icon)
        Spacer(Modifier.width(OwlexSpace.sm))
        Text(title, style = OwlexType.Body, color = if (danger) OwlexColors.Error else OwlexColors.TextPrimary)
    }
}
