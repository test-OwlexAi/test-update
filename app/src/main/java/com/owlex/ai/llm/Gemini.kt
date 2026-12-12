package com.owlex.ai.llm

import android.content.Context
import com.owlex.ai.AppLog
import com.owlex.ai.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Google's Gemini API, with the user's own key (free from Google AI Studio). Its models sit
 * in the model picker and work everywhere: chats and projects with their Linux. The key never goes in a URL or the log.
 */
object Gemini {
    private const val TAG = "Gemini"
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"

    data class Model(val id: String, val name: String, val inputLimit: Int = 0)

    /** What a model is good for, shown as small labels in the model list. */
    enum class Skill(val label: String) {
        Chat("Chat"), Code("Code"), Images("Images"), Video("Video"), Translate("Translate"),
        Vision("Sees pictures"), Voice("Hears voice"), Reasoning("Thinks"), Linux("Linux")
    }

    /**
     * The skills of [modelId], from what Google says of each family; models that draw on
     * their own (image or video models) are marked as such.
     */
    fun skillsOf(modelId: String): List<Skill> {
        val id = modelId.lowercase()
        if ("veo" in id) return listOf(Skill.Video)
        if ("image" in id || "banana" in id || "imagen" in id) return listOf(Skill.Images, Skill.Vision, Skill.Chat)
        val out = mutableListOf(Skill.Chat, Skill.Code, Skill.Translate)
        if (id.startsWith("gemma")) {
            if (!Regex("""gemma-3-1b|gemma-2""").containsMatchIn(id)) out += Skill.Vision
            if ("3n" in id) out += Skill.Voice
        } else {
            out += Skill.Vision
            out += Skill.Voice
            out += Skill.Linux
            // 2.5 and newer think before they answer.
            val version = Regex("""gemini-(\d+(?:\.\d+)?)""").find(id)?.groupValues?.get(1)?.toFloatOrNull()
            if ((version ?: 3f) >= 2.5f || "latest" in id) out += Skill.Reasoning
        }
        return out
    }

    /** How many tokens [modelId] can read, as Google lists it; null when not known. */
    fun inputLimitOf(modelId: String): Int? =
        _models.value.firstOrNull { it.id == modelId.removePrefix("models/") }?.inputLimit?.takeIf { it > 0 }

    /** Used until the key's own list arrives. */
    private val DEFAULTS = listOf(Model("gemini-flash-lite-latest", "Gemini Flash-Lite"), Model("gemini-flash-latest", "Gemini Flash"))

    /**
     * Text models with no free use (limit 0 in AI Studio's free tier, Dec 2026). Others
     * found to have none are hidden when Google says so (see [hide]).
     */
    private val PAID = Regex("""\b(neon|carbon|argon)\b|-pro\b| pro\b""", RegexOption.IGNORE_CASE)

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _models = MutableStateFlow<List<Model>>(emptyList())
    /** The models the key can use; empty without a key. */
    val models: StateFlow<List<Model>> = _models.asStateFlow()

    fun init(context: Context) {
        app = context.applicationContext
        Quota.init(app)
        if (key() == null) return
        _models.value = Settings.geminiModels(app)?.let(::parseCached) ?: DEFAULTS
        scope.launch { runCatching { refresh() } }
    }

    /** The creativity picked in Settings. */
    fun temperature(): Float = Settings.temperature(app)

    /** The user's keys, in the order they are used. */
    fun keys(): List<String> = if (::app.isInitialized) Settings.googleKeys(app) else emptyList()

    /** The first key, or null without one. */
    fun key(): String? = keys().firstOrNull()

