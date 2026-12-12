package com.owlex.ai.ui.markdown

/**
 * A small Markdown parser for the model's replies: headings, paragraphs, fenced code,
 * block quotes, ordered/unordered/task lists (nested), tables and rules. Inline styles are
 * handled by [InlineMarkdown] when the blocks are drawn.
 *
 * It is forgiving on purpose: replies arrive while they are being written, so an
 * unclosed code fence is shown as code so far, and unclosed emphasis stays plain text.
 */
sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Code(val language: String, val code: String, val closed: Boolean) : MdBlock
    data class Quote(val blocks: List<MdBlock>) : MdBlock
    data class ListBlock(val ordered: Boolean, val start: Int, val items: List<ListItem>) : MdBlock
    data class Table(val header: List<String>, val aligns: List<Align>, val rows: List<List<String>>) : MdBlock
    object Rule : MdBlock
}

data class ListItem(val blocks: List<MdBlock>, val checked: Boolean?)

enum class Align { Start, Center, End }

object MarkdownParser {
    private val FENCE = Regex("""^(\s{0,3})(`{3,}|~{3,})\s*([^`\s]*)\s*$""")
    private val HEADING = Regex("""^\s{0,3}(#{1,6})\s+(.*?)\s*#*\s*$""")
    private val RULE = Regex("""^\s{0,3}([-*_])(\s*\1){2,}\s*$""")
    private val QUOTE = Regex("""^\s{0,3}>\s?(.*)$""")
    private val LIST_ITEM = Regex("""^(\s*)([-*+•]|\d{1,9}[.)])\s+(.*)$""")
    private val TABLE_SEPARATOR = Regex("""^\s*\|?\s*:?-+:?\s*(\|\s*:?-+:?\s*)*\|?\s*$""")
    private val TASK = Regex("""^\[([ xX])]\s+(.*)$""", RegexOption.DOT_MATCHES_ALL)

    fun parse(text: String): List<MdBlock> =
        parseLines(text.replace("\r\n", "\n").replace("\t", "    ").split('\n'))

    private fun parseLines(lines: List<String>): List<MdBlock> {
        val blocks = mutableListOf<MdBlock>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank()) { i++; continue }

            val fenceMatch = FENCE.matchEntire(line)
            if (fenceMatch != null) {
                val indent = fenceMatch.groupValues[1].length
                val fence = fenceMatch.groupValues[2]
                val code = StringBuilder()
                var j = i + 1
                var closed = false
                var firstLine = true
                while (j < lines.size) {
                    val l = lines[j]
                    val trimmed = l.trim()
                    if (trimmed.length >= fence.length && trimmed.all { it == fence[0] }) {
                        closed = true
                        break
                    }
                    if (!firstLine) code.append('\n')
                    firstLine = false
                    code.append(l.drop(minOf(indent, l.length - l.trimStart().length)))
                    j++
                }
                blocks += MdBlock.Code(fenceMatch.groupValues[3], code.toString(), closed)
                i = if (closed) j + 1 else j
                continue
            }

