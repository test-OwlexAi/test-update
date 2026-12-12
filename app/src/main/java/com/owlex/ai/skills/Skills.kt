package com.owlex.ai.skills

import android.content.Context
import android.net.Uri
import com.owlex.ai.AppLog
import com.owlex.ai.linux.LinuxEnv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.ZipInputStream

/**
 * Skills: instructions for a kind of task, as a folder with a SKILL.md (a name and a short
 * description on top, then the instructions) and maybe scripts and other files beside it.
 * Added from GitHub, from a file (SKILL.md, .zip or .skill) or written in the app; each can be
 * turned on and off. Owly sees the name and description of those that are on, and reads a
 * skill's instructions with [TOOL] when a task needs it.
 */
object Skills {
    private const val TAG = "Skills"
    const val TOOL = "use_skill"

    /** A skill kept in the app; its files are in skills/<id>/. [source] is where it came from. */
    data class Skill(
        val id: String,
        val name: String,
        val description: String,
        val enabled: Boolean,
        val source: String,
        val added: Long,
        val files: Int = 0
    ) {
        /** "github:owner/repo@ref:path" for one from GitHub. */
        val fromGitHub: Boolean get() = source.startsWith("github:")
        val sourceLabel: String
            get() = when {
                fromGitHub -> "GitHub · " + source.removePrefix("github:").substringBefore('@') +
                    source.substringAfter('@').substringAfter(':', "").let { if (it.isEmpty()) "" else "/$it" }
                source == "file" -> "Uploaded file"
                else -> "Written in the app"
            }
    }

    /** One SKILL.md found in a GitHub repository or a .zip, to pick from when there are several. */
    data class Found(val path: String, val name: String, val description: String)

    class SkillError(message: String) : Exception(message)

    private lateinit var app: Context
    private val _list = MutableStateFlow<List<Skill>>(emptyList())
    val list: StateFlow<List<Skill>> = _list

    private val root get() = File(app.filesDir, "skills").apply { mkdirs() }
    private val index get() = File(root, "skills.json")

    fun init(context: Context) {
        app = context.applicationContext
        _list.value = runCatching {
            val a = JSONArray(index.readText())
            (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
                Skill(
                    o.getString("id"), o.getString("name"), o.optString("description"), o.optBoolean("enabled", true),
                    o.optString("source", "written"), o.optLong("added"), o.optInt("files")
                )
            }.filter { File(root, it.id).isDirectory }
        }.getOrDefault(emptyList())
    }

    private fun save() {
        val a = JSONArray()
        _list.value.forEach { s ->
            a.put(
                JSONObject().put("id", s.id).put("name", s.name).put("description", s.description).put("enabled", s.enabled)
                    .put("source", s.source).put("added", s.added).put("files", s.files)
            )
        }
        index.writeText(a.toString(1))
    }

    fun enabled(): List<Skill> = if (::app.isInitialized) _list.value.filter { it.enabled } else emptyList()

    fun setEnabled(id: String, on: Boolean) {
        _list.value = _list.value.map { if (it.id == id) it.copy(enabled = on) else it }
        save()
        AppLog.i(TAG, "${_list.value.firstOrNull { it.id == id }?.name}: ${if (on) "on" else "off"}")
    }

    fun delete(id: String) {
        val s = _list.value.firstOrNull { it.id == id } ?: return
        File(root, id).deleteRecursively()
        _list.value = _list.value.filter { it.id != id }
        save()
        AppLog.i(TAG, "Deleted ${s.name}")
    }

    fun dirOf(skill: Skill): File = File(root, skill.id)

    /** The whole SKILL.md of [skill], to read or edit. */
    fun textOf(skill: Skill): String = runCatching { File(dirOf(skill), "SKILL.md").readText() }.getOrDefault("")

    /** The files of [skill] beside SKILL.md, as paths inside its folder. */
    fun filesOf(skill: Skill): List<String> {
        val dir = dirOf(skill)
        return dir.walkTopDown().filter { it.isFile && it.name != "SKILL.md" }.map { it.relativeTo(dir).path }.sorted().toList()
    }

    // ---- SKILL.md ----

    /** The name and description in the front matter of a SKILL.md, and the instructions after it. */
    data class Parsed(val name: String?, val description: String?, val body: String)

