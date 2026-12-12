package com.owlex.ai.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.owlex.ai.ide.Language
import com.owlex.ai.ide.Languages
import com.owlex.ai.ui.markdown.CodeColors
import com.owlex.ai.ui.markdown.CodeHighlighter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// ---------------------------------------------------------------------------------------
// The colours of a dark code editor (the Dark+ look).
// ---------------------------------------------------------------------------------------

object Ide {
    val Editor = Color(0xFF1E1E1E)
    val SideBar = Color(0xFF252526)
    val TitleBar = Color(0xFF323233)
    val TabInactive = Color(0xFF2D2D2D)
    val TabBorder = Color(0xFF252526)
    val Accent = Color(0xFF007ACC)
    val AccentBright = Color(0xFF0078D4)
    val StatusBar = Color(0xFF007ACC)
    val Border = Color(0xFF3C3C3C)
    val Text = Color(0xFFD4D4D4)
    val TextBright = Color(0xFFFFFFFF)
    val TextDim = Color(0xFFCCCCCC)
    val TextMuted = Color(0xFF8B8B8B)
    val LineNumber = Color(0xFF858585)
    val LineNumberActive = Color(0xFFC6C6C6)
    val LineHighlight = Color(0x0FFFFFFF)
    val Selection = Color(0xFF264F78)
    val Hover = Color(0xFF2A2D2E)
    val ListActive = Color(0xFF04395E)
    val Widget = Color(0xFF252526)
    val WidgetBorder = Color(0xFF454545)
    val Input = Color(0xFF3C3C3C)
    val MatchHighlight = Color(0xFF00B7FF)
    val FindMatch = Color(0xFF515C6A)
    val FindOther = Color(0x55EA5C00)
    val Bracket = Color(0x40888888)
    val Green = Color(0xFF89D185)
    val Modified = Color(0xFFE2C08D)

    val Code = CodeColors(
        text = Color(0xFFD4D4D4), keyword = Color(0xFF569CD6), string = Color(0xFFCE9178),
        number = Color(0xFFB5CEA8), comment = Color(0xFF6A9955), function = Color(0xFFDCDCAA),
        type = Color(0xFF4EC9B0)
    )
    val Mono = FontFamily.Monospace
}

// ---------------------------------------------------------------------------------------
// An open file
// ---------------------------------------------------------------------------------------

enum class SuggestionKind { Keyword, Snippet, Function, Word }

data class Suggestion(val label: String, val kind: SuggestionKind, val insert: String, val detail: String)

/** A file open in a tab: its text, what is saved, and its own undo. */
class Doc(val path: String, val file: File, text: String, val kind: com.owlex.ai.files.FileKind = com.owlex.ai.files.FileKind.Text) {
    val name: String get() = path.substringAfterLast('/')
    val language: Language = Languages.of(name)
    var value by mutableStateOf(TextFieldValue(text))
    var saved by mutableStateOf(text)
    var loadedAt = file.lastModified()
    val dirty: Boolean get() = value.text != saved
    /** Lines (from 0) Owly just added: marked green for a while. */
    var changed by mutableStateOf<Set<Int>>(emptySet())

    /** Suggestions for the word being typed, and the word. */
    var suggestions by mutableStateOf<List<Suggestion>>(emptyList())
    var prefix = ""
    var selected by mutableIntStateOf(0)
    var words: Set<String> = emptySet()

    private val undo = ArrayList<TextFieldValue>()
    private val redo = ArrayList<TextFieldValue>()
    private var lastPush = 0L

    val unit: String get() = " ".repeat(language.indent)

    /** Changes the text, keeping undo steps of about a second of typing each. */
    fun change(new: TextFieldValue, step: Boolean = false) {
        val old = value
        if (new.text != old.text) {
            val now = SystemClock.uptimeMillis()
            if (step || undo.isEmpty() || now - lastPush > 900) {
                undo += old
                if (undo.size > 300) undo.removeAt(0)
            }
            lastPush = now
            redo.clear()
        }
        value = new
    }

    fun undo() {
        if (undo.isEmpty()) return
        redo += value
        value = undo.removeAt(undo.lastIndex)
        lastPush = 0
        suggestions = emptyList()
    }

    fun redo() {
        if (redo.isEmpty()) return
        undo += value
        value = redo.removeAt(redo.lastIndex)
        lastPush = 0
    }
}

// ---------------------------------------------------------------------------------------
// Editing helpers (also used by the key bar)
// ---------------------------------------------------------------------------------------

private fun isWord(c: Char, language: Language) = c.isLetterOrDigit() || c in language.extraWordChars

private val pairs = mapOf('(' to ')', '[' to ']', '{' to '}', '"' to '"', '\'' to '\'', '`' to '`')

