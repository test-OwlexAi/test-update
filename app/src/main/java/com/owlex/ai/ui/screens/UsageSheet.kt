package com.owlex.ai.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.owlex.ai.llm.ChatController
import com.owlex.ai.llm.Gemini
import com.owlex.ai.llm.Quota
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexRadius
import com.owlex.ai.ui.theme.OwlexSize
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val Blue = Color(0xFF2F7BE0)
private val BlueTrack = Color(0xFFCFE0F7)
private val GreyTrack = Color(0xFFEAEAE7)
private val partColors = listOf(Color(0xFF2F7BE0), Color(0xFFE8693A), Color(0xFF2BB07F), Color(0xFF8A8A88), Color(0xFF8E5BD6), Color(0xFFC8C8C2))

/** How much of today's free requests the model has used, 0 to 1. */
private fun todayShare(modelId: String): Float =
    Quota.usedToday(modelId).toFloat() / Quota.dailyOf(modelId).coerceAtLeast(1)

/**
 * The small ring in the chat's top bar: how much of today's free requests of the chosen
 * model is used. A tap opens the usage sheet.
 */
@Composable
fun UsageRing(model: Gemini.Model?, onClick: () -> Unit) {
    val tick by Quota.changes.collectAsState()
    val share = remember(model?.id, tick) { model?.let { todayShare(it.id) } ?: 0f }
    Box(
        Modifier.size(OwlexSize.RoundButton).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(22.dp)) {
            val stroke = 2.6.dp.toPx()
            val inset = stroke / 2
            val box = Size(size.width - stroke, size.height - stroke)
            drawArc(Color(0xFFC6C6C3), 0f, 360f, false, Offset(inset, inset), box, style = Stroke(stroke))
            val sweep = (share.coerceIn(0f, 1f) * 360f).coerceAtLeast(if (share > 0f) 12f else 0f)
            if (sweep > 0f) drawArc(Blue, -90f, sweep, false, Offset(inset, inset), box, style = Stroke(stroke, cap = StrokeCap.Round))
        }
    }
}

private val timeFormat = SimpleDateFormat("HH:mm", Locale.US)
private val dayTimeFormat = SimpleDateFormat("EEE HH:mm", Locale.US)

private fun tokensText(n: Long): String = when {
    n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1_000_000.0).replace(".0M", "M")
    n >= 1000 -> String.format(Locale.US, "%.1fk", n / 1000.0).replace(".0k", "k")
    else -> n.toString()
}

private fun percent(share: Float) = "${(share * 100).roundToInt()}% used"

/** "Resets at 09:00", or with the day when it is not today. */
private fun resetsText(at: Long): String {
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = at }
    val sameDay = now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR) && now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
    return if (sameDay) "Resets at ${timeFormat.format(Date(at))}" else "Resets ${dayTimeFormat.format(Date(at))}"
}

/** Whether today's requests last until the reset at this pace. */
private fun paceText(modelId: String, name: String): String {
    val used = Quota.usedToday(modelId)
    val limit = Quota.dailyOf(modelId)
    val reset = Quota.resetAt()
    val start = reset - 86_400_000L
    val now = System.currentTimeMillis()
    val elapsed = (now - start).coerceAtLeast(1)
    if (used >= limit) return "Today's free requests for $name are used up. They come back ${resetsText(reset).removePrefix("Resets ")}."
    if (used == 0) return "Nothing used yet today. You have all of $name's $limit free requests."
    val runsOutAt = start + (elapsed.toDouble() * limit / used).toLong()
    return if (runsOutAt >= reset) "On track. You should reach the next reset with room to spare."
    else "At this pace, $name's free requests run out around ${timeFormat.format(Date(runsOutAt))}."
}

