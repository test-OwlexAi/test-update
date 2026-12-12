package com.owlex.ai.ui.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle

/** Colors for inline Markdown. */
data class InlineColors(val codeText: Color, val codeBackground: Color, val link: Color)

/**
 * Inline Markdown to styled text: **bold**, *italic*, ***both***, ~~strike~~, `code`,
 * [links](url), bare https:// links and \escapes. Anything unclosed stays as typed,
 * which keeps half-written replies readable.
 */
object InlineMarkdown {
    private val PUNCTUATION = "\\`*_{}[]()#+-.!|~<>\"'"

    fun render(text: String, colors: InlineColors): AnnotatedString = buildAnnotatedString {
        append(this, text, colors)
    }

    private fun append(out: AnnotatedString.Builder, s: String, colors: InlineColors) {
        var i = 0
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) {
                out.append(plain.toString())
                plain.clear()
            }
        }
        while (i < s.length) {
            val c = s[i]

            // \* and friends: the character itself.
            if (c == '\\' && i + 1 < s.length && s[i + 1] in PUNCTUATION) {
                plain.append(s[i + 1]); i += 2; continue
            }

            // `code`, ``code with ` inside``
            if (c == '`') {
                var run = 1
                while (i + run < s.length && s[i + run] == '`') run++
                val fence = "`".repeat(run)
                val end = s.indexOf(fence, i + run)
                if (end > 0) {
                    flush()
                    var code = s.substring(i + run, end)
                    if (code.length > 2 && code.startsWith(' ') && code.endsWith(' ')) code = code.substring(1, code.length - 1)
                    out.withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            color = colors.codeText,
                            background = colors.codeBackground
                        )
                    ) { append("\u2009$code\u2009") }
                    i = end + run
                    continue
                }
            }

            // [text](url)
            if (c == '[') {
                val close = findClosingBracket(s, i)
                if (close > 0 && close + 1 < s.length && s[close + 1] == '(') {
                    val urlEnd = s.indexOf(')', close + 2)
                    if (urlEnd > 0) {
                        flush()
                        val url = s.substring(close + 2, urlEnd).trim().substringBefore(' ')
                        out.withLink(link(url, colors)) { append(this, s.substring(i + 1, close), colors) }
                        i = urlEnd + 1
                        continue
                    }
                }
            }

            // <https://…> and bare https://…
            if (c == '<' && s.startsWith("http", i + 1)) {
                val end = s.indexOf('>', i)
                if (end > 0 && ' ' !in s.substring(i, end)) {
                    flush()
                    val url = s.substring(i + 1, end)
                    out.withLink(link(url, colors)) { append(url) }
                    i = end + 1
                    continue
                }
            }
            if ((s.startsWith("https://", i) || s.startsWith("http://", i)) && (i == 0 || !s[i - 1].isLetterOrDigit())) {
                var end = i
                while (end < s.length && !s[end].isWhitespace() && s[end] !in "<>\"") end++
                while (end > i && s[end - 1] in ".,;:!?)") end--
                flush()
                val url = s.substring(i, end)
                out.withLink(link(url, colors)) { append(url) }
                i = end
                continue
            }

            // ***both***, **bold** / __bold__, ~~strike~~, *italic* / _italic_
            if (c == '*' || c == '_' || c == '~') {
                var run = 1
                while (i + run < s.length && s[i + run] == c) run++
                val opensWord = i + run < s.length && !s[i + run].isWhitespace()
                val underscoreInWord = c == '_' && i > 0 && s[i - 1].isLetterOrDigit()
                if (opensWord && !underscoreInWord && !(c == '~' && run < 2)) {
                    val delimiter = c.toString().repeat(minOf(run, 3))
                    val end = findCloser(s, i + delimiter.length, delimiter)
                    if (end > 0) {
                        flush()
                        val style = when {
                            c == '~' -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                            delimiter.length == 3 -> SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)
                            delimiter.length == 2 -> SpanStyle(fontWeight = FontWeight.Bold)
                            else -> SpanStyle(fontStyle = FontStyle.Italic)
                        }
                        out.withStyle(style) { append(this, s.substring(i + delimiter.length, end), colors) }
                        i = end + delimiter.length
                        continue
                    }
                }
                plain.append(s, i, i + run)
                i += run
                continue
            }

            plain.append(c)
            i++
        }
        flush()
    }

    private fun link(url: String, colors: InlineColors) = LinkAnnotation.Url(
        url,
        TextLinkStyles(SpanStyle(color = colors.link, textDecoration = TextDecoration.Underline))
    )

    private fun findClosingBracket(s: String, open: Int): Int {
        var depth = 0
        for (k in open until s.length) {
            when (s[k]) {
                '\\' -> continue
                '[' -> depth++
                ']' -> { depth--; if (depth == 0) return k }
            }
        }
        return -1
    }

    /** The closing [delimiter]: not after a space, and for `_` not inside a word. */
    private fun findCloser(s: String, from: Int, delimiter: String): Int {
        var k = s.indexOf(delimiter, from)
        while (k > 0) {
            val afterRun = k + delimiter.length
            val beforeOk = !s[k - 1].isWhitespace() && k > from
            val notLonger = afterRun >= s.length || s[afterRun] != delimiter[0]
            val wordOk = delimiter[0] != '_' || afterRun >= s.length || !s[afterRun].isLetterOrDigit()
            if (beforeOk && notLonger && wordOk) return k
            k = s.indexOf(delimiter, k + 1)
        }
        return -1
    }
}
