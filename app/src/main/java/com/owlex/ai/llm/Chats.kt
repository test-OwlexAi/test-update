package com.owlex.ai.llm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.owlex.ai.AppLog
import java.io.File
import com.owlex.ai.linux.LinuxEnv
import com.owlex.ai.mcp.Mcp
import com.owlex.ai.mcp.McpCatalog
import com.owlex.ai.mcp.McpResult
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

data class ChatMessage(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    /** True while the reply is still being written. */
    val streaming: Boolean = false,
    /** A note from the app (no model, an error), not a real reply: left out of the history. */
    val note: Boolean = false,
    /** Model and speed of a finished reply, shown under it. */
    val stats: String? = null,
    /** Output of a Linux command the model ran: sent back to the model as the next turn. */
    val tool: Boolean = false,
    /** For a command: what ran, where, and how it ended (null while it runs). */
    val command: String? = null,
    val distro: String? = null,
    val exitCode: Int? = null,
    val output: String? = null,
    /** The folder the command started in. */
    val cwd: String? = null,
    /** While waiting: why (Google busy, trying again). Not saved. */
    val status: String? = null,
    /** Pictures and documents the user attached to this message. */
    val attachments: List<Attachment> = emptyList(),
    /** Said, not typed: shown with a mic, its recording (if any) plays when tapped. */
    val voice: Boolean = false,
    /** For a connector's tool Owly used: its full name, "github.search_repositories"; [command] holds the arguments. */
    val mcpTool: String? = null,
    /** For a step that needs the user's OK: "ask" while waiting, then "allowed" or "denied". Not saved while asking. */
    val permission: String? = null,
    /** For Owly's questions to the user: a JSON list of {question, options, multiple}; the answers are in [text]. */
    val questions: String? = null,
    /** Owly's task list at this point: a JSON list of {title, status}; not shown as a step. */
    val tasks: String? = null,
    /** For Owly's suggestion to add a connector: the catalog id (the step asks the user). */
    val install: String? = null,
    /** A note that the answer stopped on a problem: "Try again" goes on from there. */
    val failed: Boolean = false,
    /** For Owly's file tools: the file (in the Linux), and for a change the lines added and removed. */
    val file: String? = null,
    val added: Int = 0,
    val removed: Int = 0,
    /** The change was put back by the user. */
    val undone: Boolean = false
)

/** One turn of the history sent to the model: system, user or assistant. */
data class Turn(val role: String, val text: String, val attachments: List<Attachment> = emptyList())

