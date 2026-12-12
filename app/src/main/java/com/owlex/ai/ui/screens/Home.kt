package com.owlex.ai.ui.screens

import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.width
import com.owlex.ai.linux.LinuxEnv
import com.owlex.ai.llm.Chats
import com.owlex.ai.projects.Projects
import com.owlex.ai.ui.components.MenuEntry
import com.owlex.ai.ui.components.PrimaryButton
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.update.UpdateManager
import kotlinx.coroutines.launch

/**
 * The page the app opens on: one chat, with the drawer at its side. [target] is "c:<id>"
 * for a chat or "p:<id>" for a project's chat.
 */
@Composable
fun HomeScreen(
    target: String,
    onTarget: (String) -> Unit,
    onOpen: (Place) -> Unit,
    onOpenTerminal: (LinuxEnv.Env) -> Unit,
    onOpenBrowser: (envKey: String, url: String?) -> Unit,
    /** The locked view of what Owly runs in the project's Linux [envKey]. */
    onOpenModelTerminal: (envKey: String) -> Unit,
    onOpenFiles: (envKey: String) -> Unit,
    onOpenCode: (envKey: String) -> Unit,
    updateState: UpdateManager.State,
    onInstallUpdate: () -> Unit
) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    fun closeThen(action: () -> Unit) {
        scope.launch { drawer.close() }
        action()
    }
    fun newChat() = onTarget("c:" + Chats.newId())

    if (drawer.isOpen) BackHandler { scope.launch { drawer.close() } }

    ModalNavigationDrawer(
        drawerState = drawer,
        scrimColor = OwlexColors.Scrim,
        drawerContent = {
            DrawerContent(
                current = target,
                updateState = updateState,
                onInstallUpdate = { closeThen(onInstallUpdate) },
                onOpenChat = { id -> closeThen { onTarget("c:$id") } },
                onOpenProject = { id -> closeThen { onTarget("p:$id") } },
                onOpen = { place -> closeThen { onOpen(place) } },
                onNewChat = { closeThen(::newChat) }
            )
        }
    ) {
        key(target) {
            val openDrawer = { scope.launch { drawer.open() }; Unit }
            if (target.startsWith("p:")) {
                // The + sheet of a project: its own terminal and browser.
                val id = target.substring(2)
                val terms by LinuxEnv.modelTerms.collectAsState()
                val projects by Projects.list.collectAsState()
                val states by Projects.states.collectAsState()
                val env = projects.firstOrNull { it.id == id }?.takeIf { states[id] == Projects.State.Ready }?.let(Projects::envOf)
                val owlyRunning = env != null && terms[env.key]?.running == true
                val plusMenu = if (env == null) emptyList() else listOf(
                    MenuEntry(Iconsax.Terminal, "Terminal", busy = owlyRunning) {
                        // While Owly runs a command there, it opens on Owly's work, locked.
                        if (terms[env.key]?.running == true) onOpenModelTerminal(env.key) else onOpenTerminal(env)
                    },
                    MenuEntry(Iconsax.Global, "Browser") { onOpenBrowser(env.key, null) },
                    MenuEntry(Iconsax.FolderOpen, "Files") { onOpenFiles(env.key) },
                    MenuEntry(Iconsax.Code, "Code") { onOpenCode(env.key) }
                )
                ProjectChat(id, openDrawer, plusMenu, onOpenTerminal, onOpenBrowser, onGone = ::newChat, onOpen = onOpen, onOpenCode = onOpenCode)
            } else {
                PlainChat(target.substring(2), openDrawer, emptyList(), onGone = ::newChat, onOpen = onOpen)
            }
        }
    }
}

