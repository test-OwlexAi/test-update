package com.owlex.ai.ui.screens

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.owlex.ai.mcp.Mcp
import com.owlex.ai.mcp.McpCatalog
import com.owlex.ai.mcp.McpServer
import com.owlex.ai.projects.Projects
import com.owlex.ai.ui.components.GroupCard
import com.owlex.ai.ui.components.edgeFade
import com.owlex.ai.ui.components.RowDivider
import com.owlex.ai.ui.components.ScreenTopBar
import com.owlex.ai.ui.components.SectionLabel
import com.owlex.ai.ui.theme.Brands
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexRadius
import com.owlex.ai.ui.theme.OwlexSize
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A service's logo on a white tile, in its own colour; its first letter when there is no logo. */
@Composable
internal fun BrandTile(brand: String?, size: Dp = 40.dp, name: String? = null) {
    val b = Brands.byName(brand)
    val shape = RoundedCornerShape(size * 0.26f)
    if (b == null && !name.isNullOrBlank()) {
        val hue = LETTER_COLORS[Math.floorMod(name.lowercase().hashCode(), LETTER_COLORS.size)]
        Box(Modifier.size(size).clip(shape).background(hue), contentAlignment = Alignment.Center) {
            Text(
                name.first { it.isLetterOrDigit() }.uppercase(),
                style = OwlexType.CardTitle.copy(fontSize = (size.value * 0.42f).sp, fontWeight = FontWeight.SemiBold),
                color = Color.White
            )
        }
        return
    }
    val logo = b ?: Brands.Mcp
    Box(
        Modifier.size(size).clip(shape).background(Color.White).border(OwlexSize.Hairline, OwlexColors.Border, shape),
        contentAlignment = Alignment.Center
    ) {
        // Very light colours (Hugging Face's yellow) read better a little darker on white.
        val tint = if (logo.color.luminance() > 0.6f) Color(0xFFE0A800) else logo.color
        Icon(logo.icon, logo.name, Modifier.size(size * 0.56f), tint = tint)
    }
}

private val LETTER_COLORS = listOf(
    Color(0xFF1F6FEB), Color(0xFF8250DF), Color(0xFFCF222E), Color(0xFF1A7F37), Color(0xFFBF5700),
    Color(0xFF0E7490), Color(0xFF6D28D9), Color(0xFFB4235A), Color(0xFF374151)
)

/** "12 tools", "Connecting…", "Failed: …", "Off" for [server]. */
@Composable
private fun statusLine(server: McpServer): Pair<String, Boolean> {
    val all by Mcp.status.collectAsState()
    all.size // read, so a change redraws
    val usage by Mcp.usage.collectAsState()
    val used = usage[server.id]?.calls ?: 0
    val where = when {
        server.enabledIn.isEmpty() -> "Off everywhere"
        else -> listOfNotNull(
            if (Mcp.CHATS in server.enabledIn) "chats" else null,
            server.enabledIn.count { it.startsWith("project-") }.takeIf { it > 0 }?.let { if (it == 1) "1 project" else "$it projects" }
        ).joinToString(" and ").replaceFirstChar { it.uppercase() }
    }
    val failure = Mcp.failureOf(server)
    return when (val s = Mcp.statusOf(server)) {
        // Ready somewhere but failed elsewhere (a project's Linux): both are said.
        is Mcp.Status.Ready -> if (failure != null) "${s.tools.size} tools · failed in ${failure.first}: ${failure.second}" to true
            else "${s.tools.size} tools · $where${if (used > 0) " · used $used× today" else ""}" to false
        is Mcp.Status.Connecting -> s.line to false
        is Mcp.Status.Failed -> s.reason to true
        Mcp.Status.Off -> "$where${if (used > 0) " · used $used× today" else ""}" to false
    }
}

private enum class Kind(val label: String) { All("All"), Remote("Online"), Local("Runs in Linux"), Free("No key needed") }
private enum class Order(val label: String) { Default("Default"), Popular("Popular"), Trending("Trending"), New("New"), Name("Alphabetical") }

/**
 * Connectors: the user's MCP servers (with their tools, where each is on, and today's use),
 * and about a hundred more to add, with a search box, a filter and a bar of fields.
 */
