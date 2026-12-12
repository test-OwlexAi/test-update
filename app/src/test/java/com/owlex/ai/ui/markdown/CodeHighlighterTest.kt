package com.owlex.ai.ui.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CodeHighlighterTest {
    private val code = "// note\nfun main() {\n  val s = \"hi\" # x\n  return 42\n}\n```"

    /** Every language, including none and unknown ones, keeps the text and does not throw. */
    @Test
    fun anyLanguageKeepsTheText() {
        val languages = listOf(
            "", "json", "text", "md", "markdown", "html", "xml", "kotlin", "python", "sh", "bash", "sql",
            "lua", "yaml", "c++", "js", "ts", "rust", "go", "swift", "php", "unknown-lang", "JSON"
        )
        for (language in languages) {
            assertEquals(language, code, CodeHighlighter.highlight(code, language, CodeColors.Light).text)
        }
    }

    /** Half-written code (open strings and comments) is fine too. */
    @Test
    fun unfinishedCode() {
        val partial = "print(\"unfinished\n/* open comment"
        assertEquals(partial, CodeHighlighter.highlight(partial, "python", CodeColors.Dark).text)
    }

    /** The crash on the phone: languages without line comments (JSON, none) must still color. */
    @Test
    fun languagesWithoutLineCommentsAreColored() {
        for (language in listOf("json", "")) {
            val result = CodeHighlighter.highlight("{\"a\": 1}", language, CodeColors.Light)
            val string = result.spanStyles.first { result.text.substring(it.start, it.end) == "\"a\"" }
            assertEquals(language, CodeColors.Light.string, string.item.color)
        }
    }

    @Test
    fun keywordsAreColored() {
        val result = CodeHighlighter.highlight("val x = 1", "kotlin", CodeColors.Light)
        val keyword = result.spanStyles.first { result.text.substring(it.start, it.end) == "val" }
        assertNotEquals(CodeColors.Light.text, keyword.item.color)
    }
}