/** One conversation: its messages, and sending them to the picked Gemini model. */
class ChatController(
    private val name: String,
    private val scope: CoroutineScope,
    /** The Linux this conversation works in (a project's own), or null for none. */
    private val linux: () -> LinuxEnv.Env? = { null },
    /** Where the messages are kept between launches, or null to keep them in memory only. */
    private val store: File? = null,
    /** Called on the main thread after the messages were saved. */
    private val onSaved: (List<ChatMessage>) -> Unit = {},
    /** Which connectors are on here: [Mcp.CHATS] or "project-<id>"; null for none. */
    val connectorsScope: String? = null,
    private val systemPrompt: () -> String
) {
    val messages = mutableStateListOf<ChatMessage>()
    var busy by mutableStateOf(false)
        private set
    private var job: Job? = null

    /** The user's answer to a step that asked for permission. */
    enum class Answer { Once, Always, Deny }
    private val waiting = mutableMapOf<Long, CompletableDeferred<Answer>>()

    /** Owly's task list for the latest answer: empty when it keeps none (or the user wrote since). */
    val currentTasks: List<Pair<String, String>>
        get() {
            val lastUser = messages.indexOfLast { it.fromUser }
            val at = messages.indexOfLast { it.tasks != null }
            if (at < 0 || at < lastUser) return emptyList()
            return runCatching {
                val a = JSONArray(messages[at].tasks)
                (0 until a.length()).map { a.getJSONObject(it).let { t -> t.getString("title") to t.getString("status") } }
            }.getOrDefault(emptyList())
        }

    /** Where this conversation's permissions are kept: chats, or its project. */
    val permissionsScope: String get() = connectorsScope ?: Mcp.CHATS

    /** The user answered the step [id] that asked for permission. */
    fun answer(id: Long, answer: Answer) {
        waiting.remove(id)?.complete(answer)
    }

    /**
     * May Owly do the step [id] ([kind]; [tool] for a connector's)? Follows the choice for
     * this chat or project, or asks the user on the step itself and waits for the answer.
     */
    private suspend fun permitted(id: Long, kind: Permissions.Kind, tool: String? = null): Boolean {
        val where = permissionsScope
        when (Permissions.mode(where, kind)) {
            Permissions.Mode.Allow -> return true
            Permissions.Mode.Deny -> {
                AppLog.i(TAG, "$name: ${kind.label} is always denied here")
                update(id) { it.copy(permission = "denied") }
                return false
            }
            Permissions.Mode.Ask -> if (tool != null && Permissions.allowedForGood(where, tool)) return true
        }
        val reply = CompletableDeferred<Answer>()
        waiting[id] = reply
        update(id) { it.copy(permission = "ask") }
        AppLog.i(TAG, "$name: asking the user to ${kind.doing}${tool?.let { " ($it)" } ?: ""}")
        val answer = try { reply.await() } finally { waiting.remove(id) }
        AppLog.i(TAG, "$name: the user answered $answer")
        if (answer == Answer.Always) {
            if (tool != null) Permissions.allowForGood(where, tool) else Permissions.setMode(where, kind, Permissions.Mode.Allow)
        }
        update(id) { it.copy(permission = if (answer == Answer.Deny) "denied" else "allowed") }
        return answer != Answer.Deny
    }

    init {
        store?.let { file -> runCatching { messages += ChatStore.read(file) }.onFailure { AppLog.e(TAG, "$name: could not read the chat", it) } }
    }

    /** Writes the finished messages to [store]. */
    private fun save() {
        val snapshot = messages.filter { !it.streaming }
        onSaved(snapshot)
        val file = store ?: return
        scope.launch(Dispatchers.IO) {
            // A project deleted while its answer was stopping: nothing to save it in.
            if (file.parentFile?.isDirectory == false) return@launch
            runCatching { ChatStore.write(file, snapshot) }.onFailure { AppLog.e(TAG, "$name: could not save the chat", it) }
        }
    }

    /**
     * Sends a recorded voice message: Google writes down what was said, which is the message
     * Owly answers; the recording stays with it, to play back.
     */
    fun sendVoice(audio: Attachment, model: Gemini.Model?) {
        if (busy) return
        if (model == null) { send("", null); return }
        val id = System.nanoTime()
        messages += ChatMessage(id, fromUser = true, text = "", attachments = listOf(audio), voice = true, status = "Writing down what you said…")
        job = scope.launch {
            busy = true
            val text = try {
                Gemini.transcribe(model.id, audio, languageHint())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(TAG, "$name: could not write down a voice message: ${e.message}")
                null
            }
            update(id) { it.copy(text = text ?: "(voice message)", status = null) }
            AppLog.i("Chat", "$name · user (voice, ${audio.size / 1024} KB): ${text ?: "not written down"}")
            save()
            busy = false
            reply(model)
        }
    }

    /** Writes down a recording, for the user to edit before sending. */
    suspend fun transcribe(audio: Attachment, model: Gemini.Model): String = Gemini.transcribe(model.id, audio, languageHint())

    /**
     * What the speaker has been saying lately, so a word that is hard to hear is not
     * written down in some other language: Arabic stays Arabic unless it clearly is not.
     */
    private fun languageHint(): String {
        val recent = messages.filter { it.fromUser && it.text.isNotBlank() && it.text != "(voice message)" }
            .takeLast(4).joinToString(" / ") { it.text.take(120) }
        val phone = java.util.Locale.getDefault().getDisplayLanguage(java.util.Locale.ENGLISH)
        return "The speaker's phone is set to $phone." +
            (if (recent.isNotEmpty()) " Their recent messages: \"$recent\"." else "") +
            " They most likely speak the same language again: write it in that language and script. " +
            "Use another language only when it is clearly spoken in the recording; never guess one from a few unclear sounds."
    }

    fun send(text: String, model: Gemini.Model?, attachments: List<Attachment> = emptyList(), voice: Boolean = false) {
        if (busy) return
        messages += ChatMessage(System.nanoTime(), fromUser = true, text = text, attachments = attachments, voice = voice)
        AppLog.i("Chat", "$name · user: $text" + if (attachments.isEmpty()) "" else " [attached: ${attachments.joinToString { it.name }}]")
        // In a project, the files are also put in its Linux, where Owly's commands can use them.
        linux()?.let { env ->
            attachments.forEach { a ->
                runCatching {
                    val target = File(File(env.rootfs, "root/uploads").apply { mkdirs() }, a.name)
                    a.file.copyTo(target, overwrite = true)
                }.onFailure { AppLog.w(TAG, "$name: could not put ${a.name} in the Linux: ${it.message}") }
            }
        }
        save()
        reply(model)
    }

    /** Writes the last reply again (the model samples, so it comes out different). */
    fun regenerate(model: Gemini.Model?) {
        if (busy) return
        val last = messages.lastOrNull() ?: return
        if (last.fromUser) return
        // Everything after the user's last message: replies and command outputs.
        while (messages.isNotEmpty() && !messages.last().fromUser) messages.removeAt(messages.lastIndex)
        reply(model)
    }

    /**
     * What the model is sent: the system prompt, then the newest turns that fit in
     * the model's own budget ([Quota.historyChars]), so a long chat does not use up its free
     * tokens per minute nor go past what it can read.
     */
    private fun history(modelId: String, tools: String = ""): List<Turn> {
        val budget = Quota.historyChars(modelId)
        // Only the newest attachments are sent again with each request: older ones are named.
        // A voice message goes as its written words: its recording is not sent again.
        val withFiles = messages.filter { it.fromUser && !it.voice && it.attachments.isNotEmpty() }.takeLast(3).map { it.id }.toSet()
        val inLinux = linux() != null
        val shown = messages.filter { !it.note && !it.streaming }
        // The newest step results go whole; older long ones are shortened, so a long answer keeps
        // its beginning (the user's request) instead of losing it to the size budget.
        val recentSteps = shown.filter { it.tool }.takeLast(6).map { it.id }.toSet()
        val pairs = shown.map {
            it to when {
                it.tool && it.tasks != null -> Turn("user", "(A note from the app, not to be repeated in your words: ${it.text})")
                it.tool && it.questions != null -> Turn("user", "The user's answers to your questions:\n" + it.text)
                // What Owly called is said with its result: its own call is not shown back to it (it would
                // copy it as text), and without it the model forgot it had already done the step and did it again.
                it.tool && it.mcpTool == "undo" -> Turn("user", it.text)
                it.tool && it.mcpTool == com.owlex.ai.skills.Skills.TOOL -> Turn("user", "You read a skill (already done; do not read it again in this answer). " + it.text)
                it.tool && it.mcpTool != null -> Turn("user", "You called the tool ${it.mcpTool}" +
                    (it.command?.let { c -> " with " + shortArgs(c) } ?: "") + ". Its result (already done, do not repeat it):\n" + it.text)
                it.tool -> Turn("user", "You ran this command" + (it.command?.let { c -> ":\n" + c.take(300) + (if (c.length > 300) "…" else "") } ?: "") +
                    "\nIts output (already done, do not repeat it):\n" + it.text)
                it.fromUser && it.voice -> Turn("user", it.text)
                it.fromUser -> {
                    val names = it.attachments.joinToString { a -> a.name }
                    val where = if (inLinux && it.attachments.isNotEmpty()) {
                        "\n(Attached files are also in this Linux: " + it.attachments.joinToString { a -> "/root/uploads/${a.name}" } + ")"
                    } else ""
                    if (it.id in withFiles) Turn("user", it.text + where, it.attachments)
                    else Turn("user", it.text + (if (names.isNotEmpty()) "\n(Earlier attached: $names)" else "") + where)
                }
                // Tool blocks are left out of Owly's own words (the result that follows says what ran):
                // shown back to it, it would copy them as text instead of calling the tool.
                else -> Turn("assistant", MCP_BLOCK.replace(ASK_BLOCK.replace(TASKS_BLOCK.replace(it.text, ""), ""), "").replace(CALLED, "").trim())
            }
        }.filter { (_, t) -> t.role != "assistant" || t.text.isNotBlank() }.map { (m, t) ->
            val shorten = m.tool && m.id !in recentSteps && m.mcpTool != com.owlex.ai.skills.Skills.TOOL && m.tasks == null && m.questions == null && t.text.length > 3_000
            m to if (shorten) t.copy(text = t.text.take(2_000) + "\n… (${t.text.length - 2_800} characters of this older result left out to save space: read or run it again if you need them)\n" + t.text.takeLast(800)) else t
        }
        val turns = pairs.map { it.second }
        // The request this answer works on is always sent, even when its steps fill the budget:
        // without it the model said it could no longer see what it was asked.
        val askAt = pairs.indexOfLast { (m, _) -> m.fromUser && !m.tool }
        val reserve = turns.getOrNull(askAt)?.text?.length ?: 0
        var size = 0
        var from = turns.size
        while (from > 0 && size + turns[from - 1].text.length <= budget - reserve) size += turns[--from].text.length
        // Start at a message of the user's, so the model sees a whole exchange.
        while (from < turns.size - 1 && turns[from].role != "user") from++
        val start = from.coerceAtMost(maxOf(turns.size - 1, 0))
        val kept = turns.subList(start, turns.size)
        val pinned = if (askAt in 0 until start) listOf(
            turns[askAt],
            Turn("user", "(The first steps of this answer were left out to save space. What they made is still there: look at the files and the Linux instead of guessing, and go on with the request above.)")
        ) else emptyList()
        val note = if (from > 0 && askAt != 0) listOf(Turn("user", "(Older messages of this chat were left out to save space.)")) else emptyList()
        // After "Try again" the last turn can be Owly's own: it is asked to go on.
        val goOn = if (kept.lastOrNull()?.role == "assistant" || resuming) {
            resuming = false
            listOf(Turn("user", "(Go on from where you stopped: finish the remaining tasks, then give your answer. Do not start over or redo what is done.)"))
        } else emptyList()
        return listOf(Turn("system", systemPrompt() + tools)) + note + pinned + kept + goOn
    }

    /** One part of what the next request sends, for the usage sheet. */
    data class ContextPart(val label: String, val tokens: Int, val sent: Boolean = true)

    /** The messages sent with the next request, the biggest first, for the usage sheet. */
    data class MessageSize(val label: String, val tokens: Int)

    /**
     * What the next request would hold, in tokens (about 3 characters each): the
     * conversation, command output, attached files and Owly's instructions, and what was
     * left out of an old, long chat to save space.
     */
    fun contextUsage(modelId: String? = null): Pair<List<ContextPart>, List<MessageSize>> {
        val budget = modelId?.let(Quota::historyChars) ?: HISTORY_CHARS
        val withFiles = messages.filter { it.fromUser && !it.voice && it.attachments.isNotEmpty() }.takeLast(3).map { it.id }.toSet()
        val shown = messages.filter { !it.note && !it.streaming }
        var size = 0
        var from = shown.size
        while (from > 0 && size + shown[from - 1].text.length <= budget) size += shown[--from].text.length
        val kept = shown.drop(from)
        val left = shown.take(from)
        fun tokens(text: String) = (text.length + 2) / 3
        val talk = kept.filter { !it.tool }.sumOf { tokens(it.text) }
        val output = kept.filter { it.tool }.sumOf { tokens(it.text) + 4 }
        val files = kept.filter { it.id in withFiles }.sumOf { m -> m.attachments.sumOf { Attachments.tokensOf(it) } }
        val system = tokens(systemPrompt())
        val connectors = tokens(toolsPrompt)
        val parts = listOf(
            ContextPart("Messages", talk),
            ContextPart("Command output", output),
            ContextPart("Attached files", files),
            ContextPart("Owly's instructions", system),
            ContextPart("Connector tools", connectors),
            ContextPart("Left out (older)", left.sumOf { tokens(it.text) }, sent = false)
        )
        val sizes = kept.map { m ->
            val who = when { m.tool -> "Output"; m.fromUser -> "You"; else -> "Owly" }
            val first = m.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(40) ?: "(empty)"
            MessageSize("$who · $first", tokens(m.text) + if (m.id in withFiles) m.attachments.sumOf { Attachments.tokensOf(it) } else 0)
        }.sortedByDescending { it.tokens }
        return parts to sizes
    }

    /** What Owly was last told about the connectors' tools: counted in the usage sheet. */
    private var toolsPrompt = ""

    /** The Linux local connectors run in: the project's own, or the one in use. */
    private fun connectorsLinux(): LinuxEnv.Env? = linux() ?: LinuxEnv.selectedDistro()?.let(LinuxEnv::envOf)

    private fun reply(model: Gemini.Model?) {
        if (model == null) {
            messages += ChatMessage(
                System.nanoTime(), fromUser = false, note = true,
                text = "No model yet. Add your free Google AI key in Settings (menu → Settings → Google AI), then pick a model below."
            )
            return
        }
        job = scope.launch {
            busy = true
            try {
                var tools: List<Mcp.Offered> = emptyList()
                // Task-list updates in a row with nothing else done: some models only send the list again and again.
                var listOnly = 0
                deniedNow.clear(); doneNow = 0; refusedNow = 0; skillsRead.clear()
                var starting: List<String> = emptyList()
                var failedNote = ""
                // Set when the answer ends by itself (its last words, or a stop with a note).
                var ended = false
                // The model may run Linux commands: write, run what it asked, write again.
                for (step in 0 until MAX_COMMANDS + 1) {
                    val linux = linux()
                    val replyId = System.nanoTime()
                    messages += ChatMessage(replyId, fromUser = false, text = "", streaming = true)
                    // Connectors: connected once per answer, their tools told to Owly.
                    if (step == 0) {
                        val scopeKey = connectorsScope
                        // Connectors the user always denies are not offered at all.
                        val connectorsDenied = Permissions.mode(permissionsScope, Permissions.Kind.Connectors) == Permissions.Mode.Deny
                        if (scopeKey != null && !connectorsDenied && Mcp.enabledFor(scopeKey).isNotEmpty()) {
                            val (found, failed, later) = Mcp.toolsFor(scopeKey, connectorsLinux()) { line ->
                                scope.launch { update(replyId) { if (it.streaming) it.copy(status = line) else it } }
                            }
                            update(replyId) { it.copy(status = null) }
                            tools = found
                            failedNote = if (failed.isNotEmpty()) "\n(These connectors do not work now and were set aside: ${failed.joinToString().take(1200)}. Do not wait for them: " +
                                "if the task needs what one of them does, ask to add another connector that does the same job (see CONNECTORS YOU CAN ADD), or do it with your other tools; say in one line why it failed.)" else ""
                            starting = later
                            toolsPrompt = Mcp.promptFor(found, native = nativeCalls && Gemini.canCallFunctions(model.id)) + failedNote + startingNote(starting)
                        } else toolsPrompt = ""
                    } else if (starting.isNotEmpty()) {
                        // Connectors that were still starting: their tools join as soon as they are up.
                        val scopeKey = connectorsScope
                        if (scopeKey != null) {
                            val now = Mcp.readyTools(scopeKey, connectorsLinux())
                            if (now.size > tools.size) {
                                val names = now.map { it.server.name }.toSet()
                                starting = starting.filter { it !in names }
                                AppLog.i(TAG, "$name: ${names.joinToString()} ready now; ${now.size} tools")
                                tools = now
                                toolsPrompt = Mcp.promptFor(now, native = nativeCalls && Gemini.canCallFunctions(model.id)) + failedNote + startingNote(starting)
                            }
                        }
                    }
                    // A tool the user refused is not offered again in this answer: the model kept asking for it.
                    if (deniedNow.isNotEmpty() && tools.any { it.fullName in deniedNow }) {
                        tools = tools.filter { it.fullName !in deniedNow }
                        toolsPrompt = Mcp.promptFor(tools, native = nativeCalls && Gemini.canCallFunctions(model.id)) + failedNote + startingNote(starting)
                    }
                    val latest = AtomicReference("")
                    // Gemini's own function calling for connectors and questions where the model has
                    // it: no tool block is written as text, which Google's filter sometimes stops.
                    val native = nativeCalls && Gemini.canCallFunctions(model.id)
                    // After two task-list updates in a row with nothing done, the list is put away until
                    // Owly does a step: some models only send the list again and again.
                    val listAllowed = listOnly < 1
                    val canAdd = suggestable()
                    val functions = if (native) declarations(tools, withTasks = listAllowed, withFiles = linux != null).apply {
                        if (canAdd.isNotEmpty()) put(suggestDeclaration(canAdd))
                        com.owlex.ai.skills.Skills.declaration(skillsRead)?.let { put(it) }
                    } else null
                    val prompt = toolsPrompt + questionsPrompt(native) + suggestPrompt(canAdd, native) + (if (linux != null) FileTools.prompt(native) else NO_LINUX_PROMPT) + com.owlex.ai.skills.Skills.prompt(native, skillsRead) + if (listAllowed) "" else
                        "\n\nThe task list is already shown and cannot be sent now. Do the task in progress itself: run a command or call a tool for it."
                    // A task-list update does not end the reply: it comes with the step's own call, in one request.
                    val stopWhen = { text: String ->
                        (linux != null && RUN_BLOCK.containsMatchIn(text)) || MCP_BLOCK.findAll(text).any { !isTasksCall(it) } || ASK_BLOCK.containsMatchIn(text)
                    }
                    val onText = { text: String ->
                        latest.set(text)
                        // Updates still queued after the reply ended must not undo its final text.
                        scope.launch { update(replyId) { if (it.streaming) it.copy(text = text, status = null) else it } }
                        Unit
                    }
                    val onWait = { line: String? ->
                        scope.launch { update(replyId) { if (it.streaming) it.copy(status = line) else it } }
                        Unit
                    }
                    suspend fun ask(m: Gemini.Model, temperature: Float = Gemini.temperature()): String = try {
                        Gemini.generate(m.id, history(m.id, prompt), temperature, stopWhen, onText, onWait, functions?.takeIf { native && m.id == model.id })
                    } catch (e: IllegalStateException) {
                        // A tool's description Google will not take: once more with tools as text.
                        if (functions == null || !(e.message.orEmpty().contains("function", true) || e.message.orEmpty().contains("schema", true) ||
                                e.message.orEmpty().contains("parameter", true) || e.message.orEmpty().contains("Invalid", true))) throw e
                        AppLog.w(TAG, "$name: Google refused the functions (${e.message}); tools as text from now on")
                        nativeCalls = false
                        Gemini.generate(m.id, history(m.id, Mcp.promptFor(tools) + questionsPrompt(false)), temperature, stopWhen, onText, onWait)
                    }
                    var used: Gemini.Model = model
                    // With connectors in use, the answer stays with the picked model: another one would
                    // not know the tools' results the same way, and the user chose this one.
                    val switchModels = tools.isEmpty()
                    val stats = try {
                        try {
                            ask(model)
                        } catch (e: Gemini.Blocked) {
                            // Google's filter sometimes stops a harmless reply at its first word: once more,
                            // a little differently, then (without connectors) with another model.
                            AppLog.w(TAG, "$name: ${e.message}; asking once more")
                            // What was written stays on the page until the new words come.
                            latest.set(""); onWait("Trying again…")
                            try {
                                ask(model, (Gemini.temperature() + 0.3f).coerceAtMost(1.2f))
                            } catch (again: Gemini.Blocked) {
                                if (!switchModels) throw again
                                AppLog.w(TAG, "$name: blocked again; asking another model")
                                latest.set(""); onWait("Trying another model…")
                                withOther(model, again) { other ->
                                    used = other
                                    Gemini.generate(other.id, history(other.id, prompt), Gemini.temperature(), stopWhen, onText, onWait)
                                }
                            }
                        }
                    } catch (e: Gemini.Busy) {
                        if (!switchModels) throw e
                        // Still busy after the retries: this reply goes to another free model.
                        withOther(model, e) { other ->
                            AppLog.w(TAG, "$name: ${model.id} busy, using ${other.id}")
                            used = other
                            onWait("${model.name} is busy, asking ${other.name}…")
                            Gemini.generate(other.id, history(other.id, prompt), Gemini.temperature(), stopWhen, onText, onWait)
                        }
                    }
                    val raw = latest.get()
                    // Task-list updates are taken out of the reply: the newest one is kept, and the step
                    // that came with it (if any) is done in this same turn.
                    val listBlocks = (TASKS_BLOCK.findAll(raw) + MCP_BLOCK.findAll(raw).filter(::isTasksCall)).sortedBy { it.range.first }.toList()
                    val firstOther = listOfNotNull(
                        if (linux != null) RUN_BLOCK.find(raw) else null, MCP_BLOCK.findAll(raw).firstOrNull { !isTasksCall(it) }, ASK_BLOCK.find(raw)
                    ).minOfOrNull { it.range.first }
                    val newList = listBlocks.lastOrNull { firstOther == null || it.range.first < firstOther }
                    var written = raw
                    for (b in listBlocks.reversed()) written = written.removeRange(b.range)
                    // The app's own notes, copied by the model into its words: taken out.
                    written = APP_ECHO.replace(written, "").replace(Regex("\n{3,}"), "\n\n")
                    // A shell command sent as a tool ("run", "bash"…) is run as a command.
                    if (linux != null) written = MCP_BLOCK.replace(written) { m -> shellCallOf(m.groupValues[1], tools)?.let { "```run\n$it\n```" } ?: m.value }
                    val more = step < MAX_COMMANDS
                    val run = if (linux != null && more) RUN_BLOCK.find(written) else null
                    val useTool = if (more) MCP_BLOCK.find(written) else null
                    val question = if (more) ASK_BLOCK.find(written) else null
                    // The first block wins; what follows it is made up.
                    val block = listOfNotNull(run, useTool, question).minByOrNull { it.range.first }
                    val command = run?.takeIf { it === block }
                    val shown = (block?.let { written.substring(0, it.range.last + 1) } ?: written).trim()
                    update(replyId) { it.copy(text = shown, streaming = false, stats = "${used.name} · $stats", status = null) }
                    AppLog.i("Chat", "$name · Owly (${used.id}): $shown")
                    if (newList != null) {
                        val args = runCatching { JSONObject(newList.groupValues[1].trim()) }.getOrNull() ?: JSONObject()
                        updateTasks(args.optJSONObject("arguments") ?: args, listOnly, withStep = block != null)
                    }
                    if (block == null && newList != null) {
                        listOnly++
                        if (listOnly >= 5) {
                            AppLog.w(TAG, "$name: only task-list updates $listOnly times in a row; stopping")
                            messages += ChatMessage(
                                System.nanoTime(), fromUser = false, note = true, failed = true,
                                text = "Owly stopped: it only kept updating the task list."
                            )
                            ended = true
                            break
                        }
                        continue
                    }
                    listOnly = 0
                    if (block != null && block === question) {
                        askUser(runCatching { JSONObject(question.groupValues[1].trim()) }.getOrNull() ?: JSONObject())
                        continue
                    }
                    if (block != null && block === useTool) {
                        val parsed = runCatching { JSONObject(useTool.groupValues[1].trim()) }.getOrNull()
                        if (parsed?.optString("tool") == ASK_TOOL) askUser(parsed.optJSONObject("arguments") ?: JSONObject())
                        else if (parsed?.optString("tool") == com.owlex.ai.skills.Skills.TOOL) useSkill(parsed.optJSONObject("arguments") ?: JSONObject(), linux)
                        else if (linux != null && parsed != null && fileToolOf(parsed) != null) useFileTool(linux, fileToolOf(parsed)!!, parsed.optJSONObject("arguments") ?: parsed.optJSONObject("args") ?: JSONObject())
                        else if (parsed?.optString("tool") == SUGGEST_TOOL) {
                            val (stepId, added) = suggestConnector(parsed.optJSONObject("arguments") ?: JSONObject())
                            if (added != null) {
                                // Its tools join this answer at once (a first start in Linux can take minutes).
                                val (found, failed, later) = Mcp.toolsFor(connectorsScope!!, connectorsLinux(), waitMs = 150_000) { line ->
                                    scope.launch { update(stepId) { if (it.streaming) it.copy(status = line) else it } }
                                }
                                tools = found
                                starting = (starting + later).distinct()
                                val mine = found.filter { it.server.id == added.id }
                                val error = failed.firstOrNull { it.startsWith(added.name) }
                                val text = when {
                                    mine.isNotEmpty() -> "The user added ${added.name}. Its tools are yours now: ${mine.joinToString { it.fullName }.take(1500)}. Use them for the task."
                                    error != null -> "${added.name} could not start ($error) and was put in the Not working list. Tell the user in one line, then at once " +
                                        "ask to add another connector that does the same job (see CONNECTORS YOU CAN ADD), or do it with your other tools."
                                    else -> "${added.name} was added and is still starting; its tools come as soon as it is ready. Go on with the rest meanwhile."
                                }
                                if (mine.isNotEmpty()) doneNow++
                                AppLog.i(TAG, "$name: ${added.name} added by suggestion; ${mine.size} tools")
                                update(stepId) { it.copy(text = text, streaming = false, status = null, exitCode = if (error != null) 1 else 0, output = text) }
                                toolsPrompt = Mcp.promptFor(tools, native = nativeCalls && Gemini.canCallFunctions(model.id)) + failedNote + startingNote(starting)
                            }
                        }
                        else useConnector(useTool.groupValues[1], tools)
                        continue
                    }
                    if (command == null) {
                        // Every step was refused: whatever the reply says, nothing was changed.
                        if (refusedNow > 0 && doneNow == 0) {
                            AppLog.w(TAG, "$name: $refusedNow steps refused, none done")
                            messages += ChatMessage(
                                System.nanoTime(), fromUser = false, note = true,
                                text = "Nothing was changed: every step Owly tried in this answer was not allowed. You can change this in + → Permissions."
                            )
                        }
                        // On the last step allowed, a step still asked for means the work is not done.
                        ended = more || (RUN_BLOCK.find(written) == null && MCP_BLOCK.find(written) == null && ASK_BLOCK.find(written) == null)
                        break
                    }

                    val toolId = System.nanoTime()
                    val script = command.groupValues[1].trim()
                    messages += ChatMessage(
                        toolId, fromUser = false, tool = true, streaming = true,
                        text = "", command = script, distro = linux!!.distro.name, cwd = LinuxEnv.modelCwd(linux.key)
                    )
                    val kind = if (EDIT.containsMatchIn(script)) Permissions.Kind.Edits else Permissions.Kind.Commands
                    if (!permitted(toolId, kind)) {
                        val what = if (kind == Permissions.Kind.Edits) "change this file" else "run this command"
                        update(toolId) {
                            it.copy(
                                text = "The user did not allow you to $what: it did NOT run and nothing was done. Do not try it another way, " +
                                    "and do not say it was done: tell the user plainly what you could not do, or go on without it.",
                                streaming = false, exitCode = -2, output = "Not allowed"
                            )
                        }
                        refusedNow++
                        continue
                    }
                    val result = runCatching {
                        LinuxEnv.run(linux, script, idleSeconds = idleFor(script)) { partial ->
                            // Live output in the command's box while it runs.
                            scope.launch { update(toolId) { if (it.streaming) it.copy(output = partial.takeLast(4000)) else it } }
                        }
                    }
                    result.fold(
                        onSuccess = { r ->
                            val status = if (r.timedOut) "stopped after the time limit" else "exit code ${r.exitCode}"
                            val output = r.output.ifBlank { "(no output)" }.trimEnd()
                            // A failed command is logged in full, so its cause can be read later.
                            val failed = r.timedOut || r.exitCode != 0
                            if (!failed) doneNow++
                            AppLog.log(
                                if (failed) "W" else "I", "Chat",
                                "$name · command $status${if (failed) " — full output:" else ":"}\n" + if (failed) output else forModel(output)
                            )
                            update(toolId) {
                                it.copy(
                                    text = "$status\n${forModel(output)}", streaming = false,
                                    exitCode = if (r.timedOut) -1 else r.exitCode, output = output
                                )
                            }
                        },
                        onFailure = { e ->
                            // Stopped: not a failure of the command.
                            if (e is CancellationException) throw e
                            val output = "could not run: ${e.message}"
                            AppLog.e("Chat", "$name · command $output", e)
                            update(toolId) { it.copy(text = output, streaming = false, exitCode = -1, output = output) }
                        }
                    )
                }
                // Out of steps for one answer with the work not done: Continue goes on from here.
                if (!ended) {
                    AppLog.w(TAG, "$name: stopped after $MAX_COMMANDS steps with the work not done")
                    messages += ChatMessage(
                        System.nanoTime(), fromUser = false, note = true, failed = true,
                        text = "Owly paused after $MAX_COMMANDS steps in this answer. Tap Continue to go on from here."
                    )
                }
            } catch (e: Gemini.Blocked) {
                AppLog.w(TAG, "$name: blocked twice (${e.reason})")
                messages += ChatMessage(
                    System.nanoTime(), fromUser = false, note = true, failed = true,
                    text = "Google's safety filter stopped this reply. Ask again in other words, or try another model."
                )
            } catch (e: CancellationException) {
                AppLog.i(TAG, "$name: reply stopped")
            } catch (e: Exception) {
                AppLog.e(TAG, "$name: reply failed", e)
                messages += ChatMessage(System.nanoTime(), fromUser = false, note = true, failed = true, text = "Something went wrong: ${e.message}")
            } finally {
                withContext(Dispatchers.Main.immediate + NonCancellable) {
                    messages.indices.forEach { i ->
                        if (messages[i].streaming) messages[i] = messages[i].copy(streaming = false, permission = messages[i].permission?.let { p -> if (p == "ask") "denied" else p })
                    }
                    waiting.values.forEach { it.cancel() }
                    waiting.clear()
                    answering.values.forEach { it.cancel() }
                    answering.clear()
                    messages.removeAll { !it.fromUser && !it.tool && it.text.isEmpty() }
                    busy = false
                    save()
                }
            }
        }
    }

    /**
     * Writes the answer to a user's message again: [fromId] is the first message of that
     * answer; it and everything after it go, and the model answers once more.
     */
    /**
     * After an answer stopped on a problem: the note goes, and Owly goes on from where it
     * stopped, with what it already did (nothing is written again from the start).
     */
    fun retry(model: Gemini.Model?) {
        if (busy) return
        resuming = true
        while (messages.isNotEmpty() && messages.last().let { !it.fromUser && (it.note || (!it.tool && it.text.isBlank())) }) messages.removeAt(messages.lastIndex)
        if (messages.isEmpty()) return
        AppLog.i("Chat", "$name · trying again from where it stopped")
        reply(model)
    }

    fun regenerateFrom(fromId: Long, model: Gemini.Model?) {
        if (busy) return
        val at = messages.indexOfFirst { it.id == fromId }
        if (at <= 0) return
        val gone = messages.subList(at, messages.size).toList()
        Attachments.delete(gone.filter { !it.fromUser }.flatMap { it.attachments })
        while (messages.size > at) messages.removeAt(messages.lastIndex)
        AppLog.i("Chat", "$name · writing an answer again")
        reply(model)
    }

    /** Set by Continue: the next request asks the model to go on with the work. */
    @Volatile private var resuming = false

    /** Off once Google refused this chat's functions: tools are then described as text. */
    private var nativeCalls = true

    /** In the answer being written: tools the user refused, and steps done or refused. */
    private val deniedNow = mutableSetOf<String>()

    /** The skills Owly read in this answer: not offered again (a model read one three times in a row). */
    private val skillsRead = mutableSetOf<String>()
    /** Connectors the user said no to in this chat: not suggested again. */
    private val declinedConnectors = mutableSetOf<String>()

    /**
     * Connectors Owly may suggest here: from the catalog, needing no key, not on here yet,
     * and (for a program that runs in Linux) only where there is a Linux. Empty when the
     * user turned suggestions off or always denies connectors.
     */
    private fun suggestable(): List<McpCatalog.Entry> {
        val scopeKey = connectorsScope ?: return emptyList()
        if (!Permissions.suggestsConnectors(permissionsScope)) return emptyList()
        if (Permissions.mode(permissionsScope, Permissions.Kind.Connectors) == Permissions.Mode.Deny) return emptyList()
        val on = Mcp.enabledFor(scopeKey).map { it.id }.toSet()
        val hasLinux = connectorsLinux() != null
        val broken = Mcp.broken.value.keys
        return McpCatalog.entries.filter { it.free && it.id !in on && it.id !in broken && it.id !in declinedConnectors && (!it.local || hasLinux) }
    }

    /** The list of connectors Owly may suggest, and when to, for its instructions. */
    private fun suggestPrompt(list: List<McpCatalog.Entry>, native: Boolean): String = if (list.isEmpty()) "" else
        "\n\nCONNECTORS YOU CAN ADD. These connectors need no key and are not on here yet. When the user's request " +
            "needs something one of them does far better than what you have now (live data, a service's API, a browser, " +
            "documentation of a library, a database…), ask the user to add it: " +
            (if (native) "call $SUGGEST_TOOL" else "write a fenced block marked mcp with {\"tool\": \"$SUGGEST_TOOL\", \"arguments\": {…}}") +
            " with its id and one short reason in the user's language. Pick the single most specific one for the task " +
            "(a service's own connector before a general one; never one whose job your current tools or Linux commands already " +
            "do well, such as files, which your file tools handle). When two do the same job, pick the online one: it works at once, " +
            "with nothing to install. Suggest it before you start that part of the work, one at a time, and only when it clearly helps; not for " +
            "small talk or a simple answer. The user is asked; if they say no, go on without it and do not suggest it again. " +
            "Once it is added its tools are given to you: use them.\n" +
            list.sortedByDescending { it.pop }.joinToString("\n") { e ->
                "- ${e.id}: ${e.name} [${e.category.label}${if (e.local) ", runs in Linux" else ", online"}] ${e.description.take(140)}"
            }

    /**
     * Owly asks to add the connector in [args] ({id, reason}): the user is asked on a step of
     * its own. Returns the step and the entry when the user agreed and it was added.
     */
    private suspend fun suggestConnector(args: JSONObject): Pair<Long, McpCatalog.Entry?> {
        val id = args.optString("id").ifEmpty { args.optString("connector") }.trim()
        val reason = args.optString("reason").trim()
        val step = System.nanoTime()
        val entry = McpCatalog.byId(id) ?: McpCatalog.entries.firstOrNull { it.name.equals(id, true) }
        val candidates = suggestable()
        messages += ChatMessage(
            step, fromUser = false, tool = true, streaming = true, text = "",
            mcpTool = "${entry?.id ?: id.ifEmpty { "?" }}.add_connector", command = reason.ifEmpty { null }, install = entry?.id
        )
        if (entry == null || entry !in candidates) {
            val why = when {
                entry == null -> "There is no connector \"$id\" in the list. Use an id from CONNECTORS YOU CAN ADD, or go on without one."
                entry.id in declinedConnectors -> "The user already said no to ${entry.name}. Go on without it."
                connectorsScope != null && Mcp.enabledFor(connectorsScope).any { it.id == entry.id } -> "${entry.name} is on already: use its tools."
                else -> "${entry.name} cannot be added here (it needs a key, or a Linux). Go on without it."
            }
            update(step) { it.copy(text = why, streaming = false, exitCode = 1, output = why) }
            return step to null
        }
        val reply = CompletableDeferred<Answer>()
        waiting[step] = reply
        update(step) { it.copy(permission = "ask") }
        AppLog.i(TAG, "$name: Owly suggests adding ${entry.name}: $reason")
        val answer = try { reply.await() } finally { waiting.remove(step) }
        AppLog.i(TAG, "$name: the user answered $answer to adding ${entry.name}")
        if (answer == Answer.Deny) {
            declinedConnectors += entry.id
            val text = "The user did not want to add ${entry.name}: it was NOT added. Go on without it, and do not suggest it again."
            update(step) { it.copy(permission = "denied", text = text, streaming = false, exitCode = -2, output = "Not added") }
            refusedNow++
            return step to null
        }
        Mcp.addFromCatalog(entry, connectorsScope!!)
        update(step) { it.copy(permission = "allowed", status = "Adding ${entry.name}…") }
        return step to entry
    }
    private var doneNow = 0
    private var refusedNow = 0

    /** A ```mcp block that only updates the task list. */
    private fun isTasksCall(m: MatchResult): Boolean =
        runCatching { JSONObject(m.groupValues[1].trim()).optString("tool") }.getOrNull() == TASKS_TOOL

    /** A tool call's arguments, shortened: long values (a whole file's content) are cut. */
    private fun shortArgs(json: String): String = runCatching {
        val o = JSONObject(json)
        val out = JSONObject()
        o.keys().forEach { k -> val v = o.get(k); out.put(k, if (v is String && v.length > 80) v.take(80) + "… (${v.length} chars)" else v) }
        out.toString().take(400)
    }.getOrDefault(json.take(200))

    /** Tells Owly which connectors are still starting (their tools come once they are up). */
    private fun startingNote(names: List<String>): String = if (names.isEmpty()) "" else
        "\n(Still starting, not usable yet: ${names.joinToString()}. Their tools are added as soon as they are ready; " +
            "do the rest of the work meanwhile and do not wait for them.)"

    /** The names the functions were given (Gemini allows 64 characters, a few signs), to the tools. */
    private var declared: Map<String, Mcp.Offered> = emptyMap()

    /** The connectors' tools and ask_user, as Gemini's function declarations. */
    private fun declarations(tools: List<Mcp.Offered>, withTasks: Boolean = true, withFiles: Boolean = false): JSONArray {
        val out = JSONArray().put(ASK_DECLARATION).apply { if (withTasks) put(TASKS_DECLARATION) }
        if (withFiles) FileTools.declarations.forEach { out.put(it) }
        val names = mutableMapOf<String, Mcp.Offered>()
        tools.forEach { o ->
            var n = o.fullName.replace(Regex("[^a-zA-Z0-9_.:-]"), "_").let { if (it.first().isLetter() || it.first() == '_') it else "_$it" }.take(64)
            if (n in names) n = n.take(60) + "_" + names.size
            names[n] = o
            val schema = JSONObject(o.tool.schema.toString()).apply {
                remove("\$schema")
                if (optString("type").isEmpty()) put("type", "object")
                if (!has("properties")) put("properties", JSONObject())
            }
            out.put(
                JSONObject().put("name", n)
                    .put("description", "${o.server.name}: ${o.tool.description}".take(1024))
                    .put("parametersJsonSchema", schema)
            )
        }
        declared = names
        return out
    }

    /** How Owly asks the user: with the function, or with a fenced block where there is none. */
    private fun questionsPrompt(native: Boolean): String =
        "\n\nWhen you need the user's choice or details you are missing before going on (which option, what style, " +
            "which file…), ask them instead of guessing: " + if (native) {
            "call $ASK_TOOL with one or more questions, each with suggested answers. Then wait for their answers."
        } else {
            "write one fenced block marked ask holding JSON, then stop and wait:\n" +
                "```ask\n{\"questions\": [{\"question\": \"Which framework?\", \"options\": [\"React\", \"Vue\"], \"multiple\": false}]}\n```"
        } + " Ask only when it really helps; up to 4 questions at a time, 2 to 4 short suggestions each." +
            "\n\nFor work of several steps (writing files, checking, running, fixing…), keep a short task list the user sees above " +
            "the input: " + (if (native) "call $TASKS_TOOL" else "write a fenced block marked tasks holding the JSON") +
            " with the whole list each time, in the same reply as the step's own command or tool call (both at once; " +
            "never the list alone, each reply is a request of the user's limited quota), {\"tasks\": [{\"title\": \"Write index.html\", \"status\": \"in_progress\"}, " +
            "{\"title\": \"Run the server\", \"status\": \"pending\"}]}. Status is pending, in_progress, done or failed. Send the " +
            "list once at the start, then again only when a task is done or failed, together with the call for the next step: " +
            "the next task starts by itself, so never send the list just to mark a task in progress. Not for a simple answer. Mark a task done only " +
            "after a command or tool for it really succeeded; never mark tasks done ahead of time, and for an app or site " +
            "mark the final task done only after you started it and checked that its pages answer without errors.\n\nBe truthful about what you did: never say you created, " +
            "changed, deleted, ran or reset anything unless a command or tool did it in this chat and succeeded. If a step " +
            "was not allowed or failed, say so plainly."

    /**
     * Keeps Owly's new task list ([args]: {"tasks": [...]}), shown above the input. False when it is the
     * same list as before (or empty): then Owly is told plainly to do the work, not send the list again.
     */
    private fun updateTasks(args: JSONObject, inARow: Int, withStep: Boolean = false): Boolean {
        val list = args.optJSONArray("tasks") ?: JSONArray()
        val clean = JSONArray()
        for (i in 0 until minOf(list.length(), 30)) {
            val t = list.optJSONObject(i) ?: continue
            val title = t.optString("title").ifBlank { t.optString("content") }.trim()
            if (title.isEmpty()) continue
            val status = t.optString("status").lowercase().let { if (it in TASK_STATES) it else "pending" }
            clean.put(JSONObject().put("title", title.take(120)).put("status", status))
        }
        // The next task starts by itself: the first not done is in progress, so the model need
        // not send the list (a whole request) only to say so.
        if ((0 until clean.length()).none { clean.getJSONObject(it).getString("status") == "in_progress" }) {
            (0 until clean.length()).firstOrNull { clean.getJSONObject(it).getString("status") == "pending" }
                ?.let { clean.getJSONObject(it).put("status", "in_progress") }
        }
        val done = (0 until clean.length()).count { clean.getJSONObject(it).getString("status") == "done" }
        val before = JSONArray().apply { currentTasks.forEach { (t, st) -> put(JSONObject().put("title", t).put("status", st)) } }
        fun settled(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it).let { t -> t.getString("title") to t.getString("status").let { st -> if (st == "in_progress") "pending" else st } } }
        val same = clean.length() == 0 || settled(before) == settled(clean)
        AppLog.i(TAG, "$name: tasks $done/${clean.length()} done${if (same) " (unchanged)" else ""}")
        val now = (0 until clean.length()).firstOrNull { clean.getJSONObject(it).getString("status") == "in_progress" }
            ?.let { clean.getJSONObject(it).getString("title") }
            ?: (0 until clean.length()).firstOrNull { clean.getJSONObject(it).getString("status") == "pending" }
                ?.let { clean.getJSONObject(it).getString("title") }
        val next = if (now != null) "Now do \"$now\" itself: run a command or call a tool for it." else "Now give the user your answer."
        val text = when {
            withStep -> "Task list updated ($done of ${clean.length()} done) and shown to the user."
            clean.length() == 0 -> "The task list you sent was empty, so nothing changed. $next"
            same -> "The task list did not change and is already shown to the user. Do not send it again until a task's status changes. $next" +
                if (inARow >= 2) " This is the last time: if you only send the list again, the work stops." else ""
            else -> "Task list updated ($done of ${clean.length()} done) and shown to the user. $next"
        }
        messages += ChatMessage(
            System.nanoTime(), fromUser = false, tool = true,
            text = text, tasks = if (clean.length() == 0) before.toString() else clean.toString()
        )
        return !same
    }

    private val answering = mutableMapOf<Long, CompletableDeferred<String?>>()

    /** The user answered the questions of step [id]; null when they skipped them. */
    fun answerQuestions(id: Long, answers: String?) {
        answering.remove(id)?.complete(answers)
    }

    /** Shows Owly's questions ([args]: {"questions": [...]}) as a step, and waits for the answers. */
    private suspend fun askUser(args: JSONObject) {
        val list = args.optJSONArray("questions") ?: if (args.has("question")) JSONArray().put(args) else JSONArray()
        val questions = JSONArray()
        for (i in 0 until minOf(list.length(), 6)) {
            val q = list.optJSONObject(i) ?: list.optString(i)?.let { JSONObject().put("question", it) } ?: continue
            if (q.optString("question").isBlank()) continue
            questions.put(q)
        }
        val id = System.nanoTime()
        if (questions.length() == 0) {
            messages += ChatMessage(id, fromUser = false, tool = true, text = "Your questions could not be read. Write them as {\"questions\": [{\"question\": \"…\", \"options\": [\"…\"]}]}.", questions = "[]", exitCode = 1)
            return
        }
        messages += ChatMessage(id, fromUser = false, tool = true, streaming = true, text = "", questions = questions.toString())
        AppLog.i(TAG, "$name: Owly asks ${questions.length()} question(s)")
        val reply = CompletableDeferred<String?>()
        answering[id] = reply
        val answers = try { reply.await() } finally { answering.remove(id) }
        AppLog.i("Chat", "$name · user answered: ${answers ?: "skipped"}")
        update(id) {
            it.copy(
                text = answers ?: "The user skipped your questions. Go on with your best judgment and say what you assumed.",
                streaming = false, exitCode = if (answers == null) 1 else 0
            )
        }
    }

    /** Runs the connector tool Owly asked for in [json], as a step of its own; its result goes back to Owly. */
    /** The file tool a call names ("write_file", also "files.write_file"), if it is one. */
    private fun fileToolOf(call: JSONObject): String? =
        call.optString("tool").ifEmpty { call.optString("name") }.substringAfterLast('.').substringAfterLast(':').takeIf { it in FileTools.NAMES }

    /** One of Owly's file tools: done by the app on the Linux's files, the change kept to show and undo. */
    private suspend fun useFileTool(linux: LinuxEnv.Env, tool: String, arguments: JSONObject) {
        val id = System.nanoTime()
        val path = arguments.optString("path").ifEmpty { arguments.optString("file_path") }.ifEmpty { null }
        messages += ChatMessage(
            id, fromUser = false, tool = true, streaming = true, text = "",
            mcpTool = tool, command = shortArgs(arguments.toString()), file = path
        )
        if (tool in FileTools.CHANGES && !permitted(id, Permissions.Kind.Edits)) {
            update(id) {
                it.copy(
                    text = "The user did not allow you to change this file: it did NOT change and nothing was done. Do not try it another way, " +
                        "and do not say it was done: tell the user plainly what you could not do, or go on without it.",
                    streaming = false, exitCode = -2, output = "Not allowed"
                )
            }
            refusedNow++
            return
        }
        val outcome = withContext(Dispatchers.IO) { FileTools.run(linux, LinuxEnv.modelCwd(linux.key), tool, arguments) }
        var added = 0; var removed = 0
        if (!outcome.isError && outcome.after != null) {
            withContext(Dispatchers.IO) { FileTools.save(id, outcome) }
            val lines = Diff.lines(outcome.before.orEmpty(), outcome.after)
            added = lines.count { it.kind == Diff.Kind.Added }; removed = lines.count { it.kind == Diff.Kind.Removed }
            FileActivity.changed(linux.key, outcome.path!!, lines.mapNotNull { l -> l.newNo?.takeIf { l.kind == Diff.Kind.Added }?.minus(1) }.toSet())
        }
        if (!outcome.isError) doneNow++
        AppLog.log(if (outcome.isError) "W" else "I", "Chat", "${this.name} · $tool${if (outcome.isError) " failed" else ""}: ${outcome.text.lineSequence().first().take(300)}")
        update(id) {
            it.copy(
                text = forModel(outcome.text, 20_000), streaming = false, file = outcome.path ?: it.file,
                exitCode = if (outcome.isError) 1 else 0, output = outcome.text.take(60_000), added = added, removed = removed
            )
        }
    }

    /** Owly reads one of the user's skills: its instructions come back as the step's result. */
    private suspend fun useSkill(arguments: JSONObject, linux: LinuxEnv.Env?) {
        val wanted = arguments.optString("name").trim()
        val id = System.nanoTime()
        messages += ChatMessage(id, fromUser = false, tool = true, streaming = true, text = "", mcpTool = com.owlex.ai.skills.Skills.TOOL, command = wanted)
        val skill = com.owlex.ai.skills.Skills.find(wanted)
        val again = skill != null && skill.id in skillsRead
        val text = if (again) {
            "You already read the skill \"${skill!!.name}\" in this answer: its instructions are above. Follow them; do not read it again."
        } else if (skill == null) {
            "There is no skill named \"$wanted\" that is on. Skills you have: " +
                com.owlex.ai.skills.Skills.enabled().joinToString { it.name }.ifEmpty { "none" } + "."
        } else withContext(Dispatchers.IO) { com.owlex.ai.skills.Skills.instructionsFor(skill, linux) }
        if (skill != null && !again) { doneNow++; skillsRead += skill.id }
        AppLog.log(if (skill == null) "W" else "I", "Chat", "${this.name} · skill ${skill?.name ?: "\"$wanted\" not found"}")
        update(id) { it.copy(text = text, streaming = false, exitCode = if (skill == null) 1 else 0, output = text, command = skill?.name ?: wanted) }
    }

    /** Puts a file Owly changed back as it was before that change. */
    fun undoFileChange(id: Long) {
        val m = messages.firstOrNull { it.id == id } ?: return
        val env = linux() ?: connectorsLinux() ?: return
        val path = m.file ?: return
        scope.launch {
            val error = withContext(Dispatchers.IO) { FileTools.undo(env, id, path) }
            if (error == null) {
                AppLog.i(TAG, "$name: undid the change to $path")
                update(id) { it.copy(undone = true) }
                FileActivity.changed(env.key, path, emptySet())
                // Owly is told the next time it is asked.
                messages += ChatMessage(System.nanoTime(), fromUser = false, tool = true, text = "The user undid your change to $path: it is back as it was before.", mcpTool = "undo", file = path)
                save()
            } else AppLog.w(TAG, "$name: could not undo the change to $path: $error")
        }
    }

    private suspend fun useConnector(json: String, tools: List<Mcp.Offered>) {
        val id = System.nanoTime()
        val parsed = runCatching { JSONObject(json.trim()) }.getOrNull()
        val name = parsed?.optString("tool")?.ifEmpty { parsed.optString("name") }.orEmpty()
        val arguments = parsed?.optJSONObject("arguments") ?: parsed?.optJSONObject("args") ?: JSONObject()
        val offered = declared[name] ?: Mcp.find(tools, name)
        messages += ChatMessage(
            id, fromUser = false, tool = true, streaming = true, text = "",
            mcpTool = offered?.fullName ?: name.ifEmpty { "?" }, command = arguments.toString(2)
        )
        if (offered != null && parsed != null && !permitted(id, Permissions.Kind.Connectors, offered.fullName)) {
            update(id) {
                it.copy(
                    text = "The user did not allow the tool ${offered.fullName}: it did NOT run and nothing was done. It is taken away " +
                        "for this answer. Do not say it was done: tell the user plainly what you could not do, and go on only with what is allowed.",
                    streaming = false, exitCode = -2, output = "Not allowed"
                )
            }
            deniedNow += offered.fullName
            refusedNow++
            return
        }
        val result = when {
            parsed == null -> McpResult("Could not read the block as JSON. Write {\"tool\": \"…\", \"arguments\": {…}}.", true)
            offered == null -> McpResult("There is no tool named \"$name\". Use one of: ${tools.joinToString { it.fullName }.take(1500)}", true)
            else -> Mcp.call(offered, connectorsLinux(), arguments)
        }
        if (!result.isError) doneNow++
        AppLog.log(if (result.isError) "W" else "I", "Chat", "${this.name} · tool ${offered?.fullName ?: name}${if (result.isError) " failed" else ""}:\n${forModel(result.text, 1500)}")
        update(id) {
            it.copy(
                text = forModel(result.text, 6000), streaming = false,
                exitCode = if (result.isError) 1 else 0, output = result.text.take(60_000)
            )
        }
    }

    /** Another free model to ask when [model] stays busy: Flash for Flash-Lite and the other way round. */
    private fun fallbacksFor(model: Gemini.Model): List<Gemini.Model> {
        val others = Gemini.models.value.filter { it.id != model.id && !it.id.startsWith("gemma") && "flash" in it.id }
        val lite = "flash-lite" in model.id
        // The other kind of Flash first, the newest first.
        return others.sortedWith(compareBy<Gemini.Model> { ("flash-lite" in it.id) == lite }.thenByDescending { it.id })
    }

    /**
     * Gives the answer to other models in turn until one takes it: one Google no longer
     * serves (it is then hidden) or that is busy too is skipped. Throws [first] when none can.
     */
    private suspend fun <T> withOther(model: Gemini.Model, first: Exception, ask: suspend (Gemini.Model) -> T): T {
        var last: Exception = first
        for (other in fallbacksFor(model).take(3)) {
            try {
                return ask(other)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Gemini.Gone) {
                last = first
            } catch (e: Gemini.Busy) {
                last = e
            } catch (e: Gemini.Blocked) {
                last = e
            }
        }
        throw last
    }

    fun stop() {
        if (job?.isActive != true) return
        AppLog.i("Chat", "$name · stopped by the user")
        job?.cancel()
        // A command Owly is running is ended too, not left to run to its end.
        linux()?.let { env -> scope.launch(Dispatchers.IO) { LinuxEnv.interrupt(env.key) } }
    }

    fun clear() {
        stop()
        Attachments.delete(messages.flatMap { it.attachments })
        messages.clear()
        save()
    }

    private fun update(id: Long, change: (ChatMessage) -> ChatMessage) {
        val index = messages.indexOfFirst { it.id == id }
        if (index >= 0) messages[index] = change(messages[index])
    }

    /** The conversation as plain text, newest last, at most [maxChars] long. */
    fun transcript(maxChars: Int): String =
        messages.filter { !it.note && it.text.isNotBlank() }
            .joinToString("\n\n") { (if (it.fromUser) "User: " else "Assistant: ") + it.text }
            .takeLast(maxChars)

    private companion object {
        const val TAG = "Chat"
        /** Commands the model may run for one message before it has to answer. */
        const val MAX_COMMANDS = 40
        /** About 15K tokens of chat sent with each request. */
        const val HISTORY_CHARS = 48_000
        /** A command for Linux: a fenced block marked run. */
        /** A command that writes a file: here-documents, echo or printf into a file, sed -i. */
        private val EDIT = Regex("""^\s*(?:(?:cat|tee)\s*>>?\s*[^\s<>|;&]+\s*<<|(?:echo|printf)\s[\s\S]*>>?\s*[^\s<>|;&]+\s*$|sed\s+-i)""")
        const val TASKS_TOOL = "update_tasks"
        private val TASK_STATES = setOf("pending", "in_progress", "done", "failed")
        val TASKS_BLOCK = Regex("```tasks[ \\t]*\\n([\\s\\S]*?)\\n?```")
        private val TASKS_DECLARATION: JSONObject get() = JSONObject()
            .put("name", TASKS_TOOL)
            .put("description", "Shows the user your task list for work of several steps. Send the whole list, with each task's status, at the start and when a task is done or failed, always together with the next step's own call; the next task starts by itself.")
            .put(
                "parametersJsonSchema", JSONObject().put("type", "object").put("required", JSONArray().put("tasks")).put(
                    "properties", JSONObject().put(
                        "tasks", JSONObject().put("type", "array").put(
                            "items", JSONObject().put("type", "object").put("required", JSONArray().put("title").put("status")).put(
                                "properties", JSONObject()
                                    .put("title", JSONObject().put("type", "string"))
                                    .put("status", JSONObject().put("type", "string").put("enum", JSONArray().put("pending").put("in_progress").put("done").put("failed")))
                            )
                        )
                    )
                )
            )
        const val ASK_TOOL = "ask_user"
        const val SUGGEST_TOOL = "suggest_connector"
        private fun suggestDeclaration(list: List<McpCatalog.Entry>): JSONObject = JSONObject()
            .put("name", SUGGEST_TOOL)
            .put("description", "Ask the user to add a connector (no key needed) whose tools this task needs; see CONNECTORS YOU CAN ADD. The user is asked to agree.")
            .put(
                "parametersJsonSchema", JSONObject().put("type", "object").put("required", JSONArray().put("id").put("reason")).put(
                    "properties", JSONObject()
                        .put("id", JSONObject().put("type", "string").put("enum", JSONArray().apply { list.forEach { put(it.id) } }))
                        .put("reason", JSONObject().put("type", "string").put("description", "One short sentence, in the user's language: what it lets you do for this task"))
                )
            )
        /** What older versions put in place of a tool block; the model copied it. */
        private val CALLED = Regex("""\[(?:called [^\]\n]{1,80}|asked the user)\]""")
        val ASK_BLOCK = Regex("```ask[ \\t]*\\n([\\s\\S]*?)\\n?```")
        private val ASK_DECLARATION: JSONObject get() = JSONObject()
            .put("name", ASK_TOOL)
            .put(
                "description",
                "Ask the user one or more questions when you need their choice or details you do not have. " +
                    "Give each question 2 to 4 short suggested answers; the user picks one (several when multiple is true) or writes their own."
            )
            .put(
                "parametersJsonSchema", JSONObject().put("type", "object").put("required", JSONArray().put("questions")).put(
                    "properties", JSONObject().put(
                        "questions", JSONObject().put("type", "array").put(
                            "items", JSONObject().put("type", "object").put("required", JSONArray().put("question")).put(
                                "properties", JSONObject()
                                    .put("question", JSONObject().put("type", "string"))
                                    .put("options", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")))
                                    .put("multiple", JSONObject().put("type", "boolean").put("description", "The user may pick several"))
                            )
                        )
                    )
                )
            )
        val RUN_BLOCK = Regex("```run[ \\t]*\\n([\\s\\S]*?)\\n?```")
        /** A connector tool to use: a fenced block marked mcp with JSON. */
        val MCP_BLOCK = Regex("```mcp[ \\t]*\\n([\\s\\S]*?)\\n?```")
    }
}

