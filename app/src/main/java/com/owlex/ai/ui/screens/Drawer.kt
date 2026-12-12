package com.owlex.ai.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.owlex.ai.linux.LinuxEnv
import com.owlex.ai.llm.Chats
import com.owlex.ai.projects.Projects
import com.owlex.ai.ui.components.IconStyle
import com.owlex.ai.ui.components.RoundIconButton
import com.owlex.ai.ui.components.SectionLabel
import com.owlex.ai.ui.components.TextFieldBox
import com.owlex.ai.ui.components.edgeFade
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexRadius
import com.owlex.ai.ui.theme.OwlexSize
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType
import com.owlex.ai.update.UpdateManager

/** Where the drawer can take the user. */
enum class Place { Projects, Linux, Terminal, Browser, Files, Code, Connectors, Skills, Settings }

/**
 * The side drawer: the wordmark and search, the apps (Chats, Projects, Linux, Terminal,
 * Settings, Log), the recent chats and projects, and the black "New chat" capsule.
 */
@Composable
fun DrawerContent(
    /** "c:<id>" for a chat, "p:<id>" for a project: the one on screen. */
    current: String,
    updateState: UpdateManager.State,
    onInstallUpdate: () -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenProject: (String) -> Unit,
    onOpen: (Place) -> Unit,
    onNewChat: () -> Unit
) {
    val chats by Chats.list.collectAsState()
    val projects by Projects.list.collectAsState()
    val projectSizes by Projects.sizes.collectAsState()
    androidx.compose.runtime.LaunchedEffect(projects.size) { Projects.refreshSizes() }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }

    // Chats and projects together, newest first.
    data class Recent(val key: String, val title: String, val isProject: Boolean, val time: Long)
    val recents = (chats.map { Recent("c:" + it.id, it.title, false, it.updated) } +
        projects.map { Recent("p:" + it.id, it.name, true, it.created) })
        .sortedByDescending { it.time }
        .filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) }

    Column(
        Modifier
            .fillMaxHeight()
            .width(OwlexSize.DrawerWidth)
            .background(OwlexColors.Drawer)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = OwlexSpace.sm)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = OwlexSpace.sm, top = OwlexSpace.md, bottom = OwlexSpace.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("OwlexAi", Modifier.weight(1f), style = OwlexType.Wordmark, color = OwlexColors.TextPrimary)
            RoundIconButton(Iconsax.Search, "Search", { searching = !searching; query = "" }, style = IconStyle.Raised)
        }
        if (searching) {
            TextFieldBox(query, { query = it }, "Search chats and projects", Modifier.padding(bottom = OwlexSpace.sm))
        }

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().edgeFade(top = 0.dp),
            contentPadding = PaddingValues(bottom = OwlexSize.EdgeFade)
        ) {
            if (!searching) {
                item { DrawerRow(Iconsax.MessageText, "Chats", current.startsWith("c:")) { onNewChat() } }
                item { DrawerRow(Iconsax.Folder, "Projects", false) { onOpen(Place.Projects) } }
                item { DrawerRow(Iconsax.Driver, "Linux", false) { onOpen(Place.Linux) } }
                item { DrawerRow(Iconsax.Terminal, "Terminal", false) { onOpen(Place.Terminal) } }
                item { DrawerRow(Iconsax.Global, "Browser", false) { onOpen(Place.Browser) } }
                item { DrawerRow(Iconsax.FolderOpen, "Files", false) { onOpen(Place.Files) } }
                item { DrawerRow(Iconsax.Code, "Code", false) { onOpen(Place.Code) } }
                item {
                    val failing by com.owlex.ai.mcp.Mcp.anyFailed.collectAsState(false)
                    val connected by com.owlex.ai.mcp.Mcp.connectedCount.collectAsState(0)
                    DrawerRow(Iconsax.Plugin, "Connectors", false, warning = failing, connected = connected) { onOpen(Place.Connectors) }
                }
                item {
                    val skills by com.owlex.ai.skills.Skills.list.collectAsState()
                    DrawerRow(Iconsax.Lamp, "Skills", false, connected = skills.count { it.enabled }, countWord = "on") { onOpen(Place.Skills) }
                }
                item { DrawerRow(Iconsax.Setting, "Settings", false) { onOpen(Place.Settings) } }
                when (updateState) {
                    is UpdateManager.State.Ready -> item {
                        DrawerRow(Iconsax.Import, "Install ${updateState.info.versionName}", false, tint = OwlexColors.Accent, onClick = onInstallUpdate)
                    }
                    is UpdateManager.State.Downloading -> item {
                        DrawerRow(Iconsax.Import, describe(updateState), false, tint = OwlexColors.TextTertiary) {}
                    }
                    else -> Unit
                }
                item { Spacer(Modifier.height(OwlexSpace.lg)) }
            }
            if (recents.isNotEmpty()) item { SectionLabel("Recents", Modifier.padding(start = OwlexSpace.sm)) }
            items(recents, key = { it.key }) { r ->
                val selected = r.key == current
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .clip(OwlexRadius.PillShape)
                        .background(if (selected) OwlexColors.FillSelected else Color.Transparent)
                        .clickable {
                            val id = r.key.substring(2)
                            if (r.isProject) onOpenProject(id) else onOpenChat(id)
                        }
                        .padding(horizontal = OwlexSpace.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (r.isProject) {
                        Icon(Iconsax.Folder, null, Modifier.size(16.dp), tint = OwlexColors.TextTertiary)
                        Spacer(Modifier.width(OwlexSpace.xs))
                    }
                    Text(r.title, Modifier.weight(1f, fill = false), style = OwlexType.Bar, color = OwlexColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // How much the project takes on the phone.
                    if (r.isProject) projectSizes[r.key.substring(2)]?.takeIf { it > 0 }?.let { size ->
                        Spacer(Modifier.weight(1f))
                        Spacer(Modifier.width(OwlexSpace.xs))
                        Text(com.owlex.ai.files.FileKinds.sizeText(size), style = OwlexType.Hint, color = OwlexColors.TextTertiary, maxLines = 1)
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(vertical = OwlexSpace.sm), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            Row(
                Modifier
                    .height(OwlexSize.NewChatPill)
                    .clip(OwlexRadius.PillShape)
                    .background(OwlexColors.Primary)
                    .clickable(onClick = onNewChat)
                    .padding(horizontal = OwlexSpace.lg),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Iconsax.Add, null, Modifier.size(20.dp), tint = OwlexColors.OnPrimary)
                Spacer(Modifier.width(OwlexSpace.xs))
                Text("New chat", style = OwlexType.Button, color = OwlexColors.OnPrimary)
            }
        }
    }
}

/** A pill row of the drawer: icon and bold label; grey when it is where the user is. */
@Composable
private fun DrawerRow(icon: ImageVector, label: String, selected: Boolean, tint: Color = OwlexColors.Icon, busy: Boolean = false, warning: Boolean = false, connected: Int = 0, countWord: String = "connected", onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(OwlexSize.DrawerRow)
            .clip(OwlexRadius.PillShape)
            .background(if (selected) OwlexColors.FillSelected else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = OwlexSpace.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(OwlexSize.DrawerIcon), tint = tint)
        Spacer(Modifier.width(OwlexSpace.sm))
        Text(label, style = OwlexType.Row, color = if (tint == OwlexColors.Icon) OwlexColors.TextPrimary else tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (warning) {
            Spacer(Modifier.width(OwlexSpace.sm))
            Icon(Iconsax.DangerBold, "A connector could not connect", Modifier.size(18.dp), tint = Color(0xFFE5A100))
        }
        // How many connectors are connected, with a green dot.
        if (connected > 0) {
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(Color(0xFF34A853)))
            Spacer(Modifier.width(6.dp))
            Text("$connected $countWord", style = OwlexType.Hint, color = OwlexColors.TextTertiary)
        }
        if (busy) {
            Spacer(Modifier.width(OwlexSpace.sm))
            BlinkingDot()
            Spacer(Modifier.width(6.dp))
            Text("Owly", style = OwlexType.Hint, color = OwlexColors.TextTertiary)
        }
    }
}

/** A line about updates, for the drawer and Settings. */
internal fun describe(state: UpdateManager.State): String = when (state) {
    UpdateManager.State.Idle -> "Not checked yet"
    UpdateManager.State.Checking -> "Checking for updates…"
    UpdateManager.State.UpToDate -> "You're up to date"
    is UpdateManager.State.Downloading -> "Updating to ${state.version}… ${state.progress}%"
    is UpdateManager.State.Ready -> "Version ${state.info.versionName} is ready to install"
    is UpdateManager.State.Failed -> state.reason
}