/** Puts [text] where the cursor is (over a selection); [cursorBack] moves it back. */
fun Doc.insert(text: String, cursorBack: Int = 0) {
    val v = value
    val start = minOf(v.selection.start, v.selection.end)
    val end = maxOf(v.selection.start, v.selection.end)
    val t = v.text.substring(0, start) + text + v.text.substring(end)
    val at = start + text.length - cursorBack
    change(TextFieldValue(t, TextRange(at)), step = true)
}

/** Types a key from the bar: brackets and quotes come in pairs, as on the keyboard. */
fun Doc.typeKey(key: String) {
    val v = value
    val c = key.singleOrNull()
    val close = c?.let { pairs[it] }
    if (c != null && close != null && v.selection.collapsed) {
        val next = v.text.getOrNull(v.selection.start)
        if (c == close && next == c) { moveTo(v.selection.start + 1); return }
        if (next == null || next.isWhitespace() || next in ")]};,") { insert("$c$close", 1); return }
    }
    if (c != null && c in ")]}" && v.selection.collapsed && v.text.getOrNull(v.selection.start) == c) { moveTo(v.selection.start + 1); return }
    insert(key)
}

fun Doc.moveTo(offset: Int, extend: Boolean = false) {
    val v = value
    val o = offset.coerceIn(0, v.text.length)
    value = v.copy(selection = if (extend) TextRange(v.selection.start, o) else TextRange(o), composition = null)
    suggestions = emptyList()
}

private fun lineStartOf(text: String, offset: Int) = text.lastIndexOf('\n', (offset - 1).coerceAtLeast(-1)).let { if (offset == 0) 0 else it + 1 }
private fun lineEndOf(text: String, offset: Int) = text.indexOf('\n', offset).let { if (it < 0) text.length else it }

/** Arrow keys: by a character, or a line keeping the column. */
fun Doc.arrow(dx: Int, dy: Int) {
    val text = value.text
    val at = value.selection.end
    if (dx != 0) { moveTo(at + dx); return }
    val start = lineStartOf(text, at)
    val column = at - start
    if (dy < 0) {
        if (start == 0) { moveTo(0); return }
        val prevStart = lineStartOf(text, start - 1)
        moveTo(minOf(prevStart + column, start - 1))
    } else {
        val end = lineEndOf(text, at)
        if (end >= text.length) { moveTo(text.length); return }
        val nextEnd = lineEndOf(text, end + 1)
        moveTo(minOf(end + 1 + column, nextEnd))
    }
}

/** Home goes to the first non-space of the line (again: to its very start); End to its end. */
fun Doc.home() {
    val text = value.text
    val at = value.selection.end
    val start = lineStartOf(text, at)
    var first = start
    while (first < text.length && (text[first] == ' ' || text[first] == '\t')) first++
    moveTo(if (at == first) start else first)
}

fun Doc.end() = moveTo(lineEndOf(value.text, value.selection.end))

/** Tab: takes the first suggestion if there are some, else indents. */
fun Doc.tab() {
    if (suggestions.isNotEmpty()) { accept(suggestions[selected.coerceIn(0, suggestions.lastIndex)]); return }
    insert(unit)
}

/** The current line, or the selected ones, as comments (or back). */
fun Doc.toggleComment() {
    val mark = when (language.id) {
        "python", "shell", "ruby", "yaml", "toml", "perl", "r" -> "#"
        "sql", "lua" -> "--"
        "html", "xml", "markdown", "css", "json", "plaintext" -> return
        else -> "//"
    }
    val text = value.text
    val from = lineStartOf(text, minOf(value.selection.start, value.selection.end))
    val to = lineEndOf(text, maxOf(value.selection.start, value.selection.end))
    val lines = text.substring(from, to).split('\n')
    val all = lines.filter { it.isNotBlank() }.all { it.trimStart().startsWith(mark) }
    val changed = lines.joinToString("\n") { line ->
        if (line.isBlank()) line
        else if (all) line.replaceFirst(Regex("^(\\s*)" + Regex.escape(mark) + " ?"), "$1")
        else {
            val indent = line.length - line.trimStart().length
            line.substring(0, indent) + "$mark " + line.substring(indent)
        }
    }
    change(TextFieldValue(text.substring(0, from) + changed + text.substring(to), TextRange(from + changed.length)), step = true)
}

/** Writes the chosen suggestion over the word being typed; snippets get the line's indent. */
fun Doc.accept(s: Suggestion) {
    val v = value
    val at = v.selection.end
    val from = (at - prefix.length).coerceAtLeast(0)
    val lineStart = lineStartOf(v.text, from)
    val indent = v.text.substring(lineStart, from).takeWhile { it == ' ' || it == '\t' }
    var body = s.insert.replace("\t", unit).replace("\n", "\n$indent")
    var cursor = body.indexOf("\$0")
    if (cursor >= 0) body = body.replaceFirst("\$0", "") else cursor = body.length
    val t = v.text.substring(0, from) + body + v.text.substring(at)
    change(TextFieldValue(t, TextRange(from + cursor)), step = true)
    suggestions = emptyList()
}