/**
 * What the model reads of a command's output: the start and the end. Long install logs
 * would otherwise fill its memory and make every next step slow.
 */
internal fun forModel(output: String, maxChars: Int = 2500): String {
    if (output.length <= maxChars) return output
    val lines = output.lines()
    val head = lines.take(12).joinToString("\n").take(700)
    val tail = lines.takeLast(40).joinToString("\n").takeLast(maxChars - head.length - 60)
    return "$head\n… (${lines.size} lines in all; middle left out)\n$tail"
}

/** Installs, downloads and builds can stay silent for minutes (apt reading its lists). */
private val SLOW = Regex("""\b(apt|apt-get|aptitude|dpkg|apk|pip3?|npm|npx|yarn|pnpm|cargo|rustup|gem|go|make|cmake|gcc|g\+\+|wget|git|unzip|tar|pgrep|wait|sleep)\b""")

/** Seconds of silence before a command is stopped. */
internal fun idleFor(script: String): Long = if (SLOW.containsMatchIn(script)) 300 else 60

/** Tells the model about the project's Linux. */
/** The command of a tool call that is really a shell command ({"tool":"run","arguments":{"command":…}}), if it is one. */
private fun shellCallOf(json: String, tools: List<Mcp.Offered>): String? {
    val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return null
    val name = o.optString("tool").ifEmpty { o.optString("name") }
    if (tools.any { it.fullName == name }) return null
    val short = name.substringAfterLast('.').substringAfterLast(':').lowercase()
    if (short !in setOf("run", "bash", "shell", "sh", "terminal", "exec", "execute", "run_command", "execute_command", "run_shell", "shell_command", "command")) return null
    val args = o.optJSONObject("arguments") ?: o.optJSONObject("args") ?: return null
    return listOf("command", "code", "cmd", "script").firstNotNullOfOrNull { k -> args.optString(k).takeIf { it.isNotBlank() } }
}

