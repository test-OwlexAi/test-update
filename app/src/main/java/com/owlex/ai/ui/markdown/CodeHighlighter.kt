package com.owlex.ai.ui.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.withStyle

/** Colors of code: One Light in light mode, One Dark in dark mode. */
data class CodeColors(
    val text: Color,
    val keyword: Color,
    val string: Color,
    val number: Color,
    val comment: Color,
    val function: Color,
    val type: Color
) {
    companion object {
        val Light = CodeColors(
            text = Color(0xFF383A42), keyword = Color(0xFFA626A4), string = Color(0xFF50A14F),
            number = Color(0xFF986801), comment = Color(0xFFA0A1A7), function = Color(0xFF4078F2),
            type = Color(0xFFC18401)
        )
        val Dark = CodeColors(
            text = Color(0xFFABB2BF), keyword = Color(0xFFC678DD), string = Color(0xFF98C379),
            number = Color(0xFFD19A66), comment = Color(0xFF7F848E), function = Color(0xFF61AFEF),
            type = Color(0xFFE5C07B)
        )
    }
}

/**
 * A light, language-aware highlighter: comments, strings, numbers, keywords, types
 * (Capitalized names) and function calls. Good enough to make code readable; it does not
 * try to be a real parser.
 */
object CodeHighlighter {
    private val COMMON = setOf(
        "if", "else", "for", "while", "do", "return", "break", "continue", "switch", "case", "default",
        "try", "catch", "finally", "throw", "new", "class", "interface", "enum", "import", "package",
        "public", "private", "protected", "static", "final", "const", "void", "true", "false", "null",
        "this", "super", "extends", "implements", "in", "is", "as", "async", "await", "yield"
    )
    private val BY_LANGUAGE = mapOf(
        "kotlin" to setOf("fun", "val", "var", "object", "when", "data", "sealed", "override", "open", "suspend", "inline", "companion", "init", "lateinit", "by", "internal", "typealias", "it"),
        "java" to setOf("int", "long", "boolean", "double", "float", "char", "byte", "short", "abstract", "synchronized", "throws", "instanceof"),
        "python" to setOf("def", "lambda", "pass", "with", "elif", "except", "raise", "from", "global", "nonlocal", "and", "or", "not", "None", "True", "False", "self", "print"),
        "javascript" to setOf("function", "let", "var", "typeof", "undefined", "export", "from", "of", "delete", "instanceof", "constructor"),
        "typescript" to setOf("function", "let", "var", "type", "interface", "readonly", "export", "from", "of", "any", "string", "number", "boolean", "unknown", "never"),
        "c" to setOf("int", "char", "float", "double", "long", "short", "unsigned", "signed", "struct", "union", "typedef", "sizeof", "include", "define", "auto", "namespace", "using", "template", "typename", "std", "nullptr", "bool"),
        "go" to setOf("func", "var", "type", "struct", "map", "chan", "go", "defer", "select", "range", "package", "nil", "string", "int", "error"),
        "rust" to setOf("fn", "let", "mut", "impl", "trait", "struct", "enum", "match", "pub", "use", "mod", "crate", "self", "Self", "loop", "where", "ref", "move", "unsafe", "Some", "None", "Ok", "Err"),
        "swift" to setOf("func", "let", "var", "struct", "protocol", "extension", "guard", "init", "self", "nil", "inout"),
        "sql" to setOf("select", "from", "where", "insert", "into", "values", "update", "set", "delete", "create", "table", "join", "left", "right", "inner", "on", "group", "by", "order", "limit", "and", "or", "not", "as", "primary", "key"),
        "shell" to setOf("echo", "fi", "then", "elif", "esac", "done", "function", "export", "local", "sudo", "cd", "ls", "rm", "cp", "mv", "mkdir", "git", "npm", "pip"),
        "php" to setOf("function", "echo", "foreach", "as", "array", "elseif", "endif", "namespace", "use")
    )
    private val ALIASES = mapOf(
        "kt" to "kotlin", "kts" to "kotlin", "py" to "python", "js" to "javascript", "jsx" to "javascript",
        "ts" to "typescript", "tsx" to "typescript", "cpp" to "c", "c++" to "c", "h" to "c", "hpp" to "c",
        "cs" to "java", "csharp" to "java", "dart" to "java", "sh" to "shell", "bash" to "shell", "zsh" to "shell",
        "ps1" to "shell", "powershell" to "shell", "rs" to "rust", "golang" to "go"
    )
    private val HASH_COMMENTS = setOf("python", "shell", "ruby", "rb", "yaml", "yml", "toml", "r", "perl", "dockerfile", "makefile")
    private val DASH_COMMENTS = setOf("sql", "lua", "haskell")