    fun parse(text: String): Parsed {
        val t = text.removePrefix("﻿").replace("\r\n", "\n")
        if (!t.startsWith("---")) return Parsed(null, null, t.trim())
        val end = Regex("\n---[ \t]*(\n|$)").find(t, 3) ?: return Parsed(null, null, t.trim())
        val head = t.substring(3, end.range.first).trim('\n')
        val body = t.substring(end.range.last + 1).trim()
        val fields = mutableMapOf<String, String>()
        val lines = head.lines()
        var i = 0
        while (i < lines.size) {
            val m = Regex("""^([A-Za-z_][\w-]*):\s*(.*)$""").find(lines[i])
            if (m == null) { i++; continue }
            val key = m.groupValues[1].lowercase()
            var value = m.groupValues[2].trim()
            // A folded or literal block (">" or "|"), or a value that goes on in indented lines.
            val block = value.matches(Regex("[>|][+-]?"))
            if (block) value = ""
            val more = mutableListOf<String>()
            while (i + 1 < lines.size && (lines[i + 1].startsWith(" ") || lines[i + 1].startsWith("\t") || lines[i + 1].isBlank())) {
                more += lines[i + 1].trim(); i++
            }
            if (more.isNotEmpty()) value = (listOf(value) + more).filter { it.isNotEmpty() }.joinToString(" ")
            fields[key] = value.removeSurrounding("\"").removeSurrounding("'").replace("\\\"", "\"").trim()
            i++
        }
        return Parsed(fields["name"]?.ifBlank { null }, fields["description"]?.ifBlank { null }, body)
    }

    /** A SKILL.md with [name], [description] and [instructions]. */
    fun compose(name: String, description: String, instructions: String): String =
        "---\nname: ${name.trim().replace("\n", " ")}\ndescription: ${quoted(description.trim().replace("\n", " "))}\n---\n\n${instructions.trim()}\n"

    private fun quoted(s: String): String = if (s.contains(':') || s.contains('#') || s.startsWith("\"") || s.startsWith("'")) "\"" + s.replace("\"", "\\\"") + "\"" else s

    /** A name usable as a folder and by the model: "pdf-tools". */
    private fun slug(name: String): String =
        name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(48).ifEmpty { "skill" }

    private fun newId(name: String): String {
        val base = slug(name)
        var id = base
        var n = 2
        while (File(root, id).exists() || _list.value.any { it.id == id }) id = "$base-${n++}"
        return id
    }

    /**
     * Keeps the skill whose files are in [files] (paths inside the skill's folder, SKILL.md
     * among them). One with the same name and source is replaced (an update).
     */
    private fun keep(files: Map<String, ByteArray>, source: String, fallbackName: String): Skill {
        val md = files["SKILL.md"] ?: throw SkillError("No SKILL.md in it")
        val parsed = parse(String(md))
        val name = parsed.name ?: fallbackName
        val description = parsed.description ?: parsed.body.lineSequence().firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.take(200).orEmpty()
        if (parsed.body.isBlank()) throw SkillError("$name has no instructions")
        // The same skill again (from the same place on GitHub, or a file with the same name): an update.
        val old = when {
            source.startsWith("github:") -> _list.value.firstOrNull { it.source == source }
            source == "file" -> _list.value.firstOrNull { it.source == "file" && it.name.equals(name, true) }
            else -> null
        }
        val id = old?.id ?: newId(name)
        val dir = File(root, id)
        val temp = File(root, ".new-$id").apply { deleteRecursively(); mkdirs() }
        files.forEach { (path, bytes) ->
            val target = File(temp, path)
            if (!target.canonicalPath.startsWith(temp.canonicalPath + File.separator)) return@forEach
            target.parentFile?.mkdirs()
            target.writeBytes(bytes)
        }
        dir.deleteRecursively()
        if (!temp.renameTo(dir)) { temp.copyRecursively(dir, overwrite = true); temp.deleteRecursively() }
        val skill = Skill(id, name, description, old?.enabled ?: true, source, old?.added ?: System.currentTimeMillis(), files.size)
        _list.value = _list.value.filter { it.id != id } + skill
        save()
        AppLog.i(TAG, "${if (old != null) "Updated" else "Added"} $name (${files.size} files) from ${skill.sourceLabel}")
        return skill
    }

    // ---- Written in the app ----

    fun write(name: String, description: String, instructions: String, editing: Skill? = null): Skill {
        if (name.isBlank()) throw SkillError("Give the skill a name")
        if (instructions.isBlank()) throw SkillError("Write its instructions")
        val text = compose(name, description, instructions)
        return if (editing != null) saveText(editing, text) else keep(mapOf("SKILL.md" to text.toByteArray()), "written", name)
    }

