package com.owlex.ai.ui.markdown

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.LocalOwlexPalette
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexSize
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType
import kotlinx.coroutines.delay

/**
 * Draws a Markdown reply in the Owlex style. Right-to-left text (Arabic…) lays the whole
 * reply out from the right; code always reads left to right.
 */
@Composable
fun MarkdownView(text: String, modifier: Modifier = Modifier, color: Color = OwlexColors.TextPrimary) {
    val blocks = remember(text) { MarkdownParser.parse(text) }
    val direction = if (remember(text) { isRtl(text) }) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalLayoutDirection provides direction) {
        Blocks(blocks, modifier, color)
    }
}

@Composable
private fun Blocks(blocks: List<MdBlock>, modifier: Modifier = Modifier, color: Color, depth: Int = 0) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        blocks.forEach { block -> Block(block, color, depth) }
    }
}

@Composable
private fun Block(block: MdBlock, color: Color, depth: Int) {
    when (block) {
        is MdBlock.Heading -> {
            val size = when (block.level) { 1 -> 22.sp; 2 -> 19.sp; 3 -> 17.sp; else -> 15.sp }
            Text(
                inline(block.text),
                Modifier.fillMaxWidth().padding(top = if (block.level <= 2) 6.dp else 2.dp),
                style = OwlexType.Body.copy(fontSize = size, lineHeight = size * 1.3f, fontWeight = FontWeight.Bold),
                color = color
            )
        }
        is MdBlock.Paragraph -> Text(inline(block.text), Modifier.fillMaxWidth(), style = OwlexType.Body, color = color)
        is MdBlock.Code -> CodeBlock(block.language, block.code)
        is MdBlock.Quote -> Callout.of(block)?.let { (callout, rest) -> CalloutBlock(callout, rest, color, depth) } ?: Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(OwlexColors.FillSelected))
            Spacer(Modifier.width(OwlexSpace.sm))
            Blocks(block.blocks, Modifier.weight(1f), OwlexColors.TextSecondary, depth)
        }
        is MdBlock.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            block.items.forEachIndexed { index, item ->
                Row {
                    val marker = when {
                        item.checked == true -> "☑"
                        item.checked == false -> "☐"
                        block.ordered -> "${block.start + index}."
                        else -> listOf("•", "◦", "▪")[depth % 3]
                    }
                    Text(
                        marker,
                        Modifier.width(if (block.ordered) 26.dp else 18.dp),
                        style = OwlexType.Body.copy(fontWeight = if (block.ordered) FontWeight.Bold else FontWeight.Normal),
                        color = OwlexColors.TextSecondary
                    )
                    Blocks(item.blocks, Modifier.weight(1f), color, depth + 1)
                }
            }
        }
        is MdBlock.Table -> MarkdownTable(block, color)
        MdBlock.Rule -> Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(OwlexSize.Hairline).background(OwlexColors.Border))
    }
}

/** GitHub-style alerts: a quote that opens with [!TIP], [!NOTE], [!WARNING]… */
private enum class Callout(val label: String, val color: Color) {
    Note("NOTE", Color(0xFF2F81F7)),
    Tip("TIP", Color(0xFF2DA44E)),
    Important("IMPORTANT", Color(0xFF8250DF)),
    Warning("WARNING", Color(0xFFD29922)),
    Caution("CAUTION", Color(0xFFE5484D));

    companion object {
        private val MARK = Regex("""^\s*\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\s*""", RegexOption.IGNORE_CASE)

        /** The callout and the quote's blocks without the marker, or null for a plain quote. */
        fun of(quote: MdBlock.Quote): Pair<Callout, List<MdBlock>>? {
            val first = quote.blocks.firstOrNull() as? MdBlock.Paragraph ?: return null
            val match = MARK.find(first.text) ?: return null
            val callout = entries.first { it.label == match.groupValues[1].uppercase() }
            val text = first.text.substring(match.range.last + 1).trim()
            val rest = (if (text.isEmpty()) emptyList() else listOf(MdBlock.Paragraph(text))) + quote.blocks.drop(1)
            return callout to rest
        }
    }
}

/** A colored bar on the start side, the label in that color, then the text. */
@Composable
private fun CalloutBlock(callout: Callout, blocks: List<MdBlock>, color: Color, depth: Int) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(callout.color))
        Spacer(Modifier.width(OwlexSpace.md))
        Column(Modifier.weight(1f).padding(vertical = 2.dp)) {
            Text(callout.label, style = OwlexType.Hint, color = callout.color)
            Spacer(Modifier.height(2.dp))
            Blocks(blocks, Modifier.fillMaxWidth(), color, depth)
        }
    }
}

