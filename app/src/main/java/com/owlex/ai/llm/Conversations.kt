package com.owlex.ai.llm

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.owlex.ai.AppLog
import com.owlex.ai.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A saved chat, as the drawer lists it. */
data class Conversation(val id: String, val title: String, val updated: Long)

/**
 * The user's chats (those outside projects), like Claude's: each is kept in
 * files/chats/<id>.json, and files/chats/index.json lists them, newest first. A new chat
 * joins the list once its first message is sent.
 */
object Chats {
    private const val TAG = "Chats"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // One at a time, so the list is written in order.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private lateinit var app: Context

    /** The model picked in the composer, shared by every chat; saved in Settings. */
    var modelId by mutableStateOf<String?>(null)

    private val _list = MutableStateFlow<List<Conversation>>(emptyList())
    val list: StateFlow<List<Conversation>> = _list.asStateFlow()

    private val controllers = mutableMapOf<String, ChatController>()

    private val dir get() = File(app.filesDir, "chats")
    private val index get() = File(dir, "index.json")

    fun init(context: Context) {
        app = context.applicationContext
        modelId = Settings.chatModel(app)
        dir.mkdirs()
        _list.value = runCatching {
            val a = JSONArray(index.readText())
            (0 until a.length()).map { i ->
                a.getJSONObject(i).let { Conversation(it.getString("id"), it.getString("title"), it.getLong("updated")) }
            }
        }.getOrDefault(emptyList()).sortedByDescending { it.updated }
        AppLog.i(TAG, "${_list.value.size} chat(s)")
    }

    /** An id for a chat that does not exist yet. */
    fun newId(): String = "c" + System.currentTimeMillis().toString(36)

    fun byId(id: String?): Conversation? = _list.value.firstOrNull { it.id == id }

    /** The chat [id], read from its file the first time. */
    fun controller(id: String): ChatController = controllers.getOrPut(id) {
        ChatController(
            name = "chat $id",
            scope = scope,
            store = File(dir, "$id.json"),
            onSaved = { messages -> saved(id, messages) },
            connectorsScope = com.owlex.ai.mcp.Mcp.CHATS,
            systemPrompt = { CHAT_PROMPT }
        )
    }

    private fun saved(id: String, messages: List<ChatMessage>) {
        if (messages.isEmpty()) return
        val first = messages.firstOrNull { it.fromUser }?.text.orEmpty()
        _list.update { list ->
            val old = list.firstOrNull { it.id == id }
            val title = old?.title ?: titleOf(first)
            listOf(Conversation(id, title, System.currentTimeMillis())) + list.filter { it.id != id }
        }
        writeIndex()
    }

    fun rename(id: String, title: String) {
        val t = title.trim().ifEmpty { return }
        _list.update { list -> list.map { if (it.id == id) it.copy(title = t) else it } }
        writeIndex()
    }

    fun delete(id: String) {
        val controller = controllers.remove(id)
        controller?.stop()
        val known = controller?.messages?.toList()
        _list.update { list -> list.filter { it.id != id } }
        writeIndex()
        io.launch {
            val file = File(dir, "$id.json")
            // Its attached files go with it.
            val messages = known ?: runCatching { ChatStore.read(file) }.getOrDefault(emptyList())
            Attachments.delete(messages.flatMap { it.attachments })
            file.delete()
        }
    }

    private fun titleOf(text: String): String {
        val line = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        return if (line.length <= 40) line.ifEmpty { "New chat" } else line.take(40).trimEnd() + "…"
    }

    private fun writeIndex() {
        val snapshot = _list.value
        io.launch {
            runCatching {
                val a = JSONArray()
                snapshot.forEach { a.put(JSONObject().put("id", it.id).put("title", it.title).put("updated", it.updated)) }
                val tmp = File(dir, "index.json.tmp")
                tmp.writeText(a.toString())
                tmp.renameTo(index)
            }.onFailure { AppLog.e(TAG, "Could not save the chat list", it) }
        }
    }
}
