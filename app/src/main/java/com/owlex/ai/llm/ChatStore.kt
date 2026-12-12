package com.owlex.ai.llm

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Reads and writes a conversation as JSON, so a project's chat survives a restart. */
internal object ChatStore {
    fun read(file: File): List<ChatMessage> {
        if (!file.exists()) return emptyList()
        val array = JSONArray(file.readText())
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            ChatMessage(
                id = o.getLong("id"),
                fromUser = o.optBoolean("user"),
                text = o.optString("text"),
                note = o.optBoolean("note"),
                failed = o.optBoolean("failed"),
                file = o.optString("file").ifEmpty { null },
                added = o.optInt("added"),
                removed = o.optInt("removed"),
                undone = o.optBoolean("undone"),
                stats = o.optString("stats").ifEmpty { null },
                tool = o.optBoolean("tool"),
                command = o.optString("command").ifEmpty { null },
                distro = o.optString("distro").ifEmpty { null },
                exitCode = if (o.has("exit")) o.getInt("exit") else null,
                output = if (o.has("output")) o.getString("output") else null,
                cwd = o.optString("cwd").ifEmpty { null },
                voice = o.optBoolean("voice"),
                mcpTool = o.optString("mcp").ifEmpty { null },
                questions = o.optString("questions").ifEmpty { null },
                tasks = o.optString("tasks").ifEmpty { null },
                attachments = o.optJSONArray("files")?.let { files ->
                    (0 until files.length()).map { files.getJSONObject(it) }.map { f ->
                        Attachment(f.getString("path"), f.getString("name"), f.getString("mime"), f.optLong("size"))
                    }
                }.orEmpty()
            )
        }
    }

    fun write(file: File, messages: List<ChatMessage>) {
        val array = JSONArray()
        messages.forEach { m ->
            array.put(JSONObject().apply {
                put("id", m.id)
                if (m.fromUser) put("user", true)
                put("text", m.text)
                if (m.note) put("note", true)
                if (m.failed) put("failed", true)
                m.file?.let { put("file", it) }
                if (m.added > 0) put("added", m.added)
                if (m.removed > 0) put("removed", m.removed)
                if (m.undone) put("undone", true)
                m.stats?.let { put("stats", it) }
                if (m.tool) put("tool", true)
                m.command?.let { put("command", it) }
                m.distro?.let { put("distro", it) }
                m.exitCode?.let { put("exit", it) }
                m.output?.let { put("output", it) }
                m.cwd?.let { put("cwd", it) }
                if (m.voice) put("voice", true)
                m.mcpTool?.let { put("mcp", it) }
                m.questions?.let { put("questions", it) }
                m.tasks?.let { put("tasks", it) }
                if (m.attachments.isNotEmpty()) put("files", JSONArray().apply {
                    m.attachments.forEach { a ->
                        put(JSONObject().put("path", a.path).put("name", a.name).put("mime", a.mime).put("size", a.size))
                    }
                })
            })
        }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(array.toString())
        tmp.renameTo(file)
    }
}
