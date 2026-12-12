package com.owlex.ai.ide

import com.owlex.ai.files.FileKinds

/** A ready piece of code: `\t` is one indent, `$0` is where the cursor goes. */
data class Snippet(val label: String, val body: String, val detail: String)

/**
 * What the editor knows about a language: its name in the status bar, how to colour it,
 * the indent, words to suggest, snippets, and how to run a file of it in the Linux.
 */
class Language(
    val id: String,
    val name: String,
    val highlight: String,
    val indent: Int = 4,
    val keywords: List<String> = emptyList(),
    val builtins: List<String> = emptyList(),
    val snippets: List<Snippet> = emptyList(),
    /** The shell command that runs the file in "$f" (already in its folder). */
    val run: String? = null,
    /** What to install when the command is missing. */
    val install: String? = null,
    /** Shown drawn (a page, Markdown) rather than run. */
    val preview: Boolean = false,
    /** ':' opens a block (Python, YAML). */
    val colonBlocks: Boolean = false,
    val extraWordChars: String = "_"
)

object Languages {
    private fun s(label: String, body: String, detail: String = label) = Snippet(label, body, detail)
    private fun words(text: String) = text.trim().split(Regex("\\s+"))

    val Plain = Language("plaintext", "Plain Text", "", indent = 4)

    private val python = Language(
        "python", "Python", "python", 4,
        words("""False None True and as assert async await break class continue def del elif else except finally for from global
            if import in is lambda nonlocal not or pass raise return try while with yield match case self"""),
        words("""print len range str int float bool list dict set tuple open input enumerate zip map filter sorted sum min max abs
            isinstance type super format round any all reversed repr hasattr getattr setattr iter next divmod pow chr ord hex
            append extend insert remove pop index count keys values items get update split join strip replace lower upper
            startswith endswith read write readlines close __init__ __name__ __main__ __str__ __repr__ os sys json re math random
            datetime time pathlib subprocess requests asyncio collections itertools functools dataclass Exception ValueError
            TypeError KeyError IndexError"""),
        listOf(
            s("def", "def $0():\n\tpass", "function"),
            s("class", "class $0:\n\tdef __init__(self):\n\t\tpass", "class"),
            s("if", "if $0:\n\tpass", "if statement"),
            s("for", "for item in $0:\n\tpass", "for loop"),
            s("while", "while $0:\n\tpass", "while loop"),
            s("try", "try:\n\t$0\nexcept Exception as e:\n\tprint(e)", "try / except"),
            s("with", "with open($0) as f:\n\tdata = f.read()", "with open"),
            s("main", "if __name__ == \"__main__\":\n\t$0", "if __name__ == \"__main__\""),
            s("print", "print($0)", "print")
        ),
        run = "python3 -u \"\$f\"", install = "python3", colonBlocks = true
    )

    private val jsKeywords = words("""break case catch class const continue debugger default delete do else export extends finally for
        function if import in instanceof let new return super switch this throw try typeof var void while with yield async await
        of null undefined true false static get set from as""")
    private val jsBuiltins = words("""console log error warn info table document window Math JSON Promise Array Object String Number
        Boolean Date Map Set RegExp Error setTimeout setInterval clearTimeout clearInterval fetch require module exports
        parseInt parseFloat isNaN process push pop shift unshift map filter reduce forEach find findIndex some every includes
        indexOf slice splice concat join split length toString toFixed keys values entries assign stringify parse then catch
        finally resolve reject addEventListener removeEventListener getElementById querySelector querySelectorAll
        createElement appendChild innerHTML textContent classList style value preventDefault localStorage sessionStorage
        floor ceil round random max min abs sqrt now trim replace toUpperCase toLowerCase startsWith endsWith""")
    private val jsSnippets = listOf(
        s("log", "console.log($0);", "console.log"),
        s("function", "function $0() {\n\t\n}", "function"),
        s("arrow", "const $0 = () => {\n\t\n};", "arrow function"),
        s("for", "for (let i = 0; i < $0; i++) {\n\t\n}", "for loop"),
        s("forof", "for (const item of $0) {\n\t\n}", "for…of"),
        s("if", "if ($0) {\n\t\n}", "if statement"),
        s("else", "else {\n\t$0\n}", "else"),
        s("class", "class $0 {\n\tconstructor() {\n\t\t\n\t}\n}", "class"),
        s("try", "try {\n\t$0\n} catch (error) {\n\tconsole.error(error);\n}", "try / catch"),
        s("fetch", "const response = await fetch($0);\nconst data = await response.json();", "fetch JSON"),
        s("timeout", "setTimeout(() => {\n\t$0\n}, 1000);", "setTimeout")
    )
    private val javascript = Language("javascript", "JavaScript", "javascript", 2, jsKeywords, jsBuiltins, jsSnippets,
        run = "node \"\$f\"", install = "nodejs", extraWordChars = "_$")
    private val typescript = Language("typescript", "TypeScript", "typescript", 2,
        jsKeywords + words("type interface enum implements private public protected readonly abstract declare namespace keyof any unknown never string number boolean"),
        jsBuiltins, jsSnippets + s("interface", "interface $0 {\n\t\n}", "interface"),
        run = "if command -v tsx >/dev/null; then tsx \"\$f\"; elif command -v ts-node >/dev/null; then ts-node \"\$f\"; else npx --yes tsx \"\$f\"; fi",
        install = "nodejs npm", extraWordChars = "_$")