/**
 * What typing does besides putting the character: a bracket or quote brings its pair,
 * typing the closing one steps over it, Enter keeps the indent (and adds one after an
 * opening bracket or a ':' block), and Backspace on an empty pair removes both.
 */
private fun smart(doc: Doc, old: TextFieldValue, new: TextFieldValue): TextFieldValue {
    val o = old.text
    val n = new.text
    if (!new.selection.collapsed || !old.selection.collapsed) return new
    val at = new.selection.start
    // One character typed at the cursor.
    if (n.length == o.length + 1 && at >= 1 && old.selection.start == at - 1 && n.regionMatches(0, o, 0, at - 1) && n.regionMatches(at, o, at - 1, o.length - at + 1)) {
        val c = n[at - 1]
        val next = n.getOrNull(at)
        when (c) {
            '\n' -> {
                val lineStart = lineStartOf(n, at - 1)
                val line = n.substring(lineStart, at - 1)
                val indent = line.takeWhile { it == ' ' || it == '\t' }
                val trimmed = line.trimEnd()
                val opens = trimmed.endsWith("{") || trimmed.endsWith("[") || trimmed.endsWith("(") ||
                    (doc.language.colonBlocks && trimmed.endsWith(":")) ||
                    (doc.language.id == "html" && Regex("<([a-zA-Z][\\w-]*)[^>]*>$").containsMatchIn(trimmed) && !trimmed.endsWith("/>") &&
                        !Regex("</[^>]+>$").containsMatchIn(trimmed))
                val inner = if (opens) indent + doc.unit else indent
                val closing = next != null && next in ")]}" && trimmed.isNotEmpty() && trimmed.last() in "([{"
                val insert = if (closing) "$inner\n$indent" else inner
                val t = n.substring(0, at) + insert + n.substring(at)
                return TextFieldValue(t, TextRange(at + inner.length))
            }
            '(', '[', '{', '"', '\'', '`' -> {
                val close = pairs.getValue(c)
                val before = n.getOrNull(at - 2)
                // Typing over the closing quote.
                if ((c == '"' || c == '\'' || c == '`') && o.getOrNull(at - 1) == c) {
                    return TextFieldValue(o, TextRange(at))
                }
                val quote = c == '"' || c == '\'' || c == '`'
                val okNext = next == null || next.isWhitespace() || next in ")]};,:"
                val okBefore = !quote || before == null || !isWord(before, doc.language)
                if (okNext && okBefore) return TextFieldValue(n.substring(0, at) + close + n.substring(at), TextRange(at))
            }
            ')', ']', '}' -> {
                if (o.getOrNull(at - 1) == c) return TextFieldValue(o, TextRange(at))
                // A closing brace on a line of its own goes back one indent.
                if (c == '}') {
                    val lineStart = lineStartOf(n, at - 1)
                    val before = n.substring(lineStart, at - 1)
                    if (before.isNotEmpty() && before.isBlank() && before.length >= doc.unit.length) {
                        val t = n.substring(0, at - 1 - doc.unit.length) + n.substring(at - 1)
                        return TextFieldValue(t, TextRange(at - doc.unit.length))
                    }
                }
            }
        }
    }
    // Backspace inside an empty pair.
    if (n.length == o.length - 1 && old.selection.start == at + 1 && at < n.length) {
        val removed = o[at]
        if (pairs[removed] == n[at]) return TextFieldValue(n.substring(0, at) + n.substring(at + 1), TextRange(at))
    }
    return new
}

/** Suggestions for the word before the cursor: snippets, keywords, then the file's own words. */
private fun suggestionsFor(doc: Doc): List<Suggestion> {
    val v = doc.value
    val at = v.selection.end
    var start = at
    while (start > 0 && isWord(v.text[start - 1], doc.language)) start--
    val prefix = v.text.substring(start, at)
    doc.prefix = prefix
    if (prefix.isEmpty() || prefix.first().isDigit()) return emptyList()
    val lang = doc.language
    val all = ArrayList<Suggestion>()
    lang.snippets.forEach { all += Suggestion(it.label, SuggestionKind.Snippet, it.body, it.detail) }
    lang.keywords.forEach { all += Suggestion(it, SuggestionKind.Keyword, it, "keyword") }
    lang.builtins.forEach { all += Suggestion(it, SuggestionKind.Function, it, lang.name) }
    val known = all.mapTo(HashSet()) { it.label }
    doc.words.forEach { if (it !in known && it != prefix) all += Suggestion(it, SuggestionKind.Word, it, "") }
    fun score(label: String): Int = when {
        label.startsWith(prefix) -> 0
        label.startsWith(prefix, ignoreCase = true) -> 1
        label.contains(prefix, ignoreCase = true) -> 3
        fuzzy(label, prefix) -> 4
        else -> -1
    }
    return all.asSequence()
        .filter { it.label != prefix || it.kind == SuggestionKind.Snippet }
        .map { it to score(it.label) }
        .filter { it.second >= 0 }
        .sortedWith(compareBy({ it.second }, { if (it.first.kind == SuggestionKind.Word) 1 else 0 }, { it.first.label.length }))
        .map { it.first }
        .distinctBy { it.label + it.kind }
        .take(30)
        .toList()
}

