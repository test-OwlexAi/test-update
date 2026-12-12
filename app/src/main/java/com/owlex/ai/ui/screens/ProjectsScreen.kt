package com.owlex.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.owlex.ai.linux.Distro
import com.owlex.ai.linux.LinuxEnv
import com.owlex.ai.projects.Project
import com.owlex.ai.projects.Projects
import com.owlex.ai.ui.components.Chip
import com.owlex.ai.ui.components.IconStyle
import com.owlex.ai.ui.components.ListRow
import com.owlex.ai.ui.components.OwlexDialog
import com.owlex.ai.ui.components.PrimaryButton
import com.owlex.ai.ui.components.RoundIconButton
import com.owlex.ai.ui.components.TextFieldBox
import com.owlex.ai.ui.components.TopBar
import com.owlex.ai.ui.components.edgeFade
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexRadius
import com.owlex.ai.ui.theme.OwlexSize
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType
import java.text.DateFormat
import java.util.Date

/**
 * Every project, each with its own chat and its own Linux. A tap opens the project's chat;
 * the + button starts a new one.
 */
@Composable
fun ProjectsScreen(onBack: () -> Unit, onOpenProject: (String) -> Unit, onOpenLinux: () -> Unit) {
    val projects by Projects.list.collectAsState()
    val states by Projects.states.collectAsState()
    var creating by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .background(OwlexColors.Background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        TopBar(
            title = "Projects",
            leading = { RoundIconButton(Iconsax.ArrowLeft, "Back", onClick = onBack) },
            trailing = { RoundIconButton(Iconsax.Add, "New project", { creating = true }, style = IconStyle.Raised) }
        )
        if (projects.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(OwlexSpace.xxl),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Iconsax.Folder, null, Modifier.size(36.dp), tint = OwlexColors.Accent)
                Spacer(Modifier.height(OwlexSpace.md))
                Text("Start your first project", style = OwlexType.Title, color = OwlexColors.TextPrimary)
                Spacer(Modifier.height(OwlexSpace.xs))
                Text(
                    "Each project has its own chat and its own Linux, so its files and programs never mix with another's.",
                    style = OwlexType.Hint, color = OwlexColors.TextSecondary, textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(OwlexSpace.lg))
                PrimaryButton("New project", { creating = true }, Modifier.width(220.dp), icon = Iconsax.Add)
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().edgeFade(),
                contentPadding = PaddingValues(horizontal = OwlexSpace.md, vertical = OwlexSize.EdgeFade),
                verticalArrangement = Arrangement.spacedBy(OwlexSpace.xs)
            ) {
                itemsIndexed(projects, key = { _, p -> p.id }) { _, project ->
                    ProjectRow(project, states[project.id]) { onOpenProject(project.id) }
                }
            }
        }
    }

    if (creating) {
        NewProjectDialog(
            onDismiss = { creating = false },
            onCreate = { name, distro ->
                creating = false
                onOpenProject(Projects.create(name, distro).id)
            },
            onOpenLinux = { creating = false; onOpenLinux() }
        )
    }
}

/** One project, in its own white rounded card. */
@Composable
private fun ProjectRow(project: Project, state: Projects.State?, onClick: () -> Unit) {
    val chat = remember(project.id) { Projects.chatOf(project) }
    androidx.compose.runtime.LaunchedEffect(project.id) { Projects.opened(project) }
    val subtitle = when (state) {
        is Projects.State.Creating -> "Setting up ${project.distro?.name ?: "Linux"}… ${state.files} files"
        is Projects.State.Failed -> "Linux could not be set up"
        else -> listOfNotNull(
            project.distro?.name,
            if (chat.messages.isEmpty()) "No messages yet" else "${chat.messages.count { it.fromUser }} messages",
            DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(project.created))
        ).joinToString(" · ")
    }
    Box(
        Modifier
            .fillMaxWidth()
            .clip(OwlexRadius.CardShape)
            .background(OwlexColors.Surface)
    ) {
        ListRow(
            project.name,
            subtitle = subtitle,
            icon = Iconsax.Folder,
            titleColor = OwlexColors.TextPrimary,
            onClick = onClick
        ) {
            if (state is Projects.State.Creating) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = OwlexColors.Accent)
            } else {
                Icon(Iconsax.ArrowRight, null, Modifier.size(18.dp), tint = OwlexColors.IconMuted)
            }
        }
    }
}

/** A name and the Linux to copy; without an installed Linux, a way to install one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewProjectDialog(onDismiss: () -> Unit, onCreate: (String, Distro) -> Unit, onOpenLinux: () -> Unit) {
    val installed = remember { LinuxEnv.installed() }
    var name by remember { mutableStateOf("") }
    var distro by remember { mutableStateOf(LinuxEnv.selectedDistro() ?: installed.firstOrNull()) }
    OwlexDialog(
        title = "New project",
        onDismiss = onDismiss,
        confirm = "Create",
        confirmEnabled = distro != null,
        onConfirm = { distro?.let { onCreate(name, it) } }
    ) {
        TextFieldBox(name, { name = it.take(60) }, "Project name")
        Spacer(Modifier.height(OwlexSpace.md))
        Text("Linux for this project", style = OwlexType.Hint, color = OwlexColors.TextTertiary)
        Spacer(Modifier.height(OwlexSpace.xs))
        if (installed.isEmpty()) {
            Text(
                "No Linux is installed yet. Install one first; each project then gets its own copy.",
                style = OwlexType.Hint, color = OwlexColors.TextSecondary
            )
            Spacer(Modifier.height(OwlexSpace.sm))
            PrimaryButton("Install a Linux", onOpenLinux)
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(OwlexSpace.xs), verticalArrangement = Arrangement.spacedBy(OwlexSpace.xs)) {
                installed.forEach { d -> Chip(d.name, { distro = d }, selected = d == distro) }
            }
            Spacer(Modifier.height(OwlexSpace.sm))
            Text("Its own copy: what this project installs or changes stays in it.", style = OwlexType.Hint, color = OwlexColors.TextTertiary)
        }
    }
}

/** Asks for a new name. */
@Composable
fun RenameDialog(current: String, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    OwlexDialog(
        title = "Rename",
        onDismiss = onDismiss,
        confirm = "Save",
        confirmEnabled = name.isNotBlank(),
        onConfirm = { onRename(name.trim()) }
    ) {
        TextFieldBox(name, { name = it.take(60) }, "Name")
    }
}

/** Asks before deleting something for good. */
@Composable
fun DeleteDialog(title: String, detail: String, onDismiss: () -> Unit, onDelete: () -> Unit) {
    OwlexDialog(title = title, onDismiss = onDismiss, confirm = "Delete", danger = true, onConfirm = onDelete) {
        Text(detail, style = OwlexType.Hint, color = OwlexColors.TextSecondary)
    }
}