    private val html = Language(
        "html", "HTML", "html", 2,
        words("""html head body title meta link script style div span p a img ul ol li h1 h2 h3 h4 h5 h6 section header footer nav
            main article aside button input form label select option textarea table thead tbody tr th td br hr canvas video audio
            source iframe pre code strong em small template svg path class id href src alt type name value placeholder rel
            charset content width height onclick"""),
        snippets = listOf(
            s("html5", "<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n\t<meta charset=\"UTF-8\">\n\t<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n\t<title>$0</title>\n</head>\n<body>\n\t\n</body>\n</html>", "HTML page"),
            s("div", "<div>$0</div>", "<div>"),
            s("a", "<a href=\"$0\"></a>", "<a>"),
            s("img", "<img src=\"$0\" alt=\"\">", "<img>"),
            s("script", "<script src=\"$0\"></script>", "<script src>"),
            s("style", "<style>\n\t$0\n</style>", "<style>"),
            s("link", "<link rel=\"stylesheet\" href=\"$0\">", "<link> css"),
            s("ul", "<ul>\n\t<li>$0</li>\n</ul>", "<ul>"),
            s("button", "<button>$0</button>", "<button>"),
            s("input", "<input type=\"$0\">", "<input>"),
            s("p", "<p>$0</p>", "<p>")
        ),
        preview = true
    )
    private val css = Language(
        "css", "CSS", "css", 2,
        words("""color background background-color margin padding border border-radius display flex grid position top left right
            bottom width height max-width min-height font-size font-family font-weight line-height text-align
            justify-content align-items gap transition transform opacity z-index overflow box-shadow cursor content none
            block inline-block absolute relative fixed center space-between auto important hover active root var calc"""),
        snippets = listOf(
            s("flex", "display: flex;\njustify-content: center;\nalign-items: center;$0", "flex centre"),
            s("grid", "display: grid;\ngrid-template-columns: repeat($0, 1fr);\ngap: 16px;", "grid"),
            s("media", "@media (max-width: $0px) {\n\t\n}", "@media")
        )
    )
    private val java = Language(
        "java", "Java", "java", 4,
        words("""abstract boolean break byte case catch char class continue default do double else enum extends final finally float
            for if implements import instanceof int interface long new null package private protected public return short static
            super switch this throw throws try void while true false var record"""),
        words("System out println print String Math List ArrayList Map HashMap Scanner Integer length size add get put main args"),
        listOf(
            s("main", "public static void main(String[] args) {\n\t$0\n}", "main method"),
            s("sout", "System.out.println($0);", "System.out.println"),
            s("for", "for (int i = 0; i < $0; i++) {\n\t\n}", "for loop"),
            s("if", "if ($0) {\n\t\n}", "if"),
            s("class", "public class $0 {\n\t\n}", "class")
        ),
        run = "java \"\$f\"", install = "default-jdk"
    )
    private val kotlin = Language(
        "kotlin", "Kotlin", "kotlin", 4,
        words("""fun val var class object interface data sealed enum when if else for while do return break continue in is as
            null true false this super override open private public internal protected companion suspend import package try
            catch finally throw by init lateinit"""),
        words("println print listOf mutableListOf mapOf mutableMapOf setOf map filter forEach let apply also run with String Int Long Boolean Double List Map"),
        listOf(
            s("main", "fun main() {\n\t$0\n}", "main"),
            s("fun", "fun $0() {\n\t\n}", "function"),
            s("println", "println($0)", "println"),
            s("data", "data class $0()", "data class"),
            s("when", "when ($0) {\n\telse -> {}\n}", "when")
        ),
        run = "kotlinc \"\$f\" -include-runtime -d /tmp/owlex-run.jar 2>&1 && java -jar /tmp/owlex-run.jar", install = "kotlin"
    )
    private val cKeywords = words("""auto break case char const continue default do double else enum extern float for goto if int long
        register return short signed sizeof static struct switch typedef union unsigned void volatile while include define""")
    private val c = Language("c", "C", "c", 4, cKeywords,
        words("printf scanf malloc free strlen strcpy strcmp memcpy fopen fclose fgets puts main argc argv NULL stdio stdlib string math"),
        listOf(
            s("main", "#include <stdio.h>\n\nint main(void) {\n\t$0\n\treturn 0;\n}", "main"),
            s("printf", "printf(\"$0\\n\");", "printf"),
            s("for", "for (int i = 0; i < $0; i++) {\n\t\n}", "for loop"),
            s("if", "if ($0) {\n\t\n}", "if")
        ),
        run = "gcc \"\$f\" -o /tmp/owlex-run -lm && /tmp/owlex-run", install = "gcc")
    private val cpp = Language("cpp", "C++", "c", 4,
        cKeywords + words("class namespace using template typename public private protected virtual new delete nullptr bool true false auto try catch throw"),
        words("std cout cin endl string vector map set unique_ptr make_unique push_back size begin end iostream"),
        listOf(
            s("main", "#include <iostream>\n\nint main() {\n\t$0\n\treturn 0;\n}", "main"),
            s("cout", "std::cout << $0 << std::endl;", "cout"),
            s("for", "for (int i = 0; i < $0; i++) {\n\t\n}", "for loop")
        ),
        run = "g++ \"\$f\" -o /tmp/owlex-run && /tmp/owlex-run", install = "g++")
    private val go = Language("go", "Go", "go", 4,
        words("break case chan const continue default defer else fallthrough for func go goto if import interface map package range return select struct switch type var nil true false"),
        words("fmt Println Printf Sprintf len cap make append new error string int float64 bool byte rune strings strconv os"),
        listOf(
            s("main", "package main\n\nimport \"fmt\"\n\nfunc main() {\n\t$0\n}", "main"),
            s("func", "func $0() {\n\t\n}", "func"),
            s("iferr", "if err != nil {\n\treturn $0\n}", "if err != nil"),
            s("for", "for i := 0; i < $0; i++ {\n\t\n}", "for")
        ),
        run = "go run \"\$f\"", install = "golang")
    private val rust = Language("rust", "Rust", "rust", 4,
        words("as break const continue crate else enum extern false fn for if impl in let loop match mod move mut pub ref return self Self static struct super trait true type unsafe use where while async await dyn"),
        words("println print format vec Vec String Option Some None Result Ok Err Box clone unwrap expect iter map collect len push"),
        listOf(
            s("main", "fn main() {\n\t$0\n}", "main"),
            s("fn", "fn $0() {\n\t\n}", "fn"),
            s("println", "println!(\"{}\", $0);", "println!"),
            s("for", "for i in 0..$0 {\n\t\n}", "for")
        ),
        run = "rustc \"\$f\" -o /tmp/owlex-run && /tmp/owlex-run", install = "rustc")
    private val php = Language("php", "PHP", "php", 4,
        words("abstract and array as break case catch class const continue declare default do echo else elseif empty endforeach endif extends final for foreach function global if implements include interface isset list namespace new null or print private protected public require return static switch throw trait try use var while true false"),
        words("strlen count implode explode json_encode json_decode array_map array_filter in_array str_replace date time var_dump print_r"),
        listOf(
            s("php", "<?php\n\n$0", "<?php"),
            s("function", "function $0() {\n\t\n}", "function"),
            s("foreach", "foreach (\$items as \$item) {\n\t$0\n}", "foreach"),
            s("echo", "echo $0;", "echo")
        ),
        run = "php \"\$f\"", install = "php-cli", extraWordChars = "_$")
    private val ruby = Language("ruby", "Ruby", "ruby", 2,
        words("alias and begin break case class def defined do else elsif end ensure false for if in module next nil not or redo rescue retry return self super then true undef unless until when while yield"),
        words("puts print p gets each map select reject reduce length size push pop include require attr_accessor new to_s to_i"),
        listOf(
            s("def", "def $0\n\t\nend", "def"),
            s("class", "class $0\n\tdef initialize\n\tend\nend", "class"),
            s("each", "each do |item|\n\t$0\nend", "each"),
            s("puts", "puts $0", "puts")
        ),
        run = "ruby \"\$f\"", install = "ruby")
    private val shell = Language("shell", "Shell Script", "shell", 2,
        words("if then else elif fi for while until do done case esac in function return local export readonly shift exit"),
        words("echo printf read cd ls cat grep sed awk find mkdir rm cp mv chmod curl wget apt sudo test source"),
        listOf(
            s("bash", "#!/bin/bash\n\n$0", "#!/bin/bash"),
            s("if", "if [ $0 ]; then\n\t\nfi", "if"),
            s("for", "for item in $0; do\n\t\ndone", "for"),
            s("function", "$0() {\n\t\n}", "function")
        ),
        run = "bash \"\$f\"")
    private val sql = Language("sql", "SQL", "sql", 2,
        words("SELECT FROM WHERE INSERT INTO VALUES UPDATE SET DELETE CREATE TABLE DROP ALTER JOIN LEFT RIGHT INNER ON GROUP BY ORDER LIMIT AND OR NOT NULL AS PRIMARY KEY INTEGER TEXT REAL DISTINCT COUNT SUM AVG"),
        snippets = listOf(s("select", "SELECT * FROM $0;", "SELECT"), s("create", "CREATE TABLE $0 (\n\tid INTEGER PRIMARY KEY\n);", "CREATE TABLE")),
        run = "sqlite3 :memory: < \"\$f\"", install = "sqlite3")
    private val markdown = Language("markdown", "Markdown", "markdown", 2, preview = true,
        snippets = listOf(s("code", "```\n$0\n```", "code block"), s("link", "[$0]()", "link"), s("table", "| A | B |\n|---|---|\n| $0 |  |", "table")))
    private val json = Language("json", "JSON", "javascript", 2, words("true false null"))
    private val yaml = Language("yaml", "YAML", "yaml", 2, words("true false null"), colonBlocks = true)
    private val lua = Language("lua", "Lua", "lua", 2,
        words("and break do else elseif end false for function goto if in local nil not or repeat return then true until while"),
        words("print pairs ipairs table string math tostring tonumber require"),
        run = "\$(command -v lua || command -v lua5.4 || command -v lua5.3 || echo lua) \"\$f\"", install = "lua5.4")
    private val perl = Language("perl", "Perl", "perl", 4, words("my our sub if elsif else unless while for foreach return use strict warnings print"),
        run = "perl \"\$f\"")
    private val r = Language("r", "R", "r", 2, words("function if else for while repeat break next return TRUE FALSE NULL NA library"),
        words("print cat c paste data.frame vector list length mean sum plot"), run = "Rscript \"\$f\"", install = "r-base")
    private val swift = Language("swift", "Swift", "swift", 4,
        words("func let var struct class enum protocol extension if else guard for in while return import switch case default nil true false self init"),
        words("print String Int Double Array Dictionary"), run = "swift \"\$f\"")
    private val dart = Language("dart", "Dart", "java", 2,
        words("void main var final const class extends implements if else for while return import async await new null true false"),
        words("print String int double List Map"), run = "dart run \"\$f\"")
    private val xml = Language("xml", "XML", "html", 2)
    private val toml = Language("toml", "TOML", "toml", 2)