@Composable
private fun inline(text: String) = InlineMarkdown.render(
    text,
    InlineColors(
        codeText = OwlexColors.TextPrimary,
        codeBackground = OwlexColors.FillSelected,
        link = OwlexColors.Blue
    )
)

/** A code box: language and a copy button on top, highlighted code that scrolls sideways. */
@Composable
fun CodeBlock(language: String, code: String) {
    val context = LocalContext.current
    val colors = if (LocalOwlexPalette.current.isDark) CodeColors.Dark else CodeColors.Light
    val highlighted = remember(code, language, colors) { CodeHighlighter.highlight(code, language, colors) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1500); copied = false } }
    val shape = RoundedCornerShape(14.dp)

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(OwlexColors.Fill)
                .border(OwlexSize.Hairline, OwlexColors.Border, shape)
        ) {
            DisableSelection {
                Row(
                    Modifier.fillMaxWidth().padding(start = OwlexSpace.md, end = OwlexSpace.xxs),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        language.ifBlank { "code" },
                        Modifier.weight(1f),
                        style = OwlexType.Hint,
                        color = OwlexColors.TextTertiary
                    )
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                context.getSystemService(ClipboardManager::class.java)
                                    .setPrimaryClip(ClipData.newPlainText(language.ifBlank { "code" }, code))
                                copied = true
                            }
                            .padding(horizontal = OwlexSpace.sm, vertical = OwlexSpace.xs),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            if (copied) Iconsax.TickCircleBold else Iconsax.Copy, null,
                            Modifier.size(16.dp), tint = OwlexColors.TextSecondary
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (copied) "Copied" else "Copy", style = OwlexType.Hint, color = OwlexColors.TextSecondary)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(OwlexSize.Hairline).background(OwlexColors.Border))
            // Long lines wrap inside the box: the whole line is visible without scrolling sideways.
            Text(
                highlighted,
                Modifier.fillMaxWidth().padding(OwlexSpace.md),
                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp),
                softWrap = true
            )
        }
    }
}

/** A table that scrolls sideways when wide; columns sized to their longest cell. */
@Composable
private fun MarkdownTable(table: MdBlock.Table, color: Color) {
    val columns = maxOf(table.header.size, table.rows.maxOfOrNull { it.size } ?: 0)
    val widths = (0 until columns).map { c ->
        val longest = (listOf(table.header) + table.rows).maxOf { it.getOrNull(c)?.length ?: 0 }
        (longest * 8 + 28).coerceIn(64, 260).dp
    }
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.horizontalScroll(rememberScrollState())) {
        Column(Modifier.clip(shape).border(OwlexSize.Hairline, OwlexColors.Border, shape)) {
            (listOf(table.header) + table.rows).forEachIndexed { r, row ->
                if (r > 0) Box(Modifier.width(widths.fold(0.dp) { a, b -> a + b }).height(OwlexSize.Hairline).background(OwlexColors.Border))
                Row(Modifier.background(if (r == 0) OwlexColors.Fill else Color.Transparent)) {
                    for (c in 0 until columns) {
                        val align = when (table.aligns.getOrNull(c)) {
                            Align.Center -> TextAlign.Center
                            Align.End -> TextAlign.End
                            else -> TextAlign.Start
                        }
                        Text(
                            inline(row.getOrNull(c).orEmpty()),
                            Modifier.width(widths[c]).padding(horizontal = OwlexSpace.sm, vertical = OwlexSpace.xs),
                            style = OwlexType.Body.copy(fontWeight = if (r == 0) FontWeight.Bold else FontWeight.Normal, textAlign = align),
                            color = color
                        )
                    }
                }
            }
        }
    }
}

/**
 * Whether most letters are right-to-left (Arabic, Hebrew…), outside code. Counting rather
 * than looking at the first letter keeps an Arabic reply that opens with an English word
 * laid out from the right.
 */
private fun isRtl(text: String): Boolean {
    var rtl = 0
    var ltr = 0
    var inCode = false
    for (line in text.lineSequence()) {
        if (line.trimStart().startsWith("```")) { inCode = !inCode; continue }
        if (inCode) continue
        for (c in line) {
            when (Character.getDirectionality(c)) {
                Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> rtl++
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> ltr++
            }
        }
        if (rtl + ltr > 600) break
    }
    return rtl > ltr
}
