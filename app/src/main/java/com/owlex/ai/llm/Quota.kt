package com.owlex.ai.llm

import android.content.Context
import com.owlex.ai.AppLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Keeps the app inside Google's free limits for each model, so a long task never hits a
 * limit error halfway: requests per minute (RPM), tokens per minute (TPM) and requests per
 * day (RPD). Before a request it waits, if needed, until the last minute has room; the day's
 * count is saved and starts again at midnight Pacific time, as Google's does.
 *
 * Each of the user's keys is counted on its own (by a [Gemini.tagOf] name, never the key):
 * Google's limits are per key's project, so a second key brings a second day of requests.
 */
object Quota {
    private const val TAG = "Quota"

    data class Limits(val rpm: Int, val tpm: Int, val rpd: Int)

    /** The free tier's limits (Google AI Studio, Dec 2026). */
    fun limitsOf(modelId: String): Limits {
        val id = modelId.lowercase()
        val base = when {
            "flash-lite" in id -> Limits(rpm = 15, tpm = 250_000, rpd = 500)
            "flash" in id -> Limits(rpm = 10, tpm = 250_000, rpd = 250)
            "gemma" in id -> Limits(rpm = 30, tpm = 15_000, rpd = 14_400)
            else -> Limits(rpm = 5, tpm = 125_000, rpd = 100)
        }
        // What Google said the limits of this key are, when it refused a request: newer models
        // often allow far fewer (20 a day) than the older ones of the same name.
        if (!::app.isInitialized) return base
        val rpd = prefs.getInt("rpd|$modelId", 0).takeIf { it > 0 } ?: base.rpd
        val rpm = prefs.getInt("rpm|$modelId", 0).takeIf { it > 0 } ?: base.rpm
        return base.copy(rpm = rpm, rpd = rpd)
    }