    /** The language of a file, by its name. */
    fun of(name: String): Language = when (FileKinds.extensionOf(name)) {
        "py", "pyw" -> python
        "js", "mjs", "cjs", "jsx" -> javascript
        "ts", "tsx" -> typescript
        "html", "htm", "xhtml", "vue", "svelte" -> html
        "css", "scss", "less" -> css
        "java" -> java
        "kt", "kts" -> kotlin
        "c", "h" -> c
        "cpp", "cc", "cxx", "hpp", "hh" -> cpp
        "go" -> go
        "rs" -> rust
        "php" -> php
        "rb" -> ruby
        "sh", "bash", "zsh", "bashrc", "profile" -> shell
        "sql" -> sql
        "md", "markdown" -> markdown
        "json", "jsonc", "webmanifest" -> json
        "yaml", "yml" -> yaml
        "lua" -> lua
        "pl" -> perl
        "r" -> r
        "swift" -> swift
        "dart" -> dart
        "xml", "svg", "plist" -> xml
        "toml", "ini", "cfg", "conf" -> toml
        else -> Plain
    }

    /** "/root/a b/x.py" → a shell word: '/root/a b/x.py'. */
    fun quote(path: String) = "'" + path.replace("'", "'\\''") + "'"

    /**
     * The command that runs [path] with [language], in the file's folder; a missing tool
     * gets a hint to install it.
     */
    fun runCommand(language: Language, path: String): String? {
        val run = language.run ?: return null
        val hint = language.install?.let { "apt install $it (or apk add $it)" } ?: "your Linux's package manager"
        return "f=${quote(path)}; cd \"\$(dirname \"\$f\")\" && { $run; }; code=\$?; " +
            "if [ \$code -eq 127 ]; then echo; echo \"Not installed. Install it with: $hint\"; fi; exit \$code"
    }
}