@Composable
fun ConnectorsScreen(onBack: () -> Unit) {
    val servers by Mcp.servers.collectAsState()
    var adding by remember { mutableStateOf<McpCatalog.Entry?>(null) }
    var custom by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var kind by rememberSaveable { mutableStateOf(Kind.All) }
    var order by rememberSaveable { mutableStateOf(Order.Default) }
    var filtering by remember { mutableStateOf(false) }

    fun matches(name: String, description: String, entry: McpCatalog.Entry?): Boolean {
        val q = query.trim()
        if (q.isNotEmpty() && !name.contains(q, true) && !description.contains(q, true) && entry?.category?.label?.contains(q, true) != true) return false
        if (category != null && entry?.category?.name != category) return false
        return when (kind) {
            Kind.All -> true
            Kind.Remote -> entry?.local == false
            Kind.Local -> entry?.local == true
            Kind.Free -> entry?.free == true
        }
    }
    val broken by Mcp.broken.collectAsState()
    var brokenOpen by rememberSaveable { mutableStateOf(false) }
    val notWorking = servers.filter { it.id in broken }
    val mine = servers.filter { it.id !in broken }.filter { s -> matches(s.name, s.catalog?.description.orEmpty(), s.catalog) || (category == null && kind == Kind.All && query.isBlank()) }
    val catalog = McpCatalog.entries.withIndex()
        .filter { (_, e) -> servers.none { it.id == e.id } && matches(e.name, e.description, e) }
        .let { list ->
            when (order) {
                Order.Default -> list.sortedBy { it.index }
                Order.Popular -> list.sortedByDescending { it.value.pop }
                Order.Trending -> list.sortedWith(compareByDescending<IndexedValue<McpCatalog.Entry>> { it.value.trending }.thenByDescending { it.value.pop })
                Order.New -> list.sortedWith(compareByDescending<IndexedValue<McpCatalog.Entry>> { it.value.new }.thenByDescending { it.index })
                Order.Name -> list.sortedBy { it.value.name.lowercase() }
            }
        }.map { it.value }

    Column(
        Modifier.fillMaxSize().background(OwlexColors.Background).statusBarsPadding().navigationBarsPadding()
    ) {
        ScreenTopBar("Connectors", onBack)
        // Search and filter.
        Row(Modifier.fillMaxWidth().padding(horizontal = OwlexSpace.lg, vertical = OwlexSpace.xs), verticalAlignment = Alignment.CenterVertically) {
            val shape = RoundedCornerShape(14.dp)
            Row(
                Modifier.weight(1f).height(44.dp).clip(shape).background(OwlexColors.Fill).padding(horizontal = OwlexSpace.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Iconsax.Search, null, Modifier.size(18.dp), tint = OwlexColors.TextTertiary)
                Spacer(Modifier.width(OwlexSpace.sm))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text("Search connectors", style = OwlexType.Body, color = OwlexColors.TextPlaceholder, maxLines = 1)
                    BasicTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        textStyle = OwlexType.Body.copy(color = OwlexColors.TextPrimary),
                        cursorBrush = SolidColor(OwlexColors.TextPrimary),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (query.isNotEmpty()) Icon(Iconsax.CloseCircle, "Clear", Modifier.size(18.dp).clip(RoundedCornerShape(50)).clickable { query = "" }, tint = OwlexColors.TextTertiary)
            }
            Spacer(Modifier.width(OwlexSpace.sm))
            Box {
                val active = kind != Kind.All || order != Order.Default
                Box(
                    Modifier.size(44.dp).clip(shape).background(if (active) OwlexColors.Primary else OwlexColors.Fill).clickable { filtering = true },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Iconsax.Sort, "Filter", Modifier.size(20.dp), tint = if (active) OwlexColors.OnPrimary else OwlexColors.Icon)
                }
                DropdownMenu(filtering, onDismissRequest = { filtering = false }, containerColor = OwlexColors.Surface, shape = RoundedCornerShape(16.dp)) {
                    MenuHeader("Type")
                    Kind.entries.forEach { k -> MenuCheck(k.label, kind == k) { kind = k } }
                    Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(OwlexSize.Hairline).background(OwlexColors.Border))
                    MenuHeader("Sort by")
                    Order.entries.forEach { o -> MenuCheck(o.label, order == o) { order = o } }
                }
            }
        }
        // The bar of fields.
        val used = McpCatalog.Category.entries.filter { c -> McpCatalog.entries.any { it.category == c } }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = OwlexSpace.lg, vertical = OwlexSpace.xs),
            horizontalArrangement = Arrangement.spacedBy(OwlexSpace.xs)
        ) {
            CategoryChip("All", category == null) { category = null }
            used.forEach { c -> CategoryChip(c.label, category == c.name) { category = if (category == c.name) null else c.name } }
        }
        Column(
            Modifier.fillMaxSize().edgeFade().verticalScroll(rememberScrollState()).padding(horizontal = OwlexSpace.lg)
                .padding(top = OwlexSize.EdgeFade / 2, bottom = OwlexSpace.xxl + OwlexSize.EdgeFade)
        ) {
            if (mine.isNotEmpty()) {
                Spacer(Modifier.height(OwlexSpace.md))
                SectionLabel("Yours · ${mine.size}")
                GroupCard {
                    mine.forEachIndexed { i, s ->
                        if (i > 0) RowDivider(OwlexSpace.md + 40.dp + OwlexSpace.sm)
                        val (line, bad) = statusLine(s)
                        ConnectorRow(s.brand, s.name, line, bad, onClick = { opened = s.id }) {
                            if (Mcp.statusOf(s) is Mcp.Status.Connecting) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = OwlexColors.TextTertiary)
                            else Row(verticalAlignment = Alignment.CenterVertically) {
                                if (bad) Icon(Iconsax.DangerBold, "Could not connect", Modifier.padding(end = 6.dp).size(18.dp), tint = Color(0xFFE5A100))
                                // Connected: a green dot.
                                else if (Mcp.statusOf(s) is Mcp.Status.Ready) Box(
                                    Modifier.padding(end = 8.dp).size(9.dp).clip(RoundedCornerShape(50)).background(Color(0xFF34A853))
                                        .semantics { contentDescription = "Connected" }
                                )
                                Icon(Iconsax.ArrowRight, null, Modifier.size(18.dp), tint = OwlexColors.IconMuted)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(OwlexSpace.lg))
            SectionLabel(
                (category?.let { c -> McpCatalog.Category.valueOf(c).label } ?: if (order == Order.Default) "Browse" else order.label) + " · ${catalog.size}"
            )
            if (catalog.isEmpty()) {
                Text(
                    "No connector matches. Try other words, or add your own below.",
                    Modifier.padding(vertical = OwlexSpace.md), style = OwlexType.Body, color = OwlexColors.TextSecondary
                )
            } else GroupCard {
                catalog.forEachIndexed { i, e ->
                    if (i > 0) RowDivider(OwlexSpace.md + 40.dp + OwlexSpace.sm)
                    ConnectorRow(e.brand, e.name, e.description, false, onClick = { adding = e }, entry = e) {
                        Icon(Iconsax.ArrowRight, null, Modifier.size(18.dp), tint = OwlexColors.IconMuted)
                    }
                }
            }
            // Connectors that did not start even after a second chance: off, and not suggested.
            if (notWorking.isNotEmpty()) {
                Spacer(Modifier.height(OwlexSpace.lg))
                Row(Modifier.fillMaxWidth().clickable { brokenOpen = !brokenOpen }, verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("Not working · ${notWorking.size}", Modifier.weight(1f))
                    Text(if (brokenOpen) "Hide" else "Show", Modifier.padding(bottom = OwlexSpace.xs), style = OwlexType.Hint, color = Color(0xFF2659A8))
                }
                if (brokenOpen) GroupCard {
                    notWorking.forEachIndexed { i, s ->
                        if (i > 0) RowDivider(OwlexSpace.md + 40.dp + OwlexSpace.sm)
                        ConnectorRow(s.brand, s.name, broken[s.id].orEmpty(), true, onClick = { opened = s.id }) {
                            Text(
                                "Try again",
                                Modifier.clip(RoundedCornerShape(8.dp)).clickable { Mcp.retryBroken(s.id) }.padding(6.dp),
                                style = OwlexType.Hint, color = Color(0xFF2659A8)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(OwlexSpace.lg))
            GroupCard {
                ConnectorRow("Mcp", "Custom connector", "Any MCP server: an address, or a command to run in Linux", false, onClick = { custom = true }) {
                    Icon(Iconsax.Add, "Add", Modifier.size(20.dp), tint = OwlexColors.Icon)
                }
            }
        }
    }
    adding?.let { e -> AddConnectorDialog(e, onDismiss = { adding = null }) { opened = e.id } }
    if (custom) CustomConnectorDialog(onDismiss = { custom = false }) { id -> opened = id }
    opened?.let { id -> ConnectorSheet(id, onDismiss = { opened = null }) }
}

@Composable
private fun MenuHeader(text: String) {
    Text(text, Modifier.padding(horizontal = OwlexSpace.md, vertical = 6.dp), style = OwlexType.Hint, color = OwlexColors.TextHint)
}

@Composable
private fun MenuCheck(text: String, on: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text, style = OwlexType.Body, color = OwlexColors.TextPrimary) },
        onClick = onClick,
        trailingIcon = { if (on) Icon(Iconsax.TickCircleBold, null, Modifier.size(18.dp), tint = OwlexColors.TextPrimary) }
    )
}

@Composable
private fun CategoryChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(34.dp).clip(RoundedCornerShape(50))
            .background(if (selected) OwlexColors.Primary else OwlexColors.Fill)
            .clickable(onClick = onClick).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, style = OwlexType.Label, color = if (selected) OwlexColors.OnPrimary else OwlexColors.TextPrimary, maxLines = 1)
    }
}