    private val tagCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** A short name for [key] for the app's own counts: part of its SHA-256, never the key itself. */
    fun tagOf(key: String): String = tagCache.getOrPut(key) {
        java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }.take(12)
    }

    fun tags(): List<String> = keys().map(::tagOf)

    /** The key a request to [modelId] goes with: the first with free requests left today, or null. */
    fun keyFor(modelId: String): String? = keys().firstOrNull { Quota.usedOn(tagOf(it), modelId) < Quota.limitsOf(modelId).rpd }

    /** "1" for the first key. */
    fun numberOf(key: String): Int = keys().indexOf(key) + 1

    /**
     * Checks [key] with Google and adds it after the others; the first one also loads the
     * models. Returns an error, or null.
     */
    suspend fun addKey(key: String): String? = withContext(Dispatchers.IO) {
        val k = key.trim()
        if (k in keys()) return@withContext "This key is already added."
        val list = try {
            listModels(k)
        } catch (e: Exception) {
            return@withContext e.message ?: "Could not reach Google"
        }
        val first = keys().isEmpty()
        Settings.setGoogleKeys(app, keys() + k)
        if (first) {
            save(list)
            com.owlex.ai.linux.LinuxEnv.stopAllModelShells()
        }
        AppLog.i(TAG, "Key ${keys().size} added; ${list.size} models")
        null
    }

    /** Removes the key at [index] (0 for the first). */
    fun removeKey(index: Int) {
        val list = keys().toMutableList()
        if (index !in list.indices) return
        list.removeAt(index)
        if (list.isEmpty()) { removeKeys(); return }
        Settings.setGoogleKeys(app, list)
        // The first key changed: programs in Linux get the new one, and its models are loaded.
        if (index == 0) {
            com.owlex.ai.linux.LinuxEnv.stopAllModelShells()
            scope.launch { runCatching { refresh() } }
        }
        AppLog.i(TAG, "Key ${index + 1} removed; ${list.size} left")
    }

    /** Hides [modelId] from the picker for good: Google said it is not free on this key. */
    private fun hide(modelId: String) {
        Settings.setGeminiHidden(app, Settings.geminiHidden(app) + modelId)
        _models.value = _models.value.filter { it.id != modelId }
        Settings.setGeminiModels(app, JSONArray(_models.value.map { JSONObject().put("id", it.id).put("name", it.name).put("input", it.inputLimit) }).toString())
        AppLog.w(TAG, "$modelId hidden (not free, or no longer offered)")
    }

    /** How many models were hidden as not free. */
    fun hiddenCount(): Int = Settings.geminiHidden(app).size

    /** Shows the hidden models again (for a key with billing, or a new free tier). */
    suspend fun unhideAll() {
        Settings.setGeminiHidden(app, emptySet())
        runCatching { refresh() }
    }

    /** Gemini's own function calling: not for Gemma and the speech models. */
    fun canCallFunctions(modelId: String): Boolean = !modelId.startsWith("gemma") && "transcribe" !in modelId

    /** How one model did when tried: [kept] false when it was removed from the list. */
    data class Tried(val model: Model, val works: Boolean, val kept: Boolean, val note: String)

    /**
     * Asks every model in the list for a one-word answer, and removes the ones Google does not
     * serve to this key (gone, not free, not for chat). A model that is only busy or out of
     * today's requests stays. [onModel] hears which one is being tried.
     */
    suspend fun testModels(onModel: (index: Int, total: Int, name: String) -> Unit, onResult: (Tried) -> Unit) = withContext(Dispatchers.IO) {
        val key = key() ?: return@withContext
        val list = _models.value.toList()
        AppLog.i(TAG, "Testing ${list.size} models")
        list.forEachIndexed { i, m ->
            onModel(i, list.size, m.name)
            val body = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "Reply with the word OK.")))))
                .put("generationConfig", JSONObject().put("maxOutputTokens", 16))
            val tried = try {
                val c = open("models/${m.id}:generateContent", key, body.toString())
                c.readTimeout = 40_000
                val code = c.responseCode
                if (code == 200) {
                    c.disconnect()
                    Tried(m, works = true, kept = true, note = "Works")
                } else {
                    val problem = failure(c, m.id, tagOf(key))
                    c.disconnect()
                    val text = problem.message.orEmpty()
                    // Not served here at all: gone, unknown, or not a model to chat with.
                    val useless = problem is Gone || code == 404 || (problem is Busy && problem !is Quota.DailyLimit) ||
                        (code == 400 && (text.contains("not supported", true) || text.contains("not found", true)))
                    if (useless && _models.value.any { it.id == m.id }) hide(m.id)
                    val kept = _models.value.any { it.id == m.id }
                    Tried(m, works = false, kept = kept, note = if (kept) text.take(140) else "Removed: " + when {
                        code == 429 -> "no free use"
                        problem is Busy -> "busy, did not answer"
                        else -> "Google does not offer it to this key"
                    })
                }
            } catch (e: java.net.SocketTimeoutException) {
                // No answer in time: as useless as a busy one.
                if (_models.value.any { it.id == m.id }) hide(m.id)
                Tried(m, works = false, kept = false, note = "Removed: did not answer in time")
            } catch (e: java.io.IOException) {
                // The phone's connection, not the model: kept.
                Tried(m, works = false, kept = true, note = "Could not reach Google")
            }
            AppLog.i(TAG, "Test ${m.id}: ${if (tried.works) "works" else tried.note}")
            onResult(tried)
        }
    }

    /** Removes every key: Google's models leave the picker. */
    fun removeKeys() {
        Settings.setGoogleKeys(app, emptyList())
        Settings.setGeminiModels(app, null)
        Settings.setGeminiHidden(app, emptySet())
        _models.value = emptyList()
        com.owlex.ai.linux.LinuxEnv.stopAllModelShells()
        AppLog.i(TAG, "Keys removed")
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        val key = key() ?: return@withContext
        save(listModels(key))
    }

    private fun save(list: List<Model>) {
        val chosen = list.ifEmpty { DEFAULTS }
        _models.value = chosen
        Settings.setGeminiModels(app, JSONArray(chosen.map { JSONObject().put("id", it.id).put("name", it.name).put("input", it.inputLimit) }).toString())
    }

    private fun parseCached(json: String): List<Model>? = runCatching {
        val a = JSONArray(json)
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Model(o.getString("id"), o.getString("name"), o.optInt("input")) } }
    }.getOrNull()

    private fun open(path: String, key: String, post: String? = null): HttpURLConnection =
        (URL("$BASE/$path").openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            // Thinking models can be silent for minutes before their first words.
            readTimeout = 240_000
            setRequestProperty("x-goog-api-key", key)
            if (post != null) {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(post.toByteArray()) }
            }
        }

    /** Google's servers are overloaded or failed for a moment: worth trying again. */
    open class Busy(message: String) : Exception(message)

    /** Google no longer serves this model to this key: it was hidden from the list. */
    class Gone(message: String) : Exception(message)

    /** Google's safety filter stopped the reply at its start ([reason]: PROHIBITED_CONTENT, SAFETY…). */
    class Blocked(val reason: String) : Exception("Google stopped this reply ($reason)")

    /** Waits before each new try when Google is busy. */
    private val RETRY_SECONDS = listOf(3, 6, 12, 20, 30, 45)
    private val BLOCKED_REASONS = setOf("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "IMAGE_SAFETY")
    /** How many times a reply cut off early is asked to go on. */
    private const val MAX_CONTINUES = 3

    /** The text Google sends with a failed request, made readable. */
    private fun failure(c: HttpURLConnection, modelId: String? = null, tag: String? = null): Exception {
        val code = c.responseCode
        val body = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
        val message = runCatching { JSONObject(body).getJSONObject("error").getString("message") }.getOrNull()
        val perDay = code == 429 && (message?.contains("per day", true) == true || message?.contains("PerDay") == true)
        // Google names the model it counted: an older name shares its newer model's day.
        val counted = message?.let { Regex("""model:\s*([\w.\-]+)""").find(it)?.groupValues?.get(1) }
        if (perDay && modelId != null && counted != null) Quota.learnShared(modelId, counted)
        if (code == 429 && modelId != null) {
            message?.let { Quota.learn(modelId, tag, it) }
            Quota.hit(modelId, (if (perDay) "Requests per day" else "Per minute") + if (tag != null && keys().size > 1) " · key ${tags().indexOf(tag) + 1}" else "")
        }
        val text = when (code) {
            400 -> if (message?.contains("API key", true) == true) "Google says this key is not valid." else message ?: "Bad request"
            401, 403 -> "Google refused this key: ${message ?: "permission denied"}"
            429 -> if (modelId != null && message != null && Regex("""limit:\s*0\b""").containsMatchIn(message)) {
                hide(modelId)
                "This model has no free use on your key, so it was removed from the list. Pick another model."
            } else if (message?.contains("per day", true) == true || message?.contains("PerDay") == true) {
                "Today's free requests for this model are used up. Pick another model (Flash-Lite allows the most), or try tomorrow."
            } else {
                "Too many requests to this model in a minute (Google's free limit). Wait a minute, or pick another model."
            }
            else -> "Google answered $code${message?.let { ": $it" } ?: ""}"
        }
        AppLog.w(TAG, "HTTP $code: ${message ?: body.take(200)}")
        if (code == 404 && modelId != null && message?.contains("no longer available", true) == true) {
            hide(modelId)
            return Gone("Google no longer offers this model, so it was removed from the list. Pick another model.")
        }
        if (code == 500 || code == 502 || code == 503 || code == 504) return Busy("Google's servers are busy right now ($code). Try again in a moment.")
        // This key has no requests left today for the model: the next key goes on with it.
        if (perDay && modelId != null && !Regex("""limit:\s*0\b""").containsMatchIn(message.orEmpty())) {
            tag?.let { Quota.useUp(it, modelId) }
            return Quota.DailyLimit(text)
        }
        return IllegalStateException(text)
    }

    /** Text models that can chat: Gemini and Gemma, without embeddings, speech or images. */
    private fun listModels(key: String): List<Model> {
        val c = open("models?pageSize=200", key)
        if (c.responseCode != 200) throw failure(c)
        val models = JSONObject(c.inputStream.bufferedReader().readText()).optJSONArray("models") ?: JSONArray()
        val skip = listOf("embedding", "tts", "image", "audio", "live", "vision", "aqa", "robotics", "computer-use", "learnlm")
        return (0 until models.length()).map { models.getJSONObject(it) }.filter { m ->
            val id = m.getString("name").removePrefix("models/")
            val methods = m.optJSONArray("supportedGenerationMethods")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
            "generateContent" in methods && (id.startsWith("gemini") || id.startsWith("gemma")) && skip.none { it in id }
        }.map { m ->
            val id = m.getString("name").removePrefix("models/")
            Model(id, m.optString("displayName").ifBlank { id }, m.optInt("inputTokenLimit"))
        }.filter { m ->
            // Free models only: not the paid ones, nor any Google said has no free use.
            !PAID.containsMatchIn(m.id) && !PAID.containsMatchIn(m.name) && m.id !in Settings.geminiHidden(app)
        }.sortedWith(
            // Flash-Lite first: by far the most free requests a day (500 against 20).
            compareBy({ !(it.id.contains("flash-lite") || it.id.contains("flash_lite")) }, { !it.id.startsWith("gemini") }, { !it.id.contains("flash") }, { it.id })
        )
    }

    /** What was said in [audio], written down in its own language, by [modelId]. */
    suspend fun transcribe(modelId: String, audio: Attachment, hint: String? = null): String {
        var text = ""
        generate(
            modelId,
            listOf(
                Turn("system", "Write down exactly what is said in the recording, in the language it is spoken in. " +
                    "Reply with the words only: no quotes, no notes, no translation. If nothing is said, reply with nothing." +
                    (hint?.let { "\n\n$it" } ?: "")),
                Turn("user", "", listOf(audio))
            ),
            0f, { false }, { text = it }
        )
        return text.trim()
    }

    /**
     * Writes the reply to [turns] with [modelId], streaming: [onText] gets the whole reply so
     * far; it ends early when [stopWhen] says so. Returns a short line about it.
     */
    suspend fun generate(
        modelId: String,
        turns: List<Turn>,
        temperature: Float,
        stopWhen: (String) -> Boolean,
        onText: (String) -> Unit,
        /** A line about waiting for Google (busy, trying again), or null once it answers. */
        onWait: (String?) -> Unit = {},
        /**
         * Functions the model may call (Gemini's own function calling). A call comes back in
         * the text as a fenced block, ```mcp {"tool": name, "arguments": {…}}```, as if written.
         */
        functions: JSONArray? = null
    ): String = withContext(Dispatchers.IO) {
        if (keys().isEmpty()) error("Add your Google AI key in Settings first.")
        val body = JSONObject()
        turns.firstOrNull { it.role == "system" }?.let { body.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", it.text)))) }
        // Gemini wants user and model turns; two in a row of the same role are joined.
        val contents = JSONArray()
        var lastRole = ""
        var lastText = StringBuilder()
        var lastFiles = mutableListOf<Attachment>()
        var fileTokens = 0
        var fileChars = 0
        fun flush() {
            if (lastRole.isEmpty()) return
            val parts = JSONArray()
            // Files first, then the words about them.
            lastFiles.forEach { a ->
                Attachments.partsOf(a).forEach { p ->
                    p.optJSONObject("inlineData")?.let { fileChars += it.optString("data").length; fileTokens += Attachments.tokensOf(a) }
                    parts.put(p)
                }
            }
            if (lastText.isNotBlank() || lastFiles.isEmpty()) parts.put(JSONObject().put("text", lastText.toString()))
            contents.put(JSONObject().put("role", lastRole).put("parts", parts))
        }
        turns.filter { it.role != "system" }.forEach { t ->
            val role = if (t.role == "assistant") "model" else "user"
            if (role == lastRole) { lastText.append("\n\n").append(t.text); lastFiles += t.attachments }
            else { flush(); lastRole = role; lastText = StringBuilder(t.text); lastFiles = t.attachments.toMutableList() }
        }
        flush()
        body.put("contents", contents)
        body.put("generationConfig", JSONObject().put("temperature", temperature.toDouble()).put("maxOutputTokens", 32768))
        if (functions != null && functions.length() > 0) body.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", functions)))

        val started = System.currentTimeMillis()
        val text = StringBuilder()
        var firstAt = 0L
        var stopped = false
        var usedTokens = 0
        var piece = 0
        // The key the reply went with, and how often the connection dropped before any words.
        var keyNow = ""
        var drops = 0
        // A reply Google ends early (cut off in the middle of a code block) is asked to go on
        // from where it stopped, a few times at most.
        while (true) {
        val payload = if (piece == 0) body.toString() else JSONObject(body.toString()).apply {
            val more = getJSONArray("contents")
            more.put(JSONObject().put("role", "model").put("parts", JSONArray().put(JSONObject().put("text", text.toString()))))
            more.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text",
                "Your reply was cut off. Continue it exactly from the last character, with no repetition and nothing before it."))))
        }.toString()
        val before = text.length
        var finish = ""
        var ratings = ""
        // Busy servers and dropped connections are tried again a few times, waiting longer
        // each time, before giving up.
        var attempt = 0
        var ok: HttpURLConnection? = null
        // About 3 characters a token (fewer for Arabic): the real count replaces it afterwards.
        // Pictures and PDFs are sent as data: they count by Google's own measure, not by size.
        val estimate = (payload.length - fileChars) / 3 + fileTokens + 2000
        var ticket = 0L
        var tag = ""
        while (ok == null) {
            // The first key with requests left today for this model; when one is used up, the next goes on at once.
            val key = keyFor(modelId) ?: run {
                onWait(null)
                Quota.hit(modelId, "Requests per day")
                val n = keys().size
                throw Quota.DailyLimit(
                    if (n > 1) "Today's free requests for this model are used up on all $n keys."
                    else "Today's ${Quota.limitsOf(modelId).rpd} free requests for this model are used up."
                )
            }
            if (keyNow.isNotEmpty() && key != keyNow) {
                AppLog.i(TAG, "$modelId: key ${numberOf(keyNow)} has no free requests left today; going on with key ${numberOf(key)} of ${keys().size}")
                onWait("Key ${numberOf(keyNow)} is used up for today: going on with key ${numberOf(key)}…")
            }
            keyNow = key
            tag = tagOf(key)
            ticket = try { Quota.acquire(modelId, tag, estimate, onWait) } catch (e: Quota.DailyLimit) { continue }
            val problem: Exception = try {
                val conn = open("models/$modelId:streamGenerateContent?alt=sse", key, payload)
                val code = conn.responseCode
                if (code == 200) { ok = conn; continue }
                // Not taken by Google: not counted against the key's day or minute.
                if (code == 429 || code >= 500) Quota.uncount(modelId, tag, ticket)
                failure(conn, modelId, tag).also { conn.disconnect() }
            } catch (e: java.io.IOException) {
                AppLog.w(TAG, "$modelId: connection failed: ${e.message}")
                // Never reached Google (no network, no address); a timeout may have been taken, so it stays counted.
                if (e !is java.net.SocketTimeoutException) Quota.uncount(modelId, tag, ticket)
                Busy("Could not reach Google: ${e.message ?: e.javaClass.simpleName}")
            }
            // Google says this key's day is used up: it is marked so, and the next key is tried.
            if (problem is Quota.DailyLimit) continue
            if (problem !is Busy || attempt >= RETRY_SECONDS.size) { onWait(null); throw problem }
            val wait = RETRY_SECONDS[attempt++]
            AppLog.i(TAG, "$modelId busy; try ${attempt + 1} of ${RETRY_SECONDS.size + 1} in $wait s")
            for (left in wait downTo 1) {
                onWait("Google is busy, trying again in $left s (${attempt}/${RETRY_SECONDS.size})")
                kotlinx.coroutines.delay(1000)
            }
            onWait("Trying again…")
        }
        onWait(null)
        val c: HttpURLConnection = ok
        var tokensNow = 0
        val added = StringBuilder()
        var dropped = false
        try {
            c.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    currentCoroutineContext().ensureActive()
                    if (!line.startsWith("data:")) continue
                    val chunk = runCatching { JSONObject(line.removePrefix("data:").trim()) }.getOrNull() ?: continue
                    chunk.optJSONObject("usageMetadata")?.optInt("totalTokenCount")?.takeIf { it > 0 }?.let { tokensNow = it }
                    val candidate = chunk.optJSONArray("candidates")?.optJSONObject(0) ?: continue
                    candidate.optString("finishReason").takeIf { it.isNotEmpty() }?.let { finish = it }
                    // Why a filter stopped it: kept for the log.
                    if (candidate.has("safetyRatings") || chunk.has("promptFeedback")) {
                        ratings = (candidate.optJSONArray("safetyRatings")?.toString().orEmpty() + " " + chunk.optJSONObject("promptFeedback")?.toString().orEmpty()).trim()
                    }
                    val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: continue
                    for (i in 0 until parts.length()) {
                        val part = parts.getJSONObject(i)
                        if (part.optBoolean("thought")) continue
                        val call = part.optJSONObject("functionCall")
                        if (call != null) {
                            val block = JSONObject().put("tool", call.optString("name")).put("arguments", call.optJSONObject("args") ?: JSONObject())
                            added.append(if (text.isEmpty() && added.isEmpty()) "" else "\n\n").append("```mcp\n").append(block.toString()).append("\n```")
                            continue
                        }
                        added.append(part.optString("text"))
                    }
                    // The first words of a continuation may repeat the end of the reply so far.
                    if (piece > 0 && text.length == before && added.length < 400 && !added.contains('\n')) continue
                    if (added.isNotEmpty()) {
                        if (piece > 0 && text.length == before) {
                            val tail = text.takeLast(200).toString()
                            var skip = 0
                            for (n in minOf(tail.length, added.length) downTo 8) if (tail.endsWith(added.substring(0, n))) { skip = n; break }
                            text.append(added, skip, added.length)
                        } else text.append(added)
                        added.setLength(0)
                    }
                    if (text.isNotEmpty()) {
                        if (firstAt == 0L) firstAt = System.currentTimeMillis()
                        val all = text.toString()
                        onText(all)
                        if (stopWhen(all)) { stopped = true; break }
                    }
                }
            }
            if (added.isNotEmpty()) { text.append(added); onText(text.toString()) }
        } catch (e: java.io.IOException) {
            // The connection dropped, or Google said nothing for minutes, in the middle of the reply.
            AppLog.w(TAG, "$modelId: the reply stopped: ${e.message ?: e.javaClass.simpleName}")
            if (added.isNotEmpty()) { text.append(added); added.setLength(0); onText(text.toString()) }
            if (text.length == before) {
                // Nothing came: the same request again, twice at most.
                if (drops >= 2) throw Busy("Google stopped answering. Try again in a moment.")
                drops++
                dropped = true
            } else finish = "" // Words came: the rest is asked for below, as for a reply cut off.
        } finally {
            c.disconnect()
        }
        if (tokensNow > 0) { Quota.record(modelId, tag, ticket, tokensNow); usedTokens += tokensNow }
        if (dropped) { onWait("The connection to Google dropped, trying again…"); continue }
        val cut = !stopped && (finish != "STOP" || text.split("```").size % 2 == 0)
        if (!stopped && (finish != "STOP" || cut)) AppLog.w(TAG, "$modelId ended with ${finish.ifEmpty { "no reason" }}${if (cut) ", reply cut off at ${text.length} characters" else ""}")
        val blocked = finish in BLOCKED_REASONS
        // Stopped before saying anything worth keeping: the caller asks again.
        if (blocked && !stopped && text.length < 40) {
            AppLog.w(TAG, "$modelId: $finish after \"${text.toString().take(40)}\"${if (ratings.isNotEmpty()) "; ratings: ${ratings.take(600)}" else ""}")
            throw Blocked(finish)
        }
        if (!cut || stopped || piece >= MAX_CONTINUES || text.length == before && piece > 0 || blocked) break
        piece++
        onWait("Continuing the reply…")
        }
        val ended = System.currentTimeMillis()
        val line = String.format(
            Locale.US, "%d characters · %d tokens · started in %.1f s · %.1f s in all · %d/%d today",
            text.length, usedTokens, ((if (firstAt > 0) firstAt else ended) - started) / 1000.0, (ended - started) / 1000.0,
            Quota.usedToday(modelId), Quota.dailyOf(modelId)
        ) + if (keys().size > 1) " · key ${numberOf(keyNow)} of ${keys().size}" else ""
        AppLog.i(TAG, "Reply from $modelId: $line${if (piece > 0) ", in ${piece + 1} parts" else ""}${if (stopped) ", stopped at a command" else ""}")
        line
    }
}