            val headingMatch = HEADING.matchEntire(line)
            if (headingMatch != null) {
                blocks += MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2])
                i++
                continue
            }

            if (RULE.matches(line)) {
                blocks += MdBlock.Rule
                i++
                continue
            }

            if (QUOTE.matches(line)) {
                val inner = mutableListOf<String>()
                while (i < lines.size) {
                    val m = QUOTE.matchEntire(lines[i]) ?: break
                    inner += m.groupValues[1]
                    i++
                }
                blocks += MdBlock.Quote(parseLines(inner))
                continue
            }

            if ('|' in line && i + 1 < lines.size && TABLE_SEPARATOR.matches(lines[i + 1]) && '-' in lines[i + 1]) {
                val header = cells(line)
                val aligns = cells(lines[i + 1]).map {
                    val left = it.startsWith(':')
                    val right = it.endsWith(':')
                    when {
                        left && right -> Align.Center
                        right -> Align.End
                        else -> Align.Start
                    }
                }
                i += 2
                val rows = mutableListOf<List<String>>()
                while (i < lines.size && lines[i].isNotBlank() && '|' in lines[i]) {
                    rows += cells(lines[i])
                    i++
                }
                blocks += MdBlock.Table(header, aligns, rows)
                continue
            }

            if (LIST_ITEM.matches(line)) {
                i = parseList(lines, i, blocks)
                continue
            }

            // Paragraph: until a blank line or the start of another block.
            val paragraph = StringBuilder(line.trim())
            i++
            while (i < lines.size && lines[i].isNotBlank() && !startsBlock(lines, i)) {
                paragraph.append('\n').append(lines[i].trim())
                i++
            }
            blocks += MdBlock.Paragraph(paragraph.toString())
        }
        return blocks
    }

    private fun startsBlock(lines: List<String>, i: Int): Boolean {
        val line = lines[i]
        return FENCE.matches(line) || HEADING.matches(line) || RULE.matches(line) ||
            QUOTE.matches(line) || LIST_ITEM.matches(line) ||
            ('|' in line && i + 1 < lines.size && TABLE_SEPARATOR.matches(lines[i + 1]) && '-' in lines[i + 1])
    }

    /** Parses the list starting at [start]; returns the index after it. */
    private fun parseList(lines: List<String>, start: Int, out: MutableList<MdBlock>): Int {
        val first = LIST_ITEM.matchEntire(lines[start])!!
        val baseIndent = first.groupValues[1].length
        val ordered = first.groupValues[2].first().isDigit()
        val startNumber = if (ordered) first.groupValues[2].dropLast(1).toIntOrNull() ?: 1 else 1
        val items = mutableListOf<ListItem>()
        var i = start
        while (i < lines.size) {
            val m = LIST_ITEM.matchEntire(lines[i]) ?: break
            val indent = m.groupValues[1].length
            if (indent != baseIndent || m.groupValues[2].first().isDigit() != ordered) break
            val contentIndent = indent + m.groupValues[2].length + 1
            val content = mutableListOf(m.groupValues[3])
            i++
            // The item goes on while lines are indented past its marker (blank lines
            // inside it are kept when the next line is still indented).
            while (i < lines.size) {
                val l = lines[i]
                val lineIndent = l.length - l.trimStart().length
                when {
                    l.isBlank() -> {
                        val next = lines.drop(i + 1).firstOrNull { it.isNotBlank() } ?: break
                        if (next.length - next.trimStart().length > baseIndent) { content += ""; i++ } else break
                    }
                    lineIndent > baseIndent -> { content += l.drop(minOf(contentIndent, lineIndent)); i++ }
                    LIST_ITEM.matches(l) || startsBlock(lines, i) -> break
                    else -> { content += l.trim(); i++ } // lazy continuation of the text
                }
            }
            var checked: Boolean? = null
            val firstLine = content.first()
            TASK.matchEntire(firstLine)?.let {
                checked = it.groupValues[1].isNotBlank()
                content[0] = it.groupValues[2]
            }
            items += ListItem(parseLines(content), checked)
            // A blank line between items does not end the list.
            if (i < lines.size && lines[i].isBlank()) {
                val next = (i until lines.size).firstOrNull { lines[it].isNotBlank() }
                if (next != null) {
                    val nm = LIST_ITEM.matchEntire(lines[next])
                    if (nm != null && nm.groupValues[1].length == baseIndent) i = next
                }
            }
        }
        out += MdBlock.ListBlock(ordered, startNumber, items)
        return i
    }

    private fun cells(line: String): List<String> {
        var s = line.trim()
        if (s.startsWith('|')) s = s.drop(1)
        if (s.endsWith('|') && !s.endsWith("\\|")) s = s.dropLast(1)
        val result = mutableListOf<String>()
        val cell = StringBuilder()
        var inCode = false
        var k = 0
        while (k < s.length) {
            val c = s[k]
            when {
                c == '\\' && k + 1 < s.length && s[k + 1] == '|' -> { cell.append('|'); k++ }
                c == '`' -> { inCode = !inCode; cell.append(c) }
                c == '|' && !inCode -> { result += cell.toString().trim(); cell.clear() }
                else -> cell.append(c)
            }
            k++
        }
        result += cell.toString().trim()
        return result
    }
}