/** A small label next to a connector's name: Popular, Trending, New, Linux. */
@Composable
private fun Badge(text: String, color: Color) {
    Text(
        text,
        Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.12f)).padding(horizontal = 6.dp, vertical = 1.dp),
        style = OwlexType.Hint.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium), color = color, maxLines = 1
    )
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ConnectorRow(
    brand: String, title: String, subtitle: String, bad: Boolean, onClick: () -> Unit,
    entry: McpCatalog.Entry? = null, trailing: @Composable () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = OwlexSpace.md, vertical = OwlexSpace.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BrandTile(brand, name = title)
        Spacer(Modifier.width(OwlexSpace.sm))
        Column(Modifier.weight(1f)) {
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(title, Modifier.align(Alignment.CenterVertically), style = OwlexType.CardTitle, color = OwlexColors.TextPrimary)
                entry?.tags?.forEach { t ->
                    Box(Modifier.align(Alignment.CenterVertically)) {
                        Badge(
                            t.label, when (t) {
                                McpCatalog.Tag.Popular -> Color(0xFF1F6FEB)
                                McpCatalog.Tag.Trending -> Color(0xFFBF5700)
                                McpCatalog.Tag.New -> Color(0xFF1A7F37)
                            }
                        )
                    }
                }
                if (entry?.local == true) Box(Modifier.align(Alignment.CenterVertically)) { Badge("Linux", OwlexColors.TextTertiary) }
            }
            Text(subtitle, style = OwlexType.Hint, color = if (bad) OwlexColors.Error else OwlexColors.TextTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(OwlexSpace.xs))
        trailing()
    }
}

