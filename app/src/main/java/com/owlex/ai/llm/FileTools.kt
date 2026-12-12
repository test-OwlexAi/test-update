package com.owlex.ai.llm

import android.content.Context
import com.owlex.ai.AppLog
import com.owlex.ai.linux.LinuxEnv
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Owly's own tools for files, as Claude Code and Cursor have: read with line numbers, write a
 * whole file, change one part of it, list and search. They work on the Linux's files straight
 * from the app (no shell), so the app knows each change: it shows what was added and removed,
 * the IDE follows it, and the file can be put back as it was.
 */
object FileTools {
    const val READ = "read_file"
    const val WRITE = "write_file"
    const val EDIT = "edit_file"
    const val LIST = "list_files"
    const val SEARCH = "search_files"
    val NAMES = setOf(READ, WRITE, EDIT, LIST, SEARCH)
    /** Those that change a file: they need the Edit files permission. */
    val CHANGES = setOf(WRITE, EDIT)

    private lateinit var app: Context
    private val store get() = File(app.filesDir, "edits").apply { mkdirs() }

    fun init(context: Context) { app = context.applicationContext }

    /** What a call did: the words for Owly, and for a change the file and its two versions. */
    data class Outcome(
        val text: String,
        val isError: Boolean,
        val path: String? = null,
        val before: String? = null,
        val after: String? = null,
        val existed: Boolean = true
    )

    private val SKIP = setOf("node_modules", ".git", "__pycache__", ".venv", "venv", ".cache", ".npm", "dist", "build", ".next")

    private fun absolute(path: String, cwd: String): String {
        val p = path.trim().ifEmpty { "." }
        val full = if (p.startsWith("/")) p else if (p.startsWith("~/")) "/root/" + p.drop(2) else "$cwd/$p"
        val parts = ArrayDeque<String>()
        full.split('/').forEach { s -> when (s) { "", "." -> Unit; ".." -> parts.removeLastOrNull(); else -> parts.addLast(s) } }
        return "/" + parts.joinToString("/")
    }

    private fun text(file: File): String? = runCatching {
        if (file.length() > 2_000_000) return null
        val bytes = file.readBytes()
        if (bytes.take(4000).any { it == 0.toByte() }) return null
        String(bytes, Charsets.UTF_8)
    }.getOrNull()