/** "gEBI" matches "getElementById": the letters in order. */
private fun fuzzy(label: String, typed: String): Boolean {
    if (typed.length < 2) return false
    var i = 0
    for (c in label) if (i < typed.length && c.equals(typed[i], ignoreCase = true)) i++
    return i == typed.length && label.first().equals(typed.first(), ignoreCase = true)
}

/** The bracket at the cursor and its pair, or null. */
private fun bracketPair(text: String, at: Int): Pair<Int, Int>? {
    val open = "([{"
    val close = ")]}"
    for (pos in listOf(at - 1, at)) {
        val c = text.getOrNull(pos) ?: continue
        val oi = open.indexOf(c)
        val ci = close.indexOf(c)
        if (oi >= 0) {
            var depth = 0
            var i = pos
            val limit = minOf(text.length, pos + 20_000)
            while (i < limit) {
                if (text[i] == c) depth++ else if (text[i] == close[oi]) { depth--; if (depth == 0) return pos to i }
                i++
            }
        } else if (ci >= 0) {
            var depth = 0
            var i = pos
            val limit = maxOf(0, pos - 20_000)
            while (i >= limit) {
                if (text[i] == c) depth++ else if (text[i] == open[ci]) { depth--; if (depth == 0) return i to pos }
                i--
            }
        }
    }
    return null
}

// ---------------------------------------------------------------------------------------
// Find and replace
// ---------------------------------------------------------------------------------------

class FindState {
    var open by mutableStateOf(false)
    var replacing by mutableStateOf(false)
    var query by mutableStateOf("")
    var replacement by mutableStateOf("")
    var matchCase by mutableStateOf(false)
    var regex by mutableStateOf(false)
    var index by mutableIntStateOf(0)

    fun matches(text: String): List<IntRange> {
        if (query.isEmpty()) return emptyList()
        return runCatching {
            val pattern = if (regex) Regex(query, if (matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE))
            else Regex(Regex.escape(query), if (matchCase) emptySet() else setOf(RegexOption.IGNORE_CASE))
            pattern.findAll(text).filter { it.range.last >= it.range.first }.take(5000).map { it.range }.toList()
        }.getOrDefault(emptyList())
    }
}

/** Selects match [i] of the find widget. */
fun Doc.selectMatch(find: FindState, i: Int) {
    val all = find.matches(value.text)
    if (all.isEmpty()) return
    val k = Math.floorMod(i, all.size)
    find.index = k
    value = value.copy(selection = TextRange(all[k].first, all[k].last + 1), composition = null)
}

fun Doc.replaceCurrent(find: FindState) {
    val all = find.matches(value.text)
    if (all.isEmpty()) return
    val r = all[find.index.coerceIn(0, all.lastIndex)]
    val t = value.text.replaceRange(r.first, r.last + 1, find.replacement)
    change(TextFieldValue(t, TextRange(r.first + find.replacement.length)), step = true)
    selectMatch(find, find.index)
}

fun Doc.replaceAll(find: FindState): Int {
    val all = find.matches(value.text)
    if (all.isEmpty()) return 0
    val sb = StringBuilder()
    var last = 0
    all.forEach { r -> sb.append(value.text, last, r.first).append(find.replacement); last = r.last + 1 }
    sb.append(value.text, last, value.text.length)
    change(TextFieldValue(sb.toString(), TextRange(0)), step = true)
    return all.size
}

// ---------------------------------------------------------------------------------------
// Colours
// ---------------------------------------------------------------------------------------

private val tagColor = Color(0xFF569CD6)
private val attrColor = Color(0xFF9CDCFE)
private val punctColor = Color(0xFF808080)