/** A text box of the dialogs, hidden for keys. */
@Composable
private fun Field(value: String, onChange: (String) -> Unit, hint: String, secret: Boolean) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.fillMaxWidth().clip(shape).background(OwlexColors.Fill).border(OwlexSize.Hairline, OwlexColors.Border, shape)
            .padding(horizontal = OwlexSpace.md, vertical = 12.dp)
    ) {
        if (value.isEmpty()) Text(hint, style = OwlexType.Body, color = OwlexColors.TextPlaceholder, maxLines = 1)
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            textStyle = OwlexType.Body.copy(color = OwlexColors.TextPrimary),
            cursorBrush = SolidColor(OwlexColors.TextPrimary),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** Adds a connector from the list: its keys, if any, then it connects. On in chats and every project. */
@Composable
private fun AddConnectorDialog(entry: McpCatalog.Entry, onDismiss: () -> Unit, onAdded: () -> Unit) {
    val context = LocalContext.current
    val values = remember { mutableStateOf(mapOf<String, String>()) }
    val ready = entry.fields.all { !it.required || !values.value[it.key].isNullOrBlank() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = OwlexColors.Surface,
        icon = { BrandTile(entry.brand, 48.dp, entry.name) },
        title = { Text("Add ${entry.name}", style = OwlexType.CardTitle, color = OwlexColors.TextPrimary) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    entry.description + if (entry.local) ". It runs inside your Linux; the first start installs it, which takes a few minutes." else ".",
                    style = OwlexType.Hint, color = OwlexColors.TextSecondary
                )
                entry.fields.forEach { f ->
                    Spacer(Modifier.height(OwlexSpace.md))
                    Text(f.label, style = OwlexType.Label, color = OwlexColors.TextSecondary)
                    Spacer(Modifier.height(4.dp))
                    Field(
                        values.value[f.key].orEmpty(), { v -> values.value = values.value + (f.key to v.trim()) }, f.hint,
                        // Keys, passwords and addresses with a password in them are hidden; hosts and names are not.
                        secret = Regex("key|token|secret|password|connection", RegexOption.IGNORE_CASE).containsMatchIn(f.label) ||
                            ("://" in f.hint && "@" in f.hint)
                    )
                    f.getAt?.let { url ->
                        Text(
                            "Get it", Modifier.padding(top = 4.dp).clickable {
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                            },
                            style = OwlexType.Hint, color = Color(0xFF2659A8)
                        )
                    }
                }
                if (entry.fields.isNotEmpty()) {
                    Spacer(Modifier.height(OwlexSpace.sm))
                    Text("Keys stay on this phone and go only to ${entry.name}.", style = OwlexType.Hint, color = OwlexColors.TextTertiary)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = ready, onClick = {
                val on = setOf(Mcp.CHATS) + Projects.list.value.map { "project-${it.id}" }
                Mcp.add(McpServer(entry.id, entry.name, entry.brand, entry.url, entry.command, entry.runtime, values.value.filterValues { it.isNotBlank() }, on))
                Mcp.check(entry.id)
                Toast.makeText(context, "${entry.name} added", Toast.LENGTH_SHORT).show()
                onDismiss()
                onAdded()
            }) { Text("Add", style = OwlexType.CardTitle, color = if (ready) OwlexColors.TextPrimary else OwlexColors.TextPlaceholder) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", style = OwlexType.Body, color = OwlexColors.TextSecondary) } }
    )
}

/** Any MCP server: an HTTP address with an optional key, or a command to run in Linux. */
@Composable
private fun CustomConnectorDialog(onDismiss: () -> Unit, onAdded: (String) -> Unit) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var local by remember { mutableStateOf(false) }
    var where by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    val ready = name.isNotBlank() && (if (local) where.isNotBlank() else where.startsWith("https://") || where.startsWith("http://"))
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = OwlexColors.Surface,
        icon = { BrandTile("Mcp", 48.dp) },
        title = { Text("Custom connector", style = OwlexType.CardTitle, color = OwlexColors.TextPrimary) },
        text = {
            Column {
                Field(name, { name = it }, "Name", secret = false)
                Spacer(Modifier.height(OwlexSpace.sm))
                Row(horizontalArrangement = Arrangement.spacedBy(OwlexSpace.xs)) {
                    com.owlex.ai.ui.components.Chip("Address", { local = false }, selected = !local)
                    com.owlex.ai.ui.components.Chip("Command in Linux", { local = true }, selected = local)
                }
                Spacer(Modifier.height(OwlexSpace.sm))
                Field(where, { where = it.trim() }, if (local) "npx -y some-mcp-server" else "https://example.com/mcp", secret = false)
                Spacer(Modifier.height(OwlexSpace.sm))
                if (!local) Field(key, { key = it.trim() }, "Key (optional, sent as Bearer)", secret = true)
                else Text("Node.js (npx) or uv (uvx) is installed on the first start when the command needs it.", style = OwlexType.Hint, color = OwlexColors.TextTertiary)
            }
        },
        confirmButton = {
            TextButton(enabled = ready, onClick = {
                val id = "custom-" + name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(24).ifEmpty { "server" }
                val runtime = when {
                    !local -> null
                    where.startsWith("npx") -> McpCatalog.Runtime.Node
                    where.startsWith("uvx") -> McpCatalog.Runtime.Uv
                    else -> null
                }
                val on = setOf(Mcp.CHATS) + Projects.list.value.map { "project-${it.id}" }
                Mcp.add(
                    McpServer(
                        id, name.trim(), "Mcp",
                        url = if (local) null else where, command = if (local) where else null, runtime = runtime,
                        values = if (key.isNotBlank()) mapOf("token" to key) else emptyMap(), enabledIn = on,
                        header = if (key.isNotBlank()) "Authorization" else null, prefix = if (key.isNotBlank()) "Bearer " else ""
                    )
                )
                Mcp.check(id)
                Toast.makeText(context, "${name.trim()} added", Toast.LENGTH_SHORT).show()
                onDismiss()
                onAdded(id)
            }) { Text("Add", style = OwlexType.CardTitle, color = if (ready) OwlexColors.TextPrimary else OwlexColors.TextPlaceholder) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", style = OwlexType.Body, color = OwlexColors.TextSecondary) } }
    )
}

/** One connector: state, where it is on, its tools, today's use; check, change the key, remove. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConnectorSheet(id: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val servers by Mcp.servers.collectAsState()
    val server = servers.firstOrNull { it.id == id } ?: run { onDismiss(); return }
    val projects by Projects.list.collectAsState()
    val usage by Mcp.usage.collectAsState()
    val all by Mcp.status.collectAsState()
    all.size
    val status = Mcp.statusOf(server)
    var showTools by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = OwlexRadius.SheetShape,
        containerColor = OwlexColors.Background
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = OwlexSpace.lg).padding(bottom = OwlexSpace.xxl)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BrandTile(server.brand, 52.dp, server.name)
                Spacer(Modifier.width(OwlexSpace.md))
                Column(Modifier.weight(1f)) {
                    Text(server.name, style = OwlexType.Title, color = OwlexColors.TextPrimary)
                    Text(
                        if (server.local) "Runs in your Linux · ${server.catalog?.command ?: server.command}" else server.url.orEmpty(),
                        style = OwlexType.Hint, color = OwlexColors.TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.height(OwlexSpace.md))
            // State.
            GroupCard {
                Row(Modifier.fillMaxWidth().padding(OwlexSpace.md), verticalAlignment = Alignment.CenterVertically) {
                    val (dot, line) = when (status) {
                        is Mcp.Status.Ready -> Color(0xFF34A853) to "Connected · ${status.tools.size} tools"
                        is Mcp.Status.Connecting -> Color(0xFFF2A600) to status.line
                        is Mcp.Status.Failed -> OwlexColors.Error to status.reason
                        Mcp.Status.Off -> OwlexColors.TextHint to "Not connected yet: it connects when a chat uses it"
                    }
                    if (status is Mcp.Status.Connecting) CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = dot)
                    else Box(Modifier.size(10.dp).clip(RoundedCornerShape(50)).background(dot))
                    Spacer(Modifier.width(OwlexSpace.sm))
                    // One or two lines at most: the whole error is in the install log below.
                    Text(Mcp.shortReason(line), Modifier.weight(1f), style = OwlexType.Body, color = OwlexColors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (server.id in Mcp.broken.value) "Try again" else "Check",
                        Modifier.clip(RoundedCornerShape(8.dp)).clickable { if (server.id in Mcp.broken.value) Mcp.retryBroken(server.id) else Mcp.check(server.id) }.padding(6.dp),
                        style = OwlexType.Hint, color = Color(0xFF2659A8)
                    )
                }
            }
            Mcp.failureOf(server)?.takeIf { status !is Mcp.Status.Failed }?.let { (where, why) ->
                Spacer(Modifier.height(OwlexSpace.sm))
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Iconsax.DangerBold, null, Modifier.padding(top = 2.dp).size(16.dp), tint = Color(0xFFE5A100))
                    Spacer(Modifier.width(6.dp))
                    Text("Failed in $where: ${Mcp.shortReason(why)}", style = OwlexType.Hint, color = OwlexColors.Error, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            // What installing and starting it printed: read-only, like a terminal.
            if (server.local) InstallConsole(server.id, status is Mcp.Status.Connecting)
            // Where it is on.
            Spacer(Modifier.height(OwlexSpace.lg))
            SectionLabel("Where it works")
            GroupCard {
                ScopeRow(Iconsax.MessageText, "All chats", Mcp.CHATS in server.enabledIn) { Mcp.setEnabled(server.id, Mcp.CHATS, it) }
                projects.forEach { p ->
                    RowDivider(OwlexSpace.md + 22.dp + OwlexSpace.sm)
                    val key = "project-${p.id}"
                    ScopeRow(Iconsax.Folder, p.name, key in server.enabledIn) { Mcp.setEnabled(server.id, key, it) }
                }
            }
            // Use today.
            Spacer(Modifier.height(OwlexSpace.lg))
            SectionLabel("Today")
            GroupCard {
                val u = usage[server.id] ?: Mcp.Usage()
                Row(Modifier.fillMaxWidth().padding(OwlexSpace.md)) {
                    Stat("${u.calls}", "tool calls", Modifier.weight(1f))
                    Stat("${u.errors}", "failed", Modifier.weight(1f))
                    Stat(if (u.chars > 0) "${(u.chars / 3 / 1000.0).let { if (it < 1) "<1" else String.format(Locale.US, "%.0f", it) }}k" else "0", "tokens back", Modifier.weight(1f))
                }
                if (u.last > 0) Text(
                    "Last used at ${SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(u.last))}",
                    Modifier.padding(start = OwlexSpace.md, bottom = OwlexSpace.md), style = OwlexType.Hint, color = OwlexColors.TextTertiary
                )
            }
            // Tools.
            (status as? Mcp.Status.Ready)?.let { ready ->
                Spacer(Modifier.height(OwlexSpace.lg))
                Row(Modifier.fillMaxWidth().clickable { showTools = !showTools }, verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("Tools · ${ready.tools.size}", Modifier.weight(1f))
                    Text(if (showTools) "Hide" else "Show", Modifier.padding(bottom = OwlexSpace.xs), style = OwlexType.Hint, color = Color(0xFF2659A8))
                }
                if (showTools) GroupCard {
                    ready.tools.forEachIndexed { i, t ->
                        if (i > 0) RowDivider()
                        Column(Modifier.fillMaxWidth().padding(horizontal = OwlexSpace.md, vertical = OwlexSpace.sm)) {
                            Text(t.name, style = MonoStyle, color = OwlexColors.TextPrimary)
                            if (t.description.isNotBlank()) Text(t.description.lineSequence().first().take(160), style = OwlexType.Hint, color = OwlexColors.TextTertiary)
                        }
                    }
                }
            }
            Spacer(Modifier.height(OwlexSpace.lg))
            GroupCard {
                if (server.catalog?.fields?.isNotEmpty() == true || server.header != null) {
                    SheetAction(Iconsax.Lock, "Change the key") { editing = true }
                    RowDivider(OwlexSpace.md + 22.dp + OwlexSpace.sm)
                }
                SheetAction(Iconsax.Trash, "Remove", danger = true) { removing = true }
            }
        }
    }
    if (editing) {
        val entry = server.catalog
        var value by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { editing = false },
            containerColor = OwlexColors.Surface,
            title = { Text("New key for ${server.name}", style = OwlexType.CardTitle, color = OwlexColors.TextPrimary) },
            text = { Field(value, { value = it.trim() }, entry?.fields?.firstOrNull()?.hint ?: "Key", secret = true) },
            confirmButton = {
                TextButton(enabled = value.isNotBlank(), onClick = {
                    val k = entry?.fields?.firstOrNull()?.key ?: "token"
                    Mcp.update(server.id) { it.copy(values = it.values + (k to value)) }
                    Mcp.check(server.id)
                    editing = false
                }) { Text("Save", style = OwlexType.CardTitle, color = OwlexColors.TextPrimary) }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel", style = OwlexType.Body, color = OwlexColors.TextSecondary) } }
        )
    }
    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            containerColor = OwlexColors.Surface,
            title = { Text("Remove ${server.name}?", style = OwlexType.CardTitle, color = OwlexColors.TextPrimary) },
            text = { Text("Owly will not use it anymore, and its key is deleted from this phone.", style = OwlexType.Hint, color = OwlexColors.TextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    Mcp.remove(server.id)
                    removing = false
                    Toast.makeText(context, "${server.name} removed", Toast.LENGTH_SHORT).show()
                    onDismiss()
                }) { Text("Remove", style = OwlexType.CardTitle, color = OwlexColors.Error) }
            },
            dismissButton = { TextButton(onClick = { removing = false }) { Text("Cancel", style = OwlexType.Body, color = OwlexColors.TextSecondary) } }
        )
    }
}

/**
 * The commands a local connector's install ran and what they printed, as they come. Only to
 * read: nothing can be typed here. Open by itself while it installs.
 */
@Composable
private fun InstallConsole(id: String, installing: Boolean) {
    val all by Mcp.console.collectAsState()
    val text = all[id]?.trimEnd().orEmpty()
    var open by rememberSaveable(id) { mutableStateOf(false) }
    val shown = open || installing
    if (text.isEmpty() && !installing) return
    Spacer(Modifier.height(OwlexSpace.sm))
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(enabled = !installing) { open = !open }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Iconsax.Terminal, null, Modifier.size(16.dp), tint = OwlexColors.TextTertiary)
        Spacer(Modifier.width(OwlexSpace.xs))
        Text(if (installing) "Installing · live" else "Install log", Modifier.weight(1f), style = OwlexType.Hint, color = OwlexColors.TextSecondary)
        if (text.isNotEmpty()) {
            val context = LocalContext.current
            Text(
                "Copy",
                Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                    val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("Install log", text))
                    Toast.makeText(context, "Install log copied", Toast.LENGTH_SHORT).show()
                }.padding(horizontal = 6.dp, vertical = 2.dp),
                style = OwlexType.Hint, color = Color(0xFF2659A8)
            )
            Spacer(Modifier.width(6.dp))
        }
        Text("Read only", style = OwlexType.Hint, color = OwlexColors.TextHint)
        if (!installing) {
            Spacer(Modifier.width(4.dp))
            Icon(Iconsax.ChevronDown, null, Modifier.size(14.dp).rotate(if (shown) 0f else -90f), tint = OwlexColors.TextTertiary)
        }
    }
    if (shown) {
        val scroll = rememberScrollState()
        // Follows the newest line.
        androidx.compose.runtime.LaunchedEffect(text.length) { scroll.scrollTo(scroll.maxValue) }
        val shape = RoundedCornerShape(12.dp)
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
            Box(
                Modifier.fillMaxWidth().height(220.dp).clip(shape).background(Color(0xFF141414))
                    .border(OwlexSize.Hairline, OwlexColors.Border, shape)
            ) {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(
                        text.ifEmpty { "Waiting for output…" },
                        Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = OwlexSpace.md, vertical = 10.dp),
                        style = MonoStyle.copy(fontSize = 11.sp, lineHeight = 15.sp),
                        color = Color(0xFFD6D6D6)
                    )
                }
                if (installing) CircularProgressIndicator(
                    Modifier.align(Alignment.TopEnd).padding(8.dp).size(12.dp), strokeWidth = 1.5.dp, color = Color(0xFF9A9A9A)
                )
            }
        }
    }
}