internal fun linuxPrompt(env: LinuxEnv.Env): String {
    val d = env.distro
    return "\n\nYou have full control of a real ${d.name} Linux system running on this phone (ARM64, " +
        "you are root, network access works, package manager: ${d.installHint.substringBefore(' ')}). " +
        "To run a shell command, write it in a fenced code block marked run, then stop and wait:\n" +
        "```run\nls -la /root\n```\n" +
        "The app runs it and sends you its output; then continue. Run one block at a time. " +
        "Use it freely whenever it helps: install packages, write and run code, check facts, work with files. " +
        "Do not invent outputs. It is one shell, like a terminal: cd, variables and background programs " +
        "carry over to the next command; it starts in /root. Commands are not interactive (use -y flags). " +
        "A command that prints nothing for 60 seconds is stopped (installs, downloads and builds get 5 minutes), so run " +
        "package installs in the foreground (never with &) and wait for them to finish; start servers and other programs that never end " +
        "in the background with their output in a file, e.g. `nohup python3 app.py > app.log 2>&1 &`, " +
        "then check them with curl before saying they work (the app also tells you if the program exited). Never use interactive programs (nano, vi, " +
        "less, top, tail -f, python without a script): they hang. Install Python packages with the " +
        "package manager (e.g. apt-get install -y python3-flask) or inside a venv. If a command fails, read the error and " +
        "change the approach instead of repeating it. If apt says it cannot get the lock or dpkg was interrupted, run " +
        "`rm -f /var/lib/dpkg/lock* /var/lib/apt/lists/lock /var/cache/apt/archives/lock; dpkg --configure -a` and try again. " +
        "Web servers: listen on 0.0.0.0, port ${LinuxEnv.portOf(env)} (also in the variable PORT) unless the user asks for another; " +
        "the user opens them in this project's own Browser, which shows only this Linux's servers; give the address as a link like http://localhost:${LinuxEnv.portOf(env)}/ and it opens there. " +
        "This Linux is isolated: it cannot see or reach other projects, the phone or its local network, only the public " +
        "internet, and nothing outside can reach it. Pages it serves cannot call other sites from the Browser, " +
        "but scripts, styles and fonts from public CDNs (jsdelivr, unpkg, cdnjs, Tailwind, Google Fonts) do load; fetch other data in the server. " +
        "Keep going until the task is really done and checked; do not stop halfway or ask the user to run commands you can run. " +
        "When you finish, tell the user in a few lines what you did, where the files are and how to use it. " +
        "Each command costs one request of a small daily free allowance, so combine steps into one command where you can. " +
        "Read, write and change files with your file tools (see FILES), not with the shell." +
        (if (Gemini.key() != null) "\nGEMINI_API_KEY is set in this Linux: programs you write can call Google's Gemini API " +
            "(https://generativelanguage.googleapis.com, header x-goog-api-key, or the google-genai Python package). " +
            "Never print the key or write it into files." else "")
}