    /** Highlighted [code]; plain text if anything goes wrong, never an exception. */
    fun highlight(code: String, language: String, colors: CodeColors): AnnotatedString =
        runCatching { colorize(code, language, colors) }.getOrElse {
            buildAnnotatedString { withStyle(SpanStyle(color = colors.text)) { append(code) } }
        }

    private fun colorize(code: String, language: String, colors: CodeColors): AnnotatedString {
        val lang = language.lowercase().let { ALIASES[it] ?: it }
        val keywords = COMMON + BY_LANGUAGE[lang].orEmpty()
        val caseInsensitive = lang == "sql"
        val lineComment = when (lang) {
            in HASH_COMMENTS -> "#|//"
            in DASH_COMMENTS -> "--"
            "html", "xml", "markdown", "md", "json", "text", "txt", "" -> null
            else -> "//"
        }
        // Every named group must exist in the pattern (asking a match for a group the pattern
        // does not have throws), so languages without line comments get one that never matches.
        val pattern = buildList {
            add("""(?<block>/\*[\s\S]*?(\*/|$)|<!--[\s\S]*?(-->|$))""")
            add(if (lineComment != null) """(?<line>(?:$lineComment)[^\n]*)""" else """(?<line>(?!))""")
            add("""(?<str>""${'"'}[\s\S]*?(""${'"'}|$)|"(?:\\.|[^"\\\n])*"?|'(?:\\.|[^'\\\n])*'?|`(?:\\.|[^`\\])*`?)""")
            add("""(?<num>\b\d[\d_]*(?:\.\d+)?(?:[eE][+-]?\d+)?[fFlLuU]?\b|\b0[xX][0-9a-fA-F_]+\b)""")
            add("""(?<word>[A-Za-z_$][\w$]*)""")
        }.joinToString("|").toRegex()

        return buildAnnotatedString {
            var last = 0
            for (m in pattern.findAll(code)) {
                if (m.range.first > last) withStyle(SpanStyle(color = colors.text)) { append(code, last, m.range.first) }
                val value = m.value
                val style = when {
                    m.groups["block"] != null || m.groups["line"] != null -> SpanStyle(color = colors.comment, fontStyle = FontStyle.Italic)
                    m.groups["str"] != null -> SpanStyle(color = colors.string)
                    m.groups["num"] != null -> SpanStyle(color = colors.number)
                    else -> {
                        val word = if (caseInsensitive) value.lowercase() else value
                        val next = code.indexOfFirst(m.range.last + 1) { !it.isWhitespace() }
                        when {
                            word in keywords -> SpanStyle(color = colors.keyword)
                            next >= 0 && code[next] == '(' -> SpanStyle(color = colors.function)
                            value.first().isUpperCase() -> SpanStyle(color = colors.type)
                            else -> SpanStyle(color = colors.text)
                        }
                    }
                }
                withStyle(style) { append(value) }
                last = m.range.last + 1
            }
            if (last < code.length) withStyle(SpanStyle(color = colors.text)) { append(code, last, code.length) }
        }
    }

    private inline fun String.indexOfFirst(from: Int, predicate: (Char) -> Boolean): Int {
        for (k in from until length) if (predicate(this[k])) return k
        return -1
    }
}