@Composable
private fun Stat(value: String, label: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = OwlexType.Title, color = OwlexColors.TextPrimary)
        Text(label, style = OwlexType.Hint, color = OwlexColors.TextTertiary)
    }
}

@Composable
private fun ScopeRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(horizontal = OwlexSpace.md, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = OwlexColors.Icon)
        Spacer(Modifier.width(OwlexSpace.sm))
        Text(title, Modifier.weight(1f), style = OwlexType.Body, color = OwlexColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Switch(
            checked = on, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = OwlexColors.Primary, checkedThumbColor = OwlexColors.OnPrimary)
        )
    }
}

@Composable
private fun SheetAction(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, danger: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = OwlexSpace.md, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = if (danger) OwlexColors.Error else OwlexColors.Icon)
        Spacer(Modifier.width(OwlexSpace.sm))
        Text(title, style = OwlexType.Body, color = if (danger) OwlexColors.Error else OwlexColors.TextPrimary)
    }
}

/**
 * From a chat's + sheet: the connectors, each with a switch for this chat (all chats) or this
 * project, and a way to the Connectors page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatConnectorsSheet(scope: String, onDismiss: () -> Unit, onManage: () -> Unit) {
    val servers by Mcp.servers.collectAsState()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = OwlexRadius.SheetShape,
        containerColor = OwlexColors.Background
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = OwlexSpace.lg).padding(bottom = OwlexSpace.xxl)) {
            Text(
                if (scope == Mcp.CHATS) "Connectors in chats" else "Connectors in this project",
                Modifier.fillMaxWidth().padding(vertical = OwlexSpace.sm),
                style = OwlexType.TopTitle, color = OwlexColors.TextPrimary, textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            if (servers.isEmpty()) {
                Text("No connectors yet.", Modifier.padding(vertical = OwlexSpace.md), style = OwlexType.Body, color = OwlexColors.TextSecondary)
            } else GroupCard {
                servers.forEachIndexed { i, s ->
                    if (i > 0) RowDivider(OwlexSpace.md + 40.dp + OwlexSpace.sm)
                    val (line, bad) = statusLine(s)
                    Row(
                        Modifier.fillMaxWidth().clickable { Mcp.setEnabled(s.id, scope, scope !in s.enabledIn) }
                            .padding(horizontal = OwlexSpace.md, vertical = OwlexSpace.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BrandTile(s.brand, name = s.name)
                        Spacer(Modifier.width(OwlexSpace.sm))
                        Column(Modifier.weight(1f)) {
                            Text(s.name, style = OwlexType.CardTitle, color = OwlexColors.TextPrimary)
                            Text(line, style = OwlexType.Hint, color = if (bad) OwlexColors.Error else OwlexColors.TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Switch(
                            checked = scope in s.enabledIn, onCheckedChange = { Mcp.setEnabled(s.id, scope, it) },
                            colors = SwitchDefaults.colors(checkedTrackColor = OwlexColors.Primary, checkedThumbColor = OwlexColors.OnPrimary)
                        )
                    }
                }
            }
            Spacer(Modifier.height(OwlexSpace.md))
            com.owlex.ai.ui.components.PrimaryButton("Manage connectors", onManage, icon = Iconsax.Plugin)
        }
    }
}