    /** Saves [text] as the SKILL.md of [skill]; its name and description are read from it again. */
    fun saveText(skill: Skill, text: String): Skill {
        val parsed = parse(text)
        if (parsed.body.isBlank()) throw SkillError("Write its instructions")
        File(dirOf(skill), "SKILL.md").writeText(text)
        val updated = skill.copy(name = parsed.name ?: skill.name, description = parsed.description ?: skill.description)
        _list.value = _list.value.map { if (it.id == skill.id) updated else it }
        save()
        AppLog.i(TAG, "Edited ${updated.name}")
        return updated
    }

    // ---- From a file ----

    private const val MAX_FILES = 300
    private const val MAX_FILE = 4L * 1024 * 1024
    private const val MAX_TOTAL = 30L * 1024 * 1024

    /**
     * Adds the skills in the file at [uri]: a SKILL.md, or a .zip / .skill holding one folder or
     * several, each with a SKILL.md. Returns what was added.
     */
    suspend fun addFile(uri: Uri, fileName: String?): List<Skill> = withContext(Dispatchers.IO) {
        val bytes = app.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw SkillError("Could not read the file")
        if (bytes.size > MAX_TOTAL) throw SkillError("The file is too big (over 30 MB)")
        val zip = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        if (!zip) {
            val text = String(bytes)
            val name = parse(text).name ?: fileName?.substringBeforeLast('.')?.takeIf { !it.equals("SKILL", true) } ?: "My skill"
            return@withContext listOf(keep(mapOf("SKILL.md" to bytes), "file", name))
        }
        val entries = mutableMapOf<String, ByteArray>()
        var total = 0L
        ZipInputStream(bytes.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val path = e.name.replace('\\', '/').trimStart('/')
                if (e.isDirectory || path.split('/').any { it == ".." } || path.startsWith("__MACOSX/") || path.substringAfterLast('/').startsWith("._")) continue
                val data = z.readBytes()
                if (data.size > MAX_FILE) continue
                total += data.size
                if (total > MAX_TOTAL || entries.size >= MAX_FILES * 3) throw SkillError("The file holds too much (over 30 MB)")
                entries[path] = data
            }
        }
        val dirs = entries.keys.filter { it.substringAfterLast('/').equals("SKILL.md", true) }.map { it.substringBeforeLast('/', "") }
        if (dirs.isEmpty()) throw SkillError("No SKILL.md in this file")
        dirs.map { dir ->
            val prefix = if (dir.isEmpty()) "" else "$dir/"
            // Files of this skill only (not those of a skill inside it).
            val inner = dirs.filter { it != dir && (dir.isEmpty() || it.startsWith(prefix)) }.map { "$it/" }
            val files = entries.filterKeys { it.startsWith(prefix) && inner.none { n -> it.startsWith(n) } }
                .mapKeys { (k, _) -> k.removePrefix(prefix).let { if (it.equals("SKILL.md", true)) "SKILL.md" else it } }
            keep(files.entries.take(MAX_FILES).associate { it.key to it.value }, "file", dir.substringAfterLast('/').ifEmpty { fileName?.substringBeforeLast('.') ?: "Skill" })
        }
    }

    // ---- From GitHub ----

    /** owner, repository, branch (or null for the default one) and the folder in it. */
    data class Place(val owner: String, val repo: String, val ref: String?, val path: String)

    fun placeOf(input: String): Place? {
        val t = input.trim().removeSuffix("/").removeSuffix(".git")
        Regex("""^(?:https?://)?raw\.githubusercontent\.com/([^/]+)/([^/]+)/([^/]+)/(.+)$""").find(t)?.let { m ->
            val (o, r, ref, path) = m.destructured
            return Place(o, r, ref, path.removeSuffix("/SKILL.md").let { if (it.equals("SKILL.md", true)) "" else it })
        }
        Regex("""^(?:https?://)?(?:www\.)?github\.com/([^/\s]+)/([^/\s#?]+)(?:/(tree|blob)/([^/\s]+)(?:/(\S*))?)?""").find(t)?.let { m ->
            val o = m.groupValues[1]; val r = m.groupValues[2]
            val ref = m.groupValues[4].ifEmpty { null }
            var path = m.groupValues[5].substringBefore('?').substringBefore('#').trim('/')
            if (path.substringAfterLast('/').equals("SKILL.md", true)) path = path.substringBeforeLast('/', "")
            return Place(o, r, ref, path)
        }
        Regex("""^([A-Za-z0-9-]+)/([A-Za-z0-9._-]+)$""").find(t)?.let { m -> return Place(m.groupValues[1], m.groupValues[2], null, "") }
        return null
    }

    private fun get(url: String, accept: String = "application/vnd.github+json"): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "OwlexAi")
        c.setRequestProperty("Accept", accept)
        try {
            val code = c.responseCode
            if (code == 404) throw SkillError("Not found on GitHub (is the repository public, and the link right?)")
            if (code == 403 || code == 429) throw SkillError("GitHub refused for now (too many requests). Try again in a while.")
            if (code !in 200..299) throw SkillError("GitHub answered $code")
            return c.inputStream.use { it.readBytes() }
        } catch (e: java.io.IOException) {
            throw SkillError("Could not reach GitHub: ${e.message}")
        } finally {
            c.disconnect()
        }
    }

    private class Tree(val place: Place, val ref: String, val blobs: Map<String, Long>)

    private fun treeOf(place: Place): Tree {
        val ref = place.ref ?: JSONObject(String(get("https://api.github.com/repos/${place.owner}/${place.repo}"))).optString("default_branch", "main")
        val json = JSONObject(String(get("https://api.github.com/repos/${place.owner}/${place.repo}/git/trees/${enc(ref)}?recursive=1")))
        val a = json.optJSONArray("tree") ?: JSONArray()
        val blobs = (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optString("type") == "blob" }
            .associate { it.getString("path") to it.optLong("size") }
        return Tree(place, ref, blobs)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun raw(tree: Tree, path: String): ByteArray =
        get("https://raw.githubusercontent.com/${tree.place.owner}/${tree.place.repo}/${enc(tree.ref)}/" + path.split('/').joinToString("/") { enc(it) }, "*/*")

    private fun skillDirs(tree: Tree): List<String> {
        val base = tree.place.path
        return tree.blobs.keys.filter { it.substringAfterLast('/').equals("SKILL.md", true) }
            .map { it.substringBeforeLast('/', "") }
            .filter { base.isEmpty() || it == base || it.startsWith("$base/") }
            .sorted()
    }

    /** The skills at a GitHub link: one, or several to pick from (with their names and descriptions). */
    suspend fun look(input: String): List<Found> = withContext(Dispatchers.IO) {
        val place = placeOf(input) ?: throw SkillError("That is not a GitHub link. Paste one like github.com/owner/repo or a folder in it.")
        val tree = treeOf(place)
        val dirs = skillDirs(tree)
        if (dirs.isEmpty()) throw SkillError("No SKILL.md found there")
        coroutineScope {
            dirs.take(60).map { dir ->
                async {
                    val md = tree.blobs.keys.first { it.substringBeforeLast('/', "") == dir && it.substringAfterLast('/').equals("SKILL.md", true) }
                    val parsed = runCatching { parse(String(raw(tree, md))) }.getOrNull()
                    Found(dir, parsed?.name ?: dir.substringAfterLast('/').ifEmpty { place.repo }, parsed?.description.orEmpty())
                }
            }.awaitAll()
        }.also { lastTree = tree }
    }

    private var lastTree: Tree? = null

    /** Adds the skills in folders [dirs] of the GitHub link [input] (as [look] found them). */
    suspend fun addFromGitHub(input: String, dirs: List<String>, onProgress: (String) -> Unit = {}): List<Skill> = withContext(Dispatchers.IO) {
        val place = placeOf(input) ?: throw SkillError("That is not a GitHub link")
        val tree = lastTree?.takeIf { it.place == place } ?: treeOf(place)
        dirs.map { dir -> importDir(tree, dir, onProgress) }
    }

    private suspend fun importDir(tree: Tree, dir: String, onProgress: (String) -> Unit): Skill {
        val prefix = if (dir.isEmpty()) "" else "$dir/"
        val nested = skillDirs(tree).filter { it != dir && (dir.isEmpty() || it.startsWith(prefix)) }.map { "$it/" }
        val paths = tree.blobs.filter { (p, size) -> p.startsWith(prefix) && nested.none { p.startsWith(it) } && size <= MAX_FILE }.keys
            .filter { !it.contains("/.git/") && !it.startsWith(".git/") }
            .take(MAX_FILES)
        if (paths.sumOf { tree.blobs[it] ?: 0 } > MAX_TOTAL) throw SkillError("This skill is too big (over 30 MB)")
        val name = dir.substringAfterLast('/').ifEmpty { tree.place.repo }
        onProgress("Downloading $name (${paths.size} files)…")
        val files = coroutineScope {
            paths.chunked(8).flatMap { chunk ->
                chunk.map { p -> async { p.removePrefix(prefix).let { if (it.equals("SKILL.md", true)) "SKILL.md" else it } to raw(tree, p) } }.awaitAll()
            }.toMap()
        }
        val source = "github:${tree.place.owner}/${tree.place.repo}@${tree.place.ref ?: ""}:$dir"
        return keep(files, source, name)
    }

    /** Downloads [skill] again from GitHub (its newest version). */
    suspend fun update(skill: Skill): Skill = withContext(Dispatchers.IO) {
        if (!skill.fromGitHub) throw SkillError("Only a skill from GitHub can be updated")
        val rest = skill.source.removePrefix("github:")
        val (owner, repo) = rest.substringBefore('@').split('/', limit = 2).let { it[0] to it[1] }
        val ref = rest.substringAfter('@').substringBefore(':').ifEmpty { null }
        val dir = rest.substringAfter('@').substringAfter(':', "")
        val tree = treeOf(Place(owner, repo, ref, dir))
        if (dir !in skillDirs(tree)) throw SkillError("It is no longer on GitHub")
        importDir(tree, dir) {}
    }

    // ---- For Owly ----

    /** What Owly is told about the skills that are on (empty when none). */
    fun prompt(native: Boolean, read: Set<String> = emptySet()): String {
        val on = enabled()
        if (on.isEmpty()) return ""
        return "\n\nSKILLS: the user's instructions for kinds of tasks. When a task matches a skill below, first " +
            (if (native) "call $TOOL with its name" else "write a fenced block marked mcp with {\"tool\": \"$TOOL\", \"arguments\": {\"name\": \"…\"}}") +
            ", then follow the instructions it returns (do not guess them, and read a skill once per answer). Skills:\n" +
            on.take(40).joinToString("\n") { s ->
                if (s.id in read) "- ${s.name}: already read in this answer (its instructions are above): follow them, do not read it again"
                else "- ${s.name}: ${s.description.take(400)}"
            }
    }

    /** The use_skill function, for the skills that are on and not yet [read] in this answer. */
    fun declaration(read: Set<String> = emptySet()): JSONObject? {
        val on = enabled().filter { it.id !in read }
        if (on.isEmpty()) return null
        return JSONObject()
            .put("name", TOOL)
            .put("description", "Reads the instructions of one of the user's skills (see SKILLS), to follow them for this task.")
            .put(
                "parametersJsonSchema", JSONObject().put("type", "object").put("required", JSONArray().put("name")).put(
                    "properties", JSONObject().put("name", JSONObject().put("type", "string").put("enum", JSONArray().apply { on.take(40).forEach { put(it.name) } }))
                )
            )
    }

    fun find(name: String): Skill? {
        val on = enabled()
        return on.firstOrNull { it.name == name } ?: on.firstOrNull { it.name.equals(name.trim(), true) } ?: on.firstOrNull { slug(it.name) == slug(name) }
    }

    /**
     * The instructions of [skill] for Owly. In a Linux, its files are put in
     * /root/.owly/skills/<id>/ first, so its scripts can run there.
     */
    fun instructionsFor(skill: Skill, linux: LinuxEnv.Env?): String {
        val parsed = parse(textOf(skill))
        val files = filesOf(skill)
        val where = "/root/.owly/skills/${skill.id}"
        val about = when {
            files.isEmpty() -> ""
            linux != null -> {
                val copied = runCatching {
                    val target = LinuxEnv.hostFile(linux, where)
                    target.deleteRecursively()
                    dirOf(skill).copyRecursively(target, overwrite = true)
                    true
                }.onFailure { AppLog.w(TAG, "Could not put ${skill.name} in ${linux.key}: ${it.message}") }.getOrDefault(false)
                if (copied) "\n\nThe skill's files are in $where/ (paths in its instructions are relative to it): " +
                    files.take(80).joinToString(", ") + ". Read them with read_file and run its scripts from there when its instructions say so."
                else "\n\nIts files could not be put in this Linux: " + files.take(80).joinToString(", ")
            }
            else -> "\n\nIts files (" + files.take(80).joinToString(", ") + ") need a Linux: in this chat its scripts cannot run, " +
                "so do what you can without them and say so, or tell the user to use it in a project."
        }
        return "Skill \"${skill.name}\": follow these instructions for this task.\n\n${parsed.body}$about"
    }
}