/** The system prompt of every chat that is not in a project. */
/** The app's notes about the task list, which some models copy into their answer as if said by them. */
internal val APP_ECHO = Regex(
    """(?:Task list updated \(\d+ of \d+ done\) and shown to the user\.|The task list (?:did not change and is already shown to the user|you sent was empty, so nothing changed)\.(?: Do not send it again until a task's status changes\.)?)""" +
        """(?: Now (?:do "[^"\n]*" itself: run a command or call a tool for it|give the user your answer)\.)?(?: This is the last time[^\n]*?stops\.)?[ \t]*\n?"""
)

/** For a conversation without a Linux: what Owly cannot do there, so it never says it did. */
internal const val NO_LINUX_PROMPT =
    "\n\nIn this conversation you have no Linux: you cannot run commands, create or save files, install packages, " +
        "or start servers or apps, and nothing of yours runs on localhost. Your only actions are the tools listed here. " +
        "For work that needs files or a running app, give the code in your answer and tell the user that in a project " +
        "(menu → New project) you can build and run it in its own Linux. Never offer to run or start something here, " +
        "and never say you built, saved, ran or tested anything unless a tool of yours did it and succeeded."

internal const val CHAT_PROMPT =
    "You are Owly, a helpful assistant in the OwlexAi app. Answer in the language the user writes in. " +
        "Be clear and concise. Format answers with Markdown when it helps: headings, lists, tables, " +
        "and fenced code blocks with the language."