    fun run(env: LinuxEnv.Env, cwd: String, name: String, args: JSONObject): Outcome = runCatching {
        fun arg(vararg keys: String) = keys.firstNotNullOfOrNull { k -> args.opt(k)?.takeIf { it != JSONObject.NULL }?.toString() }
        when (name) {
            READ -> {
                val path = absolute(arg("path", "file", "file_path") ?: return Outcome("Give the file's path.", true), cwd)
                val file = LinuxEnv.hostFile(env, path)
                if (!file.exists()) return Outcome("There is no file $path.", true)
                if (file.isDirectory) return Outcome("$path is a folder: use $LIST.", true)
                val content = text(file) ?: return Outcome("$path is not a text file, or is over 2 MB.", true)
                val lines = content.lines()
                val from = (arg("offset", "start_line")?.toIntOrNull() ?: 1).coerceAtLeast(1)
                val count = (arg("limit", "lines")?.toIntOrNull() ?: 2000).coerceIn(1, 4000)
                val shown = lines.drop(from - 1).take(count)
                val out = StringBuilder("$path · ${lines.size} lines\n")
                shown.forEachIndexed { i, l -> out.append(String.format("%6d\t", from + i)).append(l.take(500)).append('\n') }
                if (from - 1 + shown.size < lines.size) out.append("… ${lines.size - (from - 1 + shown.size)} more lines (read on with offset ${from + shown.size})\n")
                Outcome(out.toString().take(40_000), false, path)
            }
            WRITE -> {
                val path = absolute(arg("path", "file", "file_path") ?: return Outcome("Give the file's path.", true), cwd)
                val content = arg("content", "text") ?: return Outcome("Give the file's content.", true)
                val file = LinuxEnv.hostFile(env, path)
                if (file.isDirectory) return Outcome("$path is a folder.", true)
                val existed = file.exists()
                val before = if (existed) text(file) ?: "" else ""
                file.parentFile?.mkdirs()
                file.writeText(content)
                val (added, removed) = Diff.counts(before, content)
                Outcome("${if (existed) "Wrote" else "Created"} $path (${content.lines().size} lines, +$added −$removed).", false, path, before, content, existed)
            }
            EDIT -> {
                val path = absolute(arg("path", "file", "file_path") ?: return Outcome("Give the file's path.", true), cwd)
                val old = arg("old_text", "old_string", "old") ?: return Outcome("Give old_text: the exact text to replace.", true)
                val new = arg("new_text", "new_string", "new") ?: ""
                val all = args.optBoolean("replace_all")
                val file = LinuxEnv.hostFile(env, path)
                if (!file.exists()) return Outcome("There is no file $path. Use $WRITE to create it.", true)
                val before = text(file) ?: return Outcome("$path is not a text file, or is over 2 MB.", true)
                if (old.isEmpty()) return Outcome("old_text is empty: use $WRITE for a whole file.", true)
                val n = Regex.escape(old).toRegex().findAll(before).count()
                if (n == 0) return Outcome("old_text was not found in $path: it must match the file exactly, spaces and line breaks included. Read the file with $READ, then try again.", true)
                if (n > 1 && !all) return Outcome("old_text is in $path $n times: give more of the lines around it so it is found once, or set replace_all.", true)
                val after = if (all) before.replace(old, new) else before.replaceFirst(old, new)
                file.writeText(after)
                val (added, removed) = Diff.counts(before, after)
                Outcome("Changed $path${if (n > 1) " ($n places)" else ""}: +$added −$removed lines.", false, path, before, after)
            }
            LIST -> {
                val path = absolute(arg("path", "folder", "dir") ?: ".", cwd)
                val depth = (arg("depth")?.toIntOrNull() ?: 2).coerceIn(1, 5)
                val root = LinuxEnv.hostFile(env, path)
                if (!root.isDirectory) return Outcome("$path is not a folder.", true)
                val out = StringBuilder("$path\n")
                var count = 0
                fun walk(dir: File, prefix: String, level: Int) {
                    val children = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name })) ?: return
                    for (c in children) {
                        if (count >= 500) return
                        count++
                        if (c.isDirectory) {
                            out.append(prefix).append(c.name).append("/\n")
                            if (c.name in SKIP) continue
                            if (level < depth) walk(c, "$prefix  ", level + 1)
                        } else out.append(prefix).append(c.name).append("  ").append(com.owlex.ai.files.FileKinds.sizeText(c.length())).append('\n')
                    }
                }
                walk(root, "  ", 1)
                if (count >= 500) out.append("… (more not shown)\n")
                Outcome(out.toString(), false)
            }
            SEARCH -> {
                val pattern = arg("pattern", "query", "regex") ?: return Outcome("Give a pattern to search for.", true)
                val path = absolute(arg("path", "folder") ?: ".", cwd)
                val glob = arg("glob", "include")?.let { g -> Regex("^" + g.split("*").joinToString(".*") { Regex.escape(it) } + "$") }
                val regex = runCatching { Regex(pattern) }.getOrElse { Regex(Regex.escape(pattern)) }
                val root = LinuxEnv.hostFile(env, path)
                val out = StringBuilder()
                var found = 0
                fun walk(f: File, rel: String) {
                    if (found >= 200) return
                    if (f.isDirectory) { if (f.name !in SKIP) f.listFiles()?.sortedBy { it.name }?.forEach { walk(it, if (rel.isEmpty()) it.name else "$rel/${it.name}") }; return }
                    if (glob != null && !glob.matches(f.name)) return
                    if (f.length() > 1_000_000) return
                    val content = text(f) ?: return
                    content.lineSequence().forEachIndexed { i, l ->
                        if (found < 200 && regex.containsMatchIn(l)) { found++; out.append("$path/$rel:${i + 1}: ").append(l.trim().take(200)).append('\n') }
                    }
                }
                if (root.isFile) walk(root, "") else walk(root, "")
                Outcome(if (found == 0) "Nothing matches $pattern in $path." else out.toString() + if (found >= 200) "… (first 200 matches)\n" else "", false)
            }
            else -> Outcome("There is no file tool $name.", true)
        }
    }.getOrElse { e -> AppLog.e("Files", "$name failed", e); Outcome("$name failed: ${e.message}", true) }

    // ---- Keeping each change, to show it and to put it back --------------------------

    fun save(id: Long, outcome: Outcome) {
        runCatching {
            File(store, "$id.after").writeText(outcome.after.orEmpty())
            if (outcome.existed) File(store, "$id.before").writeText(outcome.before.orEmpty()) else File(store, "$id.new").writeText("")
        }.onFailure { AppLog.w("Files", "Could not keep change $id: ${it.message}") }
    }

    /** The file before and after change [id] (before is null when the change created it). */
    fun versions(id: Long): Pair<String?, String>? {
        val after = File(store, "$id.after").takeIf { it.exists() }?.readText() ?: return null
        val before = File(store, "$id.before").takeIf { it.exists() }?.readText()
        return before to after
    }

    /** Puts the file back as it was before change [id]: one it created is deleted. */
    fun undo(env: LinuxEnv.Env, id: Long, path: String): String? = runCatching {
        val file = LinuxEnv.hostFile(env, path)
        if (File(store, "$id.new").exists()) { file.delete(); return null }
        val before = File(store, "$id.before").takeIf { it.exists() }?.readText() ?: return "This change can no longer be undone."
        file.parentFile?.mkdirs()
        file.writeText(before)
        null
    }.getOrElse { it.message ?: "Could not undo" }

    fun forget(ids: Collection<Long>) = ids.forEach { id -> listOf("before", "after", "new").forEach { File(store, "$id.$it").delete() } }

    // ---- How Owly is told about them --------------------------------------------------

    private fun fn(name: String, description: String, required: List<String>, props: JSONObject) = JSONObject()
        .put("name", name).put("description", description)
        .put("parametersJsonSchema", JSONObject().put("type", "object").put("required", JSONArray(required)).put("properties", props))

    private fun str(d: String) = JSONObject().put("type", "string").put("description", d)
    private fun int(d: String) = JSONObject().put("type", "integer").put("description", d)

    val declarations: List<JSONObject> get() = listOf(
        fn(READ, "Read a text file of this Linux, with line numbers. For a long file, read parts with offset and limit.", listOf("path"),
            JSONObject().put("path", str("The file, absolute or from the shell's folder")).put("offset", int("First line, from 1")).put("limit", int("How many lines (default 2000)"))),
        fn(WRITE, "Create a file, or replace a whole file, with this content. Folders are made as needed.", listOf("path", "content"),
            JSONObject().put("path", str("The file")).put("content", str("The whole content of the file"))),
        fn(EDIT, "Change part of a file: old_text (exactly as in the file, found once) becomes new_text. Read the file first.", listOf("path", "old_text", "new_text"),
            JSONObject().put("path", str("The file")).put("old_text", str("The exact text to replace, with enough lines around it to be found once"))
                .put("new_text", str("What replaces it")).put("replace_all", JSONObject().put("type", "boolean").put("description", "Replace every place it is found"))),
        fn(LIST, "List a folder's files and folders, a few levels deep (node_modules and .git are not opened).", emptyList(),
            JSONObject().put("path", str("The folder (default: the shell's folder)")).put("depth", int("Levels, 1 to 5 (default 2)"))),
        fn(SEARCH, "Search the text of files under a folder for a regular expression; gives file:line: text.", listOf("pattern"),
            JSONObject().put("pattern", str("A regular expression or plain words")).put("path", str("The folder (default: the shell's folder)"))
                .put("glob", str("Only files whose name matches, like *.py"))),
    )

    fun prompt(native: Boolean): String {
        val how = if (native) "call it" else "write a fenced block marked mcp with {\"tool\": \"<name>\", \"arguments\": {…}}, then stop and wait"
        return "\n\nFILES: to read, create or change files use your file tools ($READ, $WRITE, $EDIT, $LIST, $SEARCH; $how), never the shell: " +
            "no cat > file, heredocs, echo > file, tee or sed -i to write files. $EDIT changes only the part you give (old_text must match the " +
            "file exactly and be found once), so for a small change use it instead of writing the whole file again; read the file first. " +
            "$WRITE is for new files or when most of a file changes. The user sees every change with what was added and removed, and can undo it. " +
            "Use the shell (run) for everything else: installing, running, testing, git."
    }
}

