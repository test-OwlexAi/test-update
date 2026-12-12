package com.owlex.ai.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.owlex.ai.llm.Permissions
import com.owlex.ai.mcp.Mcp
import com.owlex.ai.ui.components.GroupCard
import com.owlex.ai.ui.components.RowDivider
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType

/**
 * What Owly may do here without asking: use connectors, edit files, run commands. Each is
 * Ask, Allow or Deny, for all chats or for this project.
 */
@Composable
internal fun PermissionsGroup(scope: String) {
    val version by Permissions.version.collectAsState()
    version
    var open by rememberSaveable { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (open) 180f else 0f, label = "chevron")
    Spacer(Modifier.height(OwlexSpace.md))
    GroupCard {
        // The card itself: a tap opens the three permissions.
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = OwlexSpace.md, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Iconsax.Lock, null, Modifier.size(22.dp), tint = OwlexColors.Icon)
            Spacer(Modifier.width(OwlexSpace.sm))
            Column(Modifier.weight(1f)) {
                Text("Permissions", style = OwlexType.Body, color = OwlexColors.TextPrimary)
                Text(
                    Permissions.Kind.entries.joinToString(" · ") { k ->
                        k.label.substringAfter(' ').replaceFirstChar { it.uppercase() } + ": " + when (Permissions.mode(scope, k)) {
                            Permissions.Mode.Ask -> "ask"; Permissions.Mode.Allow -> "allow"; Permissions.Mode.Deny -> "deny"
                        }
                    },
                    style = OwlexType.Hint, color = OwlexColors.TextTertiary, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
            Icon(Iconsax.ChevronDown, if (open) "Close" else "Open", Modifier.size(18.dp).rotate(rotation), tint = OwlexColors.IconMuted)
        }
        AnimatedVisibility(open) {
            Column {
                Text(
                    if (scope == Mcp.CHATS) "For all your chats" else "For this project",
                    Modifier.padding(horizontal = OwlexSpace.md).padding(bottom = 4.dp),
                    style = OwlexType.Hint, color = OwlexColors.TextHint
                )
                Permissions.Kind.entries.forEach { kind ->
                    RowDivider()
                    val mode = Permissions.mode(scope, kind)
                    Column(Modifier.fillMaxWidth().padding(horizontal = OwlexSpace.md, vertical = OwlexSpace.sm)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                when (kind) {
                                    Permissions.Kind.Connectors -> Iconsax.Plugin
                                    Permissions.Kind.Edits -> Iconsax.Document
                                    Permissions.Kind.Commands -> Iconsax.Terminal
                                },
                                null, Modifier.size(20.dp), tint = OwlexColors.Icon
                            )
                            Spacer(Modifier.width(OwlexSpace.sm))
                            Column(Modifier.weight(1f)) {
                                Text(kind.label, style = OwlexType.CardTitle, color = OwlexColors.TextPrimary)
                                Text(mode.hint, style = OwlexType.Hint, color = OwlexColors.TextTertiary)
                            }
                        }
                        Spacer(Modifier.height(OwlexSpace.xs))
                        ModeSwitch(mode) { Permissions.setMode(scope, kind, it) }
                    }
                }
                val allowed = Permissions.tools(scope)
                if (allowed.isNotEmpty()) {
                    RowDivider()
                    Row(
                        Modifier.fillMaxWidth().clickable { Permissions.forgetTools(scope) }.padding(horizontal = OwlexSpace.md, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${allowed.size} tool${if (allowed.size == 1) "" else "s"} always allowed",
                            Modifier.weight(1f), style = OwlexType.Body, color = OwlexColors.TextSecondary
                        )
                        Text("Ask again", style = OwlexType.Hint, color = OwlexColors.Error)
                    }
                }
            }
        }
    }
}

/** Ask · Allow · Deny, as one segmented row. */
@Composable
private fun ModeSwitch(mode: Permissions.Mode, onPick: (Permissions.Mode) -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(OwlexColors.Fill).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Permissions.Mode.entries.forEach { m ->
            val on = m == mode
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                    .background(if (on) OwlexColors.Surface else OwlexColors.Fill)
                    .clickable { onPick(m) }.padding(vertical = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    when (m) { Permissions.Mode.Ask -> "Ask"; Permissions.Mode.Allow -> "Allow"; Permissions.Mode.Deny -> "Deny" },
                    style = OwlexType.Label,
                    color = when { !on -> OwlexColors.TextTertiary; m == Permissions.Mode.Deny -> OwlexColors.Error; else -> OwlexColors.TextPrimary }
                )
            }
        }
    }
}

/** Under the permissions: may Owly suggest adding connectors that need no key? */
@Composable
internal fun SuggestConnectorsGroup(scope: String) {
    val version by Permissions.version.collectAsState()
    version
    val on = Permissions.suggestsConnectors(scope)
    Spacer(Modifier.height(OwlexSpace.md))
    GroupCard {
        Row(
            Modifier.fillMaxWidth().clickable { Permissions.setSuggestsConnectors(scope, !on) }.padding(horizontal = OwlexSpace.md, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Iconsax.Plugin, null, Modifier.size(22.dp), tint = OwlexColors.Icon)
            Spacer(Modifier.width(OwlexSpace.sm))
            Column(Modifier.weight(1f)) {
                Text("Suggest connectors", style = OwlexType.Body, color = OwlexColors.TextPrimary)
                Text(
                    "Owly may ask to add a connector that needs no key when a task needs it",
                    style = OwlexType.Hint, color = OwlexColors.TextTertiary
                )
            }
            Spacer(Modifier.width(OwlexSpace.sm))
            androidx.compose.material3.Switch(
                checked = on,
                onCheckedChange = { Permissions.setSuggestsConnectors(scope, it) },
                colors = androidx.compose.material3.SwitchDefaults.colors(
                    checkedThumbColor = OwlexColors.OnPrimary,
                    checkedTrackColor = OwlexColors.Primary,
                    uncheckedThumbColor = OwlexColors.IconMuted,
                    uncheckedTrackColor = OwlexColors.Fill,
                    uncheckedBorderColor = OwlexColors.Border
                )
            )
        }
    }
}