    /**
     * Learns from Google's 429 [message] for [modelId] ("limit: 20 … per day"): the limit is
     * kept, and when the day's is reached no more requests go to it until tomorrow.
     */
    fun learn(modelId: String, tag: String?, message: String) {
        if (!::app.isInitialized) return
        val limit = Regex("""limit:\s*(\d+)""").find(message)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 } ?: return
        val perDay = message.contains("per day", true) || message.contains("PerDay")
        val perMinute = message.contains("per minute", true) || message.contains("PerMinute")
        val edit = prefs.edit()
        if (perDay) {
            edit.putInt("rpd|$modelId", limit)
            // Today's count is set to the limit: the app stops asking it with this key until Google's day ends.
            if (tag != null) edit.putString(slot(tag, modelId), "${today()}|${maxOf(usedOn(tag, modelId), limit)}")
        } else if (perMinute) edit.putInt("rpm|$modelId", limit)
        edit.apply()
        AppLog.i(TAG, "$modelId: Google's limit is $limit ${if (perDay) "a day" else if (perMinute) "a minute" else ""}")
        changes.value++
    }

    /** Stays this far under each per-minute limit, for requests from elsewhere with the same key. */
    private const val MARGIN = 0.85

    /** The model's requests for today are used up. */
    class DailyLimit(message: String) : Gemini.Busy(message)

    private class Request(val at: Long, var tokens: Int)

    private val mutex = Mutex()
    private val recent = mutableMapOf<String, ArrayDeque<Request>>()
    private lateinit var app: Context

    fun init(context: Context) {
        app = context.applicationContext
        // Counts kept before there could be several keys belong to the first key.
        if (!prefs.getBoolean("per_key", false)) {
            val first = com.owlex.ai.Settings.googleKey(app)?.let(Gemini::tagOf)
            val edit = prefs.edit()
            if (first != null) prefs.all.forEach { (k, v) ->
                if (v !is String || k == "hits" || '|' in k || k.startsWith("@") || k.startsWith("t:@")) return@forEach
                if (k.startsWith("t:")) edit.putString("t:" + slot(first, k.removePrefix("t:")), v) else edit.putString(slot(first, k), v)
                edit.remove(k)
            }
            edit.putBoolean("per_key", true).apply()
        }
    }

    /** Where [modelId]'s counts for the key named [tag] are kept: with the model whose limits it shares. */
    private fun slot(tag: String, modelId: String) = "@$tag/${sharedWith(modelId)}"

    /** The model whose daily limit [modelId] shares: Google counts an older name as its newer model. */
    private fun sharedWith(modelId: String): String =
        if (::app.isInitialized) (prefs.all["as|$modelId"] as? String) ?: modelId else modelId

    /** Google counted a request to [modelId] as one to [counted] (gemini-3.7-flash as gemini-3.8-flash). */
    fun learnShared(modelId: String, counted: String) {
        if (!::app.isInitialized || counted == modelId || sharedWith(modelId) == counted) return
        prefs.edit().putString("as|$modelId", counted).apply()
        AppLog.i(TAG, "$modelId shares its daily limit with $counted")
        changes.value++
    }

    private val prefs get() = app.getSharedPreferences("quota", Context.MODE_PRIVATE)

    /** Google's day: it ends at midnight in California. */
    private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("America/Los_Angeles") }
        .format(Date())

    /** Requests sent to [modelId] today with the key named [tag]. */
    fun usedOn(tag: String, modelId: String): Int {
        if (!::app.isInitialized) return 0
        // Read as whatever it is: a number kept under another key must not stop the app.
        val saved = prefs.all[slot(tag, modelId)] as? String ?: return 0
        val (day, count) = saved.split('|').let { it[0] to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
        return if (day == today()) count else 0
    }

    /** Requests sent to [modelId] today, with all the keys. */
    fun usedToday(modelId: String): Int = Gemini.tags().sumOf { usedOn(it, modelId) }

    /** Today's free requests of [modelId] with all the keys together. */
    fun dailyOf(modelId: String): Int = limitsOf(modelId).rpd * Gemini.keys().size.coerceAtLeast(1)

    /** Requests sent today with the key named [tag], all models together. */
    fun usedByKey(tag: String): Int {
        if (!::app.isInitialized) return 0
        return prefs.all.keys.filter { it.startsWith("@$tag/") }.sumOf { usedOn(tag, it.substringAfter('/')) }
    }

    /** Google said the key named [tag] has no requests left today for [modelId]: it is not asked again until tomorrow. */
    fun useUp(tag: String, modelId: String) {
        if (!::app.isInitialized) return
        prefs.edit().putString(slot(tag, modelId), "${today()}|${maxOf(usedOn(tag, modelId), limitsOf(modelId).rpd)}").apply()
        changes.value++
    }

    private fun countToday(tag: String, modelId: String) {
        prefs.edit().putString(slot(tag, modelId), "${today()}|${usedOn(tag, modelId) + 1}").apply()
        changes.value++
    }

    /** Bumped whenever a count changes, so the usage sheet can follow. */
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0)

    private fun tokensOn(tag: String, modelId: String): Long {
        if (!::app.isInitialized) return 0
        val saved = prefs.all["t:" + slot(tag, modelId)] as? String ?: return 0
        val parts = saved.split('|')
        return if (parts[0] == today()) parts.getOrNull(1)?.toLongOrNull() ?: 0 else 0
    }

    /** Tokens [modelId] used today (Google's own count), with all the keys. */
    fun tokensToday(modelId: String): Long = Gemini.tags().sumOf { tokensOn(it, modelId) }

    private fun addTokens(tag: String, modelId: String, tokens: Int) {
        prefs.edit().putString("t:" + slot(tag, modelId), "${today()}|${tokensOn(tag, modelId) + tokens}").apply()
    }

    /** Every model used today, with its requests (all the keys together). */
    fun modelsToday(): Map<String, Int> {
        if (!::app.isInitialized) return emptyMap()
        val tags = Gemini.tags().toSet()
        // Only the day's counts ("@key/model" = "day|count"): Google's limits are kept as numbers beside them.
        return prefs.all.filter { (k, v) -> v is String && k.startsWith("@") && k.substring(1).substringBefore('/') in tags }.keys
            .map { it.substringAfter('/') }.distinct()
            .associateWith { usedToday(it) }.filterValues { it > 0 }
    }

    /** This minute's requests and tokens for [modelId], and when the oldest leaves it. */
    data class Minute(val requests: Int, val tokens: Int, val freeAt: Long?)

    fun minute(modelId: String): Minute {
        val now = System.currentTimeMillis()
        // The key in use now for this model.
        val tag = (Gemini.keyFor(modelId) ?: Gemini.key())?.let(Gemini::tagOf) ?: return Minute(0, 0, null)
        val list = runCatching { synchronized(recent) { recent[slot(tag, modelId)]?.toList() } }.getOrNull().orEmpty().filter { now - it.at < 60_000 }
        return Minute(list.size, list.sumOf { it.tokens }, list.minOfOrNull { it.at }?.plus(60_000))
    }

    /** When Google's day ends: midnight in California, in the phone's time. */
    fun resetAt(): Long {
        val cal = java.util.Calendar.getInstance(TimeZone.getTimeZone("America/Los_Angeles"))
        cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0); cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0); cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    /** A limit Google (or the app) stopped a request for. */
    data class Hit(val at: Long, val modelId: String, val what: String)

    fun hit(modelId: String, what: String) {
        if (!::app.isInitialized) return
        val kept = hits().filter { System.currentTimeMillis() - it.at < 86_400_000 }.takeLast(19) + Hit(System.currentTimeMillis(), modelId, what)
        prefs.edit().putString("hits", kept.joinToString("\n") { "${it.at}|${it.modelId}|${it.what}" }).apply()
        changes.value++
    }

    fun hits(): List<Hit> {
        if (!::app.isInitialized) return emptyList()
        return (prefs.all["hits"] as? String).orEmpty().split('\n').mapNotNull { line ->
            val p = line.split('|')
            if (p.size < 3) null else p[0].toLongOrNull()?.let { Hit(it, p[1], p.drop(2).joinToString("|")) }
        }.filter { System.currentTimeMillis() - it.at < 86_400_000 }
    }

    /** The context window of [modelId], in tokens. */
    fun contextOf(modelId: String): Int {
        Gemini.inputLimitOf(modelId)?.let { return it }
        val id = modelId.lowercase()
        return when {
            "gemma-3n" in id || "gemma3n" in id -> 32_768
            "gemma-3-1b" in id -> 32_768
            "gemma" in id -> 131_072
            else -> 1_048_576
        }
    }

    /**
     * How much of a chat [modelId] is sent each time, in characters (about 3 a token): an
     * eighth of its free tokens a minute, so several requests fit in a minute, and never more
     * than half of what it can read.
     */
    fun historyChars(modelId: String): Int {
        val tokens = minOf(contextOf(modelId) / 2, limitsOf(modelId).tpm / 8).coerceAtLeast(4_000)
        return tokens * 3
    }

    /**
     * Waits until a request of about [tokens] to [modelId] with the key named [tag] fits in
     * this minute's limits, then counts it. [onWait] tells the user why it waits. Throws
     * [DailyLimit] when today's requests of that key are used up.
     */
    suspend fun acquire(modelId: String, tag: String, tokens: Int, onWait: (String?) -> Unit): Long {
        val limits = limitsOf(modelId)
        val rpm = (limits.rpm * MARGIN).toInt().coerceAtLeast(1)
        val tpm = (limits.tpm * MARGIN).toInt()
        var waited = false
        while (true) {
            val wait = mutex.withLock {
                val used = usedOn(tag, modelId)
                if (used >= limits.rpd) throw DailyLimit("Today's ${limits.rpd} free requests for this model are used up.")
                val now = System.currentTimeMillis()
                val list = synchronized(recent) { recent.getOrPut(slot(tag, modelId)) { ArrayDeque() } }
                while (list.isNotEmpty() && now - list.first().at >= 60_000) list.removeFirst()
                val inMinute = list.sumOf { it.tokens }
                // A request bigger than the whole minute's budget still goes, once the minute is empty.
                val fits = list.size < rpm && (inMinute + tokens <= tpm || list.isEmpty())
                if (fits) {
                    val request = Request(now, tokens)
                    list.addLast(request)
                    countToday(tag, modelId)
                    return@withLock -request.at
                }
                // Wait until enough of the oldest requests leave the minute.
                var freed = inMinute
                var until = list.first().at
                for ((i, r) in list.withIndex()) {
                    until = r.at
                    freed -= r.tokens
                    if (list.size - (i + 1) < rpm && freed + tokens <= tpm) break
                }
                (until + 60_000 - now).coerceAtLeast(500)
            }
            if (wait < 0) {
                if (waited) onWait(null)
                return -wait
            }
            if (!waited) { AppLog.i(TAG, "$modelId: waiting ${wait / 1000} s to stay under the free limit"); hit(modelId, "Per minute (waited ${wait / 1000} s)") }
            waited = true
            var left = wait
            while (left > 0) {
                onWait("Staying under Google's free limit: ${(left + 999) / 1000} s")
                delay(minOf(1000L, left))
                left -= 1000
            }
        }
    }

    /**
     * Takes back the request [ticket] (from [acquire]) that Google did not take: busy (503),
     * a limit (429) or never reached. Counted, such tries used up a key's day after a few real
     * requests (7 of 20) when Google was overloaded. A day Google really ends is learned from its 429.
     */
    suspend fun uncount(modelId: String, tag: String, ticket: Long) = mutex.withLock {
        synchronized(recent) { recent[slot(tag, modelId)]?.removeAll { it.at == ticket } }
        val used = usedOn(tag, modelId)
        if (used > 0) prefs.edit().putString(slot(tag, modelId), "${today()}|${used - 1}").apply()
        changes.value++
    }

    /** Puts the real token count of the request [ticket] (from [acquire]) in its place. */
    suspend fun record(modelId: String, tag: String, ticket: Long, tokens: Int) = mutex.withLock {
        recent[slot(tag, modelId)]?.firstOrNull { it.at == ticket }?.tokens = tokens
        addTokens(tag, modelId, tokens)
        changes.value++
    }
}