/** The last file Owly changed, for the Code editor: it opens it and marks the new lines. */
object FileActivity {
    data class Change(val envKey: String, val path: String, val addedLines: Set<Int>, val at: Long = System.currentTimeMillis())
    private val _last = kotlinx.coroutines.flow.MutableStateFlow<Change?>(null)
    val last: kotlinx.coroutines.flow.StateFlow<Change?> = _last

    fun changed(envKey: String, path: String, addedLines: Set<Int>) { _last.value = Change(envKey, path, addedLines) }
}

/** Line differences between two texts, for the counts and the red and green view. */
object Diff {
    enum class Kind { Same, Added, Removed }
    data class Line(val kind: Kind, val oldNo: Int?, val newNo: Int?, val text: String)

    fun counts(before: String, after: String): Pair<Int, Int> {
        val lines = lines(before, after)
        return lines.count { it.kind == Kind.Added } to lines.count { it.kind == Kind.Removed }
    }

    fun lines(before: String, after: String): List<Line> {
        val a = if (before.isEmpty()) emptyList() else before.removeSuffix("\n").split("\n")
        val b = if (after.isEmpty()) emptyList() else after.removeSuffix("\n").split("\n")
        var start = 0
        while (start < a.size && start < b.size && a[start] == b[start]) start++
        var endA = a.size; var endB = b.size
        while (endA > start && endB > start && a[endA - 1] == b[endB - 1]) { endA--; endB-- }
        val out = ArrayList<Line>()
        for (i in 0 until start) out += Line(Kind.Same, i + 1, i + 1, a[i])
        val midA = a.subList(start, endA); val midB = b.subList(start, endB)
        if (midA.size.toLong() * midB.size > 4_000_000L) {
            // Too big to match line by line: all of the middle went, all of the new came.
            midA.forEachIndexed { i, t -> out += Line(Kind.Removed, start + i + 1, null, t) }
            midB.forEachIndexed { i, t -> out += Line(Kind.Added, null, start + i + 1, t) }
        } else {
            val n = midA.size; val m = midB.size
            val lcs = Array(n + 1) { IntArray(m + 1) }
            for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
                lcs[i][j] = if (midA[i] == midB[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
            var i = 0; var j = 0
            while (i < n || j < m) {
                when {
                    i < n && j < m && midA[i] == midB[j] -> { out += Line(Kind.Same, start + i + 1, start + j + 1, midA[i]); i++; j++ }
                    j < m && (i == n || lcs[i][j + 1] >= lcs[i + 1][j]) -> { out += Line(Kind.Added, null, start + j + 1, midB[j]); j++ }
                    else -> { out += Line(Kind.Removed, start + i + 1, null, midA[i]); i++ }
                }
            }
        }
        for (k in 0 until a.size - endA) out += Line(Kind.Same, endA + k + 1, endB + k + 1, a[endA + k])
        return out
    }
}