/** Tags, attributes and strings of HTML and XML. */
private fun highlightMarkup(text: String): AnnotatedString = buildAnnotatedString {
    append(text)
    addStyle(SpanStyle(color = Ide.Text), 0, text.length)
    Regex("<!--[\\s\\S]*?(-->|$)").findAll(text).forEach { addStyle(SpanStyle(color = Ide.Code.comment), it.range.first, it.range.last + 1) }
    Regex("</?[a-zA-Z][\\w:-]*|/?>|<!DOCTYPE[^>]*>").findAll(text).forEach {
        val name = it.value
        if (name.startsWith("<")) {
            val skip = if (name.startsWith("</")) 2 else 1
            addStyle(SpanStyle(color = punctColor), it.range.first, it.range.first + skip)
            addStyle(SpanStyle(color = tagColor), it.range.first + skip, it.range.last + 1)
        } else addStyle(SpanStyle(color = punctColor), it.range.first, it.range.last + 1)
    }
    Regex("\\s([a-zA-Z_:@][\\w:.-]*)(?==)").findAll(text).forEach { addStyle(SpanStyle(color = attrColor), it.range.first + 1, it.range.last + 1) }
    Regex("\"[^\"\\n]*\"|'[^'\\n]*'").findAll(text).forEach {
        // Only inside a tag: between a '<' and the next '>'.
        val lt = text.lastIndexOf('<', it.range.first)
        val gt = text.lastIndexOf('>', it.range.first)
        if (lt > gt) addStyle(SpanStyle(color = Ide.Code.string), it.range.first, it.range.last + 1)
    }
}

private fun highlightCss(text: String): AnnotatedString = buildAnnotatedString {
    append(text)
    addStyle(SpanStyle(color = Color(0xFFD7BA7D)), 0, text.length) // selectors
    Regex("\\{[^}]*\\}").findAll(text).forEach { block ->
        addStyle(SpanStyle(color = Ide.Text), block.range.first, block.range.last + 1)
        Regex("([a-zA-Z-]+)\\s*:").findAll(block.value).forEach {
            val g = it.groups[1]!!.range
            addStyle(SpanStyle(color = attrColor), block.range.first + g.first, block.range.first + g.last + 1)
        }
        Regex("-?\\d+(\\.\\d+)?(px|em|rem|%|vh|vw|s|ms|deg)?|#[0-9a-fA-F]{3,8}\\b").findAll(block.value).forEach {
            addStyle(SpanStyle(color = Ide.Code.number), block.range.first + it.range.first, block.range.first + it.range.last + 1)
        }
    }
    Regex("\"[^\"\\n]*\"|'[^'\\n]*'").findAll(text).forEach { addStyle(SpanStyle(color = Ide.Code.string), it.range.first, it.range.last + 1) }
    Regex("/\\*[\\s\\S]*?(\\*/|$)").findAll(text).forEach { addStyle(SpanStyle(color = Ide.Code.comment), it.range.first, it.range.last + 1) }
}

private fun highlight(text: String, language: Language): AnnotatedString = when {
    text.length > 120_000 -> AnnotatedString(text, SpanStyle(color = Ide.Text))
    language.id == "html" || language.id == "xml" -> highlightMarkup(text)
    language.id == "css" -> highlightCss(text)
    language.highlight.isEmpty() -> AnnotatedString(text, SpanStyle(color = Ide.Text))
    else -> CodeHighlighter.highlight(text, language.highlight, Ide.Code)
}

/** The starts of the lines of [text]. */
private fun lineStarts(text: String): IntArray {
    var count = 1
    for (c in text) if (c == '\n') count++
    val starts = IntArray(count)
    var k = 1
    text.forEachIndexed { i, c -> if (c == '\n') starts[k++] = i + 1 }
    return starts
}

/** The line (from 0) holding [offset]. */
fun lineOf(starts: IntArray, offset: Int): Int {
    var lo = 0
    var hi = starts.size - 1
    while (lo < hi) {
        val mid = (lo + hi + 1) / 2
        if (starts[mid] <= offset) lo = mid else hi = mid - 1
    }
    return lo
}

/** "Ln 3, Col 7" of the cursor. */
fun Doc.position(): Pair<Int, Int> {
    val text = value.text
    val at = value.selection.end.coerceIn(0, text.length)
    val start = lineStartOf(text, at)
    var line = 1
    for (i in 0 until start) if (text[i] == '\n') line++
    return line to (at - start + 1)
}

// ---------------------------------------------------------------------------------------
// The editor
// ---------------------------------------------------------------------------------------

/**
 * The text of one file: line numbers in the gutter, the cursor's line lit, colours for
 * its language, the bracket pair at the cursor and the find matches marked, and the
 * suggestion list next to the cursor while a word is typed.
 */