@Composable
private fun PlainChat(id: String, openDrawer: () -> Unit, plusMenu: List<MenuEntry>, onGone: () -> Unit, onOpen: (Place) -> Unit) {
    val list by Chats.list.collectAsState()
    val saved = list.firstOrNull { it.id == id }
    val chat = remember(id) { Chats.controller(id) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    ChatScreen(
        chat = chat,
        title = saved?.title ?: "New chat",
        subtitle = selectedModel()?.name,
        emptyTitle = greeting(),
        placeholder = "Reply or hold to talk",
        menu = if (saved == null) emptyList() else listOf(
            MenuEntry(Iconsax.Document, "Rename") { renaming = true },
            MenuEntry(Iconsax.Trash, "Delete chat", danger = true) { deleting = true }
        ),
        plusMenu = plusMenu,
        onOpenDrawer = openDrawer,
        onOpenSettings = { onOpen(Place.Settings) },
        connectorsScope = com.owlex.ai.mcp.Mcp.CHATS,
        onOpenConnectors = { onOpen(Place.Connectors) }
    )
    if (renaming && saved != null) {
        RenameDialog(saved.title, { renaming = false }) { Chats.rename(id, it); renaming = false }
    }
    if (deleting) {
        DeleteDialog("Delete this chat?", "Its messages are deleted for good.", { deleting = false }) {
            deleting = false
            Chats.delete(id)
            onGone()
        }
    }
}

@Composable
private fun ProjectChat(
    id: String,
    openDrawer: () -> Unit,
    plusMenu: List<MenuEntry>,
    onOpenTerminal: (LinuxEnv.Env) -> Unit,
    onOpenBrowser: (envKey: String, url: String?) -> Unit,
    onGone: () -> Unit,
    onOpen: (Place) -> Unit,
    onOpenCode: (envKey: String) -> Unit
) {
    val projects by Projects.list.collectAsState()
    val states by Projects.states.collectAsState()
    val project = projects.firstOrNull { it.id == id }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    if (project == null) {
        ChatScreen(
            chat = null, title = "Project", subtitle = null, emptyTitle = "", placeholder = "",
            menu = emptyList(), plusMenu = plusMenu, onOpenDrawer = openDrawer, onOpenSettings = { onOpen(Place.Settings) },
            blocker = { ProjectBlocker("This project was deleted", "Open another chat from the menu.", working = false) }
        )
        return
    }
    val chat = remember(project.id, project.name) { Projects.chatOf(project) }
    androidx.compose.runtime.LaunchedEffect(project.id) { Projects.opened(project) }
    val state = states[project.id]
    val env = Projects.envOf(project)
    // Every link in a project's chat opens in that project's own browser.
    val links = remember(project.id) {
        object : UriHandler {
            override fun openUri(uri: String) = onOpenBrowser("project-${project.id}", uri)
        }
    }
    CompositionLocalProvider(LocalUriHandler provides links) {
    ChatScreen(
        chat = chat,
        title = project.name,
        subtitle = listOfNotNull("Project", project.distro?.name).joinToString(" · "),
        emptyTitle = "What should we build\nin ${project.name}?",
        placeholder = "Ask about ${project.name}",
        menu = listOfNotNull(
            MenuEntry(Iconsax.Document, "Rename") { renaming = true },
            MenuEntry(Iconsax.Trash, "Delete project", danger = true) { deleting = true }
        ),
        plusMenu = plusMenu,
        onOpenDrawer = openDrawer,
        onOpenSettings = { onOpen(Place.Settings) },
        onOpenCode = { onOpenCode("project-${project.id}") },
        connectorsScope = "project-${project.id}",
        onOpenConnectors = { onOpen(Place.Connectors) },
        blocker = when (state) {
            is Projects.State.Creating -> {
                { ProjectBlocker("Setting up ${project.distro?.name ?: "Linux"} for ${project.name}", "${state.files} files copied", working = true) }
            }
            is Projects.State.Failed -> {
                {
                    ProjectBlocker("This project's Linux could not be set up", state.reason, working = false) {
                        PrimaryButton("Delete project", { deleting = true }, Modifier.width(220.dp))
                    }
                }
            }
            else -> null
        }
    )
    }
    if (renaming) {
        RenameDialog(project.name, { renaming = false }) { Projects.rename(project, it); renaming = false }
    }
    if (deleting) {
        DeleteDialog(
            "Delete ${project.name}?",
            "Deletes its chat, its Linux and every file and program in it. This cannot be undone.",
            { deleting = false }
        ) {
            deleting = false
            Projects.delete(project)
            onGone()
        }
    }
}