/**
 * The usage sheet: how full the next request is (the context window, by part), and how
 * much of Google's free limits are used: today's requests, this minute's requests and
 * tokens, each model's day, and the limits hit lately.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageSheet(chat: ChatController?, model: Gemini.Model?, onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var refresh by remember { mutableIntStateOf(0) }
    val tick by Quota.changes.collectAsState()
    // This minute's numbers move by themselves.
    LaunchedEffect(Unit) { while (true) { delay(1000); refresh++ } }
    val modelId = model?.id
    val name = model?.name?.removePrefix("Gemini ") ?: "this model"

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        shape = RoundedCornerShape(topStart = 44.dp, topEnd = 44.dp),
        containerColor = OwlexColors.Background,
        scrimColor = OwlexColors.Scrim,
        dragHandle = {
            Box(
                Modifier.padding(top = OwlexSpace.sm, bottom = OwlexSpace.xs).size(44.dp, 5.dp)
                    .clip(OwlexRadius.PillShape).background(OwlexColors.FillSelected)
            )
        }
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = OwlexSpace.lg, vertical = OwlexSpace.xs), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onDismiss), contentAlignment = Alignment.Center) {
                    Icon(Iconsax.Add, "Close", Modifier.size(28.dp).rotate(45f), tint = OwlexColors.TextPrimary)
                }
                Text("Usage", Modifier.weight(1f), style = OwlexType.TopTitle, color = OwlexColors.TextPrimary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                Box(Modifier.size(40.dp).clip(CircleShape).clickable { refresh++ }, contentAlignment = Alignment.Center) {
                    Icon(Iconsax.Refresh, "Refresh", Modifier.size(24.dp), tint = OwlexColors.TextPrimary)
                }
            }

            // Read again on refresh and when counts change.
            val (parts, sizes) = remember(chat, modelId, refresh / 5, tick) { chat?.contextUsage(modelId) ?: (emptyList<ChatController.ContextPart>() to emptyList<ChatController.MessageSize>()) }
            val window = modelId?.let { Quota.contextOf(it) } ?: 1_048_576
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = OwlexSpace.lg).navigationBarsPadding()
            ) {
                // ---- Context ----
                Label("Context")
                var open by remember { mutableStateOf(false) }
                val sent = parts.filter { it.sent }
                val used = sent.sumOf { it.tokens }
                Card {
                    Row(
                        Modifier.fillMaxWidth().clickable { open = !open },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Context window", Modifier.weight(1f), style = OwlexType.CardTitle, color = OwlexColors.TextPrimary)
                        Text(percent(used.toFloat() / window), style = OwlexType.Hint, color = OwlexColors.TextSecondary)
                        Spacer(Modifier.width(OwlexSpace.sm))
                        Icon(Iconsax.ChevronDown, null, Modifier.size(20.dp).rotate(if (open) 180f else 0f), tint = OwlexColors.TextSecondary)
                    }
                    Spacer(Modifier.height(OwlexSpace.sm))
                    // The bar: each part in its colour.
                    Canvas(Modifier.fillMaxWidth().height(10.dp).clip(OwlexRadius.PillShape)) {
                        drawRect(GreyTrack)
                        var x = 0f
                        sent.forEachIndexed { i, p ->
                            val w = size.width * p.tokens / window
                            val shown = if (p.tokens > 0) maxOf(w, 2.dp.toPx()) else 0f
                            drawRect(partColors[i % partColors.size], Offset(x, 0f), Size(shown, size.height))
                            x += shown
                        }
                    }
                    Spacer(Modifier.height(OwlexSpace.sm))
                    Text("${tokensText(used.toLong())} of ${tokensText(window.toLong())} tokens", style = OwlexType.Hint, color = OwlexColors.TextSecondary)
                    AnimatedVisibility(open) {
                        Column {
                            Spacer(Modifier.height(OwlexSpace.md))
                            Box(Modifier.fillMaxWidth().height(OwlexSize.Hairline).background(OwlexColors.Divider))
                            Spacer(Modifier.height(OwlexSpace.sm))
                            parts.forEachIndexed { i, p ->
                                PartRow(
                                    color = if (p.sent) partColors[i % partColors.size] else Color(0xFFD9D9D4),
                                    label = p.label, tokens = p.tokens.toLong(),
                                    share = if (p.sent) "${String.format(Locale.US, "%.1f", p.tokens * 100f / window)}%" else "—"
                                )
                            }
                            PartRow(Color(0xFFEFEFEC), "Free space", (window - used).toLong().coerceAtLeast(0), "${String.format(Locale.US, "%.1f", (window - used) * 100f / window)}%")
                            Spacer(Modifier.height(OwlexSpace.sm))
                            Box(Modifier.fillMaxWidth().height(OwlexSize.Hairline).background(OwlexColors.Divider))
                            var listOpen by remember { mutableStateOf(false) }
                            var all by remember { mutableStateOf(false) }
                            Row(
                                Modifier.fillMaxWidth().clickable { listOpen = !listOpen }.padding(vertical = OwlexSpace.md),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Messages", style = OwlexType.CardTitle, color = OwlexColors.TextPrimary)
                                Spacer(Modifier.width(OwlexSpace.sm))
                                Box(Modifier.clip(OwlexRadius.PillShape).background(OwlexColors.Fill).padding(horizontal = 10.dp, vertical = 3.dp)) {
                                    Text(sizes.size.toString(), style = OwlexType.Badge, color = OwlexColors.TextSecondary)
                                }
                                Spacer(Modifier.weight(1f))
                                Text(tokensText(sizes.sumOf { it.tokens }.toLong()), style = OwlexType.Hint, color = OwlexColors.TextSecondary)
                                Spacer(Modifier.width(OwlexSpace.sm))
                                Icon(Iconsax.ChevronDown, null, Modifier.size(20.dp).rotate(if (listOpen) 180f else -90f), tint = OwlexColors.TextSecondary)
                            }
                            if (listOpen) {
                                (if (all) sizes else sizes.take(12)).forEach { m ->
                                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                        Text(m.label, Modifier.weight(1f), style = OwlexType.Label, color = OwlexColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Spacer(Modifier.width(OwlexSpace.sm))
                                        Text(tokensText(m.tokens.toLong()), style = OwlexType.Label, color = OwlexColors.TextSecondary)
                                    }
                                }
                                if (!all && sizes.size > 12) {
                                    Text(
                                        "Show ${sizes.size - 12} more",
                                        Modifier.clickable { all = true }.padding(vertical = OwlexSpace.sm),
                                        style = OwlexType.Hint, color = Color(0xFF2659A8)
                                    )
                                }
                            }
                        }
                    }
                }

                if (modelId == null) {
                    Spacer(Modifier.height(OwlexSpace.lg))
                    Text("Pick a model to see its free limits.", style = OwlexType.Body, color = OwlexColors.TextSecondary)
                    Spacer(Modifier.height(OwlexSpace.xxl))
                    return@Column
                }
                val limits = Quota.limitsOf(modelId)
                val usedToday = remember(modelId, tick, refresh / 5) { Quota.usedToday(modelId) }
                val tokensToday = remember(modelId, tick, refresh / 5) { Quota.tokensToday(modelId) }
                val minute = remember(modelId, tick, refresh) { Quota.minute(modelId) }
                val reset = remember(refresh / 30) { Quota.resetAt() }

                Spacer(Modifier.height(OwlexSpace.lg))
                Text(remember(modelId, tick, refresh / 30) { paceText(modelId, name) }, style = OwlexType.Body, color = OwlexColors.TextPrimary)

                // ---- Today ----
                Label("Free tier · $name")
                val daily = Quota.dailyOf(modelId)
                val keyCount = com.owlex.ai.llm.Gemini.keys().size
                LimitCard(
                    if (keyCount > 1) "Today's requests · $keyCount keys" else "Today's requests", usedToday.toFloat() / daily,
                    "$usedToday of $daily · ${tokensText(tokensToday)} tokens · ${resetsText(reset)}"
                )

                // ---- This minute ----
                Label("Per-minute limits")
                val secondsLeft = minute.freeAt?.let { ((it - System.currentTimeMillis()) / 1000).coerceAtLeast(0) }
                val again = secondsLeft?.let { "Frees up in $it s" } ?: "Nothing sent in the last minute"
                LimitCard("Requests", minute.requests.toFloat() / limits.rpm, "${minute.requests} of ${limits.rpm} · $again")
                Spacer(Modifier.height(OwlexSpace.md))
                LimitCard("Tokens", minute.tokens.toFloat() / limits.tpm, "${tokensText(minute.tokens.toLong())} of ${tokensText(limits.tpm.toLong())} · $again")

                // ---- Connectors ----
                val connectors by com.owlex.ai.mcp.Mcp.servers.collectAsState()
                val connectorUse by com.owlex.ai.mcp.Mcp.usage.collectAsState()
                if (connectors.isNotEmpty()) {
                    Spacer(Modifier.height(OwlexSpace.lg))
                    Card {
                        Text("Connectors today", style = OwlexType.CardTitle, color = OwlexColors.TextPrimary)
                        Spacer(Modifier.height(OwlexSpace.sm))
                        connectors.forEach { c ->
                            val u = connectorUse[c.id]
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                BrandTile(c.brand, 28.dp, c.name)
                                Spacer(Modifier.width(OwlexSpace.sm))
                                Text(c.name, Modifier.weight(1f), style = OwlexType.Label, color = OwlexColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (u == null || u.calls == 0) "Not used" else "${u.calls} call${if (u.calls == 1) "" else "s"}${if (u.errors > 0) " · ${u.errors} failed" else ""}",
                                    style = OwlexType.Label, color = if ((u?.errors ?: 0) > 0) OwlexColors.Error else OwlexColors.TextSecondary
                                )
                            }
                        }
                    }
                }

                // ---- By model ----
                Spacer(Modifier.height(OwlexSpace.lg))
                var byModel by remember { mutableStateOf(false) }
                val models = remember(tick, refresh / 5) { Quota.modelsToday() }
                Card {
                    Row(Modifier.fillMaxWidth().clickable { byModel = !byModel }, verticalAlignment = Alignment.CenterVertically) {
                        Text("Usage by model", Modifier.weight(1f), style = OwlexType.CardTitle, color = OwlexColors.TextPrimary)
                        Icon(Iconsax.ChevronDown, null, Modifier.size(20.dp).rotate(if (byModel) 180f else 0f), tint = OwlexColors.TextSecondary)
                    }
                    AnimatedVisibility(byModel) {
                        Column(Modifier.padding(top = OwlexSpace.md)) {
                            if (models.isEmpty()) Text("No requests yet today.", style = OwlexType.Label, color = OwlexColors.TextSecondary)
                            models.entries.sortedByDescending { it.value }.forEach { (id, n) ->
                                val rpd = Quota.dailyOf(id)
                                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                    Text(id.removePrefix("models/"), Modifier.weight(1f), style = OwlexType.Label, color = OwlexColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("$n of $rpd", style = OwlexType.Label, color = OwlexColors.TextSecondary)
                                }
                                Bar(n.toFloat() / rpd, height = 6)
                                Spacer(Modifier.height(OwlexSpace.xs))
                            }
                        }
                    }
                }

                // ---- Limits hit ----
                Label("Limits reached")
                val hits = remember(tick, refresh / 5) { Quota.hits().reversed() }
                Card {
                    if (hits.isEmpty()) {
                        Text("No limits reached", style = OwlexType.CardTitle, color = OwlexColors.TextPrimary)
                        Text(
                            "When Google stops or slows a request for a limit, it shows up here with when it was.",
                            style = OwlexType.Body, color = OwlexColors.TextSecondary
                        )
                    } else hits.take(8).forEach { h ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(h.what, style = OwlexType.CardTitle, color = OwlexColors.TextPrimary)
                                Text(h.modelId.removePrefix("models/"), style = OwlexType.Hint, color = OwlexColors.TextTertiary)
                            }
                            Text(timeFormat.format(Date(h.at)), style = OwlexType.Label, color = OwlexColors.TextSecondary)
                        }
                    }
                }
                Spacer(Modifier.height(OwlexSpace.xxl))
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, Modifier.padding(start = OwlexSpace.lg, top = OwlexSpace.lg, bottom = OwlexSpace.md), style = OwlexType.Hint, color = OwlexColors.TextSecondary)
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(OwlexRadius.Card)).background(OwlexColors.Surface)
            .padding(horizontal = OwlexSpace.lg, vertical = OwlexSpace.lg),
        verticalArrangement = Arrangement.Top
    ) { content() }
}

@Composable
private fun Bar(share: Float, height: Int = 10) {
    Canvas(Modifier.fillMaxWidth().height(height.dp).clip(OwlexRadius.PillShape)) {
        drawRect(BlueTrack)
        val w = size.width * share.coerceIn(0f, 1f)
        if (w > 0f) drawRoundRect(Blue, size = Size(maxOf(w, size.height), size.height), cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2))
    }
}

@Composable
private fun LimitCard(title: String, share: Float, footer: String) {
    Card {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = OwlexType.CardTitle, color = OwlexColors.TextPrimary)
            Text(percent(share), style = OwlexType.Hint, color = OwlexColors.TextSecondary)
        }
        Spacer(Modifier.height(OwlexSpace.md))
        Bar(share)
        Spacer(Modifier.height(OwlexSpace.md))
        Text(footer, style = OwlexType.Hint, color = OwlexColors.TextSecondary)
    }
}

@Composable
private fun PartRow(color: Color, label: String, tokens: Long, share: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(OwlexSpace.sm))
        Text(label, Modifier.weight(1f), style = OwlexType.Hint, color = OwlexColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(tokensText(tokens), style = OwlexType.Hint, color = OwlexColors.TextSecondary)
        Box(Modifier.width(72.dp), contentAlignment = Alignment.CenterEnd) {
            Text(share, style = OwlexType.Hint, color = OwlexColors.TextSecondary)
        }
    }
}