@Composable
fun CodeEditor(doc: Doc, fontSize: Float, wrap: Boolean, find: FindState, focus: FocusRequester, modifier: Modifier = Modifier, readOnly: Boolean = false) {
    val density = LocalDensity.current
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var layout by remember(doc) { mutableStateOf<TextLayoutResult?>(null) }
    var viewport by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    var focused by remember { mutableStateOf(false) }
    val style = TextStyle(fontFamily = Ide.Mono, fontSize = fontSize.sp, lineHeight = (fontSize * 1.5f).sp, color = Ide.Text)
    val text = doc.value.text
    val starts = remember(text) { lineStarts(text) }
    val digits = maxOf(3, starts.size.toString().length)
    val gutter = with(density) { (fontSize.sp.toPx() * 0.62f * digits).toDp() } + 26.dp
    val padTop = 6.dp
    val padStart = 6.dp
    val measurer = rememberTextMeasurer(cacheSize = 300)

    // The file's own words, for suggestions, a moment after typing stops.
    LaunchedEffect(doc, text) {
        delay(400)
        doc.words = withContext(Dispatchers.Default) {
            Regex("[A-Za-z_$][A-Za-z0-9_$]{2,}").findAll(text.take(300_000)).map { it.value }.toHashSet()
        }
    }

    val colored = remember(text, doc.language) { highlight(text, doc.language) }
    val matches = remember(text, find.open, find.query, find.matchCase, find.regex) { if (find.open) find.matches(text) else emptyList() }
    val bracket = remember(text, doc.value.selection) { if (doc.value.selection.collapsed) bracketPair(text, doc.value.selection.start) else null }
    val marked = doc.changed
    val transformation = remember(colored, matches, bracket, find.index, marked) {
        VisualTransformation { shown ->
            if (shown.text != colored.text) return@VisualTransformation TransformedText(shown, OffsetMapping.Identity)
            val b = AnnotatedString.Builder(colored)
            marked.forEach { line ->
                if (line < starts.size) {
                    val from = starts[line]
                    val to = if (line + 1 < starts.size) starts[line + 1] else shown.text.length
                    if (to > from) b.addStyle(SpanStyle(background = Color(0x332EA043)), from, to)
                }
            }
            matches.forEachIndexed { i, r ->
                b.addStyle(SpanStyle(background = if (i == find.index) Ide.FindMatch else Ide.FindOther), r.first, r.last + 1)
            }
            bracket?.let { (a, z) ->
                b.addStyle(SpanStyle(background = Ide.Bracket), a, a + 1)
                b.addStyle(SpanStyle(background = Ide.Bracket), z, z + 1)
            }
            TransformedText(b.toAnnotatedString(), OffsetMapping.Identity)
        }
    }

    // Keeps the cursor in sight while typing and moving.
    LaunchedEffect(doc.value.selection, layout, viewport) {
        val l = layout ?: return@LaunchedEffect
        if (viewport.height == 0) return@LaunchedEffect
        val at = doc.value.selection.end.coerceIn(0, l.layoutInput.text.length)
        val r = runCatching { l.getCursorRect(at) }.getOrNull() ?: return@LaunchedEffect
        val top = with(density) { padTop.toPx() } + r.top
        val bottom = with(density) { padTop.toPx() } + r.bottom
        val margin = with(density) { 24.dp.toPx() }
        when {
            top < vScroll.value -> vScroll.scrollTo((top - margin).toInt().coerceAtLeast(0))
            bottom > vScroll.value + viewport.height -> vScroll.scrollTo((bottom - viewport.height + margin * 2).toInt())
        }
        if (!wrap) {
            val x = with(density) { padStart.toPx() } + r.left
            val width = viewport.width - with(density) { gutter.toPx() }
            when {
                x < hScroll.value -> hScroll.scrollTo((x - margin * 2).toInt().coerceAtLeast(0))
                x > hScroll.value + width - margin -> hScroll.scrollTo((x - width + margin * 3).toInt())
            }
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(modifier.background(Ide.Editor).onSizeChanged { viewport = it }) {
            val textHeight = with(density) { ((layout?.size?.height ?: 0).toDp()) } + padTop + 160.dp
            Row(Modifier.fillMaxSize().verticalScroll(vScroll)) {
                // The gutter: numbers of the lines in sight, the cursor's brighter.
                val cursorLine = lineOf(starts, doc.value.selection.end.coerceIn(0, text.length))
                Canvas(Modifier.width(gutter).height(textHeight)) {
                    val l = layout ?: return@Canvas
                    if (l.layoutInput.text.length != text.length) return@Canvas
                    val top = padTop.toPx()
                    val from = vScroll.value - 40
                    val to = vScroll.value + viewport.height + 40
                    val firstVisual = l.getLineForVerticalPosition((from - top).coerceAtLeast(0f))
                    var line = lineOf(starts, l.getLineStart(firstVisual))
                    while (line < starts.size) {
                        val visual = l.getLineForOffset(starts[line])
                        val y = top + l.getLineTop(visual)
                        if (y > to) break
                        val number = measurer.measure(
                            (line + 1).toString(),
                            style.copy(color = if (line == cursorLine) Ide.LineNumberActive else Ide.LineNumber, lineHeight = style.lineHeight)
                        )
                        val lineHeight = l.getLineBottom(visual) - l.getLineTop(visual)
                        drawText(number, topLeft = Offset(size.width - number.size.width - 14.dp.toPx(), y + (lineHeight - number.size.height) / 2))
                        line++
                    }
                }
                Box(
                    Modifier
                        .weight(1f)
                        .then(if (wrap) Modifier else Modifier.horizontalScroll(hScroll))
                ) {
                    val minWidth = with(density) { (viewport.width).toDp() } - gutter
                    BasicTextField(
                        value = doc.value,
                        onValueChange = { new ->
                            val old = doc.value
                            val result = smart(doc, old, new)
                            doc.change(result)
                            // Suggestions while a word is being typed.
                            val typed = result.text.length > old.text.length && result.selection.collapsed &&
                                result.text.getOrNull(result.selection.end - 1)?.let { isWord(it, doc.language) } == true
                            val erased = result.text.length < old.text.length && doc.suggestions.isNotEmpty()
                            if (typed || erased) {
                                val list = suggestionsFor(doc)
                                doc.selected = 0
                                doc.suggestions = list
                            } else if (result.text != old.text || result.selection != old.selection) {
                                doc.suggestions = emptyList()
                            }
                        },
                        textStyle = style,
                        readOnly = readOnly,
                        cursorBrush = SolidColor(Color(0xFFAEAFAD)),
                        visualTransformation = transformation,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Text
                        ),
                        onTextLayout = { layout = it },
                        modifier = Modifier
                            .then(if (wrap) Modifier.fillMaxWidth() else Modifier.widthIn(min = minWidth))
                            .focusRequester(focus)
                            .onFocusChanged { focused = it.isFocused }
                            .drawBehind {
                                // The cursor's line, lit from edge to edge.
                                val l = layout ?: return@drawBehind
                                if (l.layoutInput.text.length != text.length) return@drawBehind
                                val s = starts[cursorLine]
                                val e = if (cursorLine + 1 < starts.size) starts[cursorLine + 1] - 1 else text.length
                                val a = l.getLineTop(l.getLineForOffset(s))
                                val z = l.getLineBottom(l.getLineForOffset(e.coerceAtLeast(s)))
                                drawRect(Ide.LineHighlight, Offset(0f, padTop.toPx() + a), Size(size.width + 2000f, z - a))
                            }
                            .padding(start = padStart, top = padTop, end = 40.dp, bottom = 160.dp)
                    )
                }
            }

            // The suggestion list, under the cursor (or above it near the bottom).
            val l = layout
            if (focused && doc.suggestions.isNotEmpty() && l != null && l.layoutInput.text.length == text.length) {
                val r = runCatching { l.getCursorRect(doc.value.selection.end.coerceIn(0, text.length)) }.getOrNull()
                if (r != null) {
                    val rowH = with(density) { 30.dp.toPx() }
                    val listH = rowH * minOf(doc.suggestions.size, 6) + with(density) { 4.dp.toPx() }
                    val listW = with(density) { 290.dp.toPx() }
                    val gx = with(density) { (gutter + padStart).toPx() }
                    val py = with(density) { padTop.toPx() }
                    var x = gx + r.left - (if (wrap) 0 else hScroll.value)
                    var y = py + r.bottom - vScroll.value + with(density) { 2.dp.toPx() }
                    if (y + listH > viewport.height) y = py + r.top - vScroll.value - listH - with(density) { 2.dp.toPx() }
                    x = x.coerceIn(0f, (viewport.width - listW).coerceAtLeast(0f))
                    y = y.coerceAtLeast(0f)
                    SuggestionList(
                        doc,
                        Modifier
                            .offset { IntOffset(x.toInt(), y.toInt()) }
                            .width(290.dp)
                            .heightIn(max = with(density) { listH.toDp() })
                    )
                }
            }
        }
    }
}

@Composable
private fun SuggestionList(doc: Doc, modifier: Modifier) {
    LazyColumn(
        modifier
            .clip(RoundedCornerShape(3.dp))
            .background(Ide.Widget)
            .border(1.dp, Ide.WidgetBorder, RoundedCornerShape(3.dp))
            .padding(vertical = 2.dp)
    ) {
        itemsIndexed(doc.suggestions) { i, s ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(30.dp)
                    .background(if (i == doc.selected) Ide.ListActive else Color.Transparent)
                    .clickable { doc.accept(s) }
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                KindIcon(s.kind)
                Spacer(Modifier.width(6.dp))
                Text(
                    buildAnnotatedString {
                        val p = doc.prefix
                        val k = s.label.indexOf(p, ignoreCase = true)
                        if (p.isNotEmpty() && k >= 0) {
                            append(s.label.substring(0, k))
                            withStyle(SpanStyle(color = Ide.MatchHighlight, fontWeight = FontWeight.Bold)) { append(s.label.substring(k, k + p.length)) }
                            append(s.label.substring(k + p.length))
                        } else append(s.label)
                    },
                    Modifier.weight(1f),
                    style = TextStyle(fontFamily = Ide.Mono, fontSize = 13.sp),
                    color = Ide.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (s.detail.isNotEmpty()) {
                    Text(s.detail, Modifier.padding(start = 6.dp).widthIn(max = 120.dp), style = TextStyle(fontSize = 11.sp), color = Ide.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The little symbol before a suggestion, coloured by kind. */
@Composable
private fun KindIcon(kind: SuggestionKind) {
    val (glyph, color) = when (kind) {
        SuggestionKind.Keyword -> "⌸" to Color(0xFFC5C5C5)
        SuggestionKind.Snippet -> "▭" to Color(0xFFC5C5C5)
        SuggestionKind.Function -> "◈" to Color(0xFFB180D7)
        SuggestionKind.Word -> "abc" to Color(0xFFC5C5C5)
    }
    Box(Modifier.width(22.dp), contentAlignment = Alignment.Center) {
        Text(glyph, style = TextStyle(fontSize = if (kind == SuggestionKind.Word) 9.sp else 14.sp, fontFamily = Ide.Mono), color = color, maxLines = 1)
    }
}

// ---------------------------------------------------------------------------------------
// The key bar above the keyboard
// ---------------------------------------------------------------------------------------

/** A key that repeats while held (arrows, Backspace-like keys). */
@Composable
private fun BarKey(
    label: String? = null,
    icon: ImageVector? = null,
    description: String? = null,
    modifier: Modifier = Modifier,
    repeat: Boolean = false,
    enabled: Boolean = true,
    onPress: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var down by remember { mutableStateOf(false) }
    Box(
        modifier
            .height(40.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(if (down) Color(0xFF3A3D41) else Color.Transparent)
            .pointerInput(enabled, repeat) {
                detectTapGestures(onPress = {
                    if (!enabled) return@detectTapGestures
                    down = true
                    onPress()
                    val job = if (repeat) scope.launch { delay(420); while (true) { onPress(); delay(45) } } else null
                    tryAwaitRelease()
                    job?.cancel()
                    down = false
                })
            },
        contentAlignment = Alignment.Center
    ) {
        if (icon != null) Icon(icon, description, Modifier.size(18.dp), tint = if (enabled) Ide.TextDim else Ide.TextMuted)
        else Text(label ?: "", style = TextStyle(fontFamily = Ide.Mono, fontSize = 15.sp), color = if (enabled) Ide.TextDim else Ide.TextMuted, maxLines = 1)
    }
}

/**
 * Two rows over the keyboard, as in a terminal's extra keys: moving and editing on top
 * (Tab, undo, redo, arrows, Home, End, comment, save), and the symbols code needs below.
 */
@Composable
fun KeyBar(doc: Doc, onSave: () -> Unit, onFind: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Ide.SideBar)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ide.Border))
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            val m = Modifier.weight(1f)
            BarKey("⇥", modifier = m) { doc.tab() }
            BarKey("↶", modifier = m) { doc.undo() }
            BarKey("↷", modifier = m) { doc.redo() }
            BarKey("←", modifier = m, repeat = true) { doc.arrow(-1, 0) }
            BarKey("↑", modifier = m, repeat = true) { doc.arrow(0, -1) }
            BarKey("↓", modifier = m, repeat = true) { doc.arrow(0, 1) }
            BarKey("→", modifier = m, repeat = true) { doc.arrow(1, 0) }
            BarKey("⇤", modifier = m) { doc.home() }
            BarKey("⇥|", modifier = m) { doc.end() }
            BarKey("//", modifier = m) { doc.toggleComment() }
            BarKey(icon = com.owlex.ai.ui.theme.Iconsax.Search, description = "Find", modifier = m) { onFind() }
            BarKey(icon = com.owlex.ai.ui.theme.Iconsax.Import, description = "Save", modifier = m, enabled = doc.dirty) { onSave() }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 2.dp)) {
            listOf("{", "}", "(", ")", "[", "]", ";", ":", "\"", "'", "=", "<", ">", "/", "\\", "|", "&", "!", "?",
                "#", "$", "_", "-", "+", "*", "%", ",", ".", "`", "@", "^", "~").forEach { k ->
                BarKey(k, modifier = Modifier.width(38.dp)) { doc.typeKey(k) }
            }
        }
    }
}
