package com.owlex.ai.llm

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.core.content.FileProvider
import com.owlex.ai.AppLog
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A file attached to a message: a picture or a document, kept in the app's own folder. */
data class Attachment(val path: String, val name: String, val mime: String, val size: Long) {
    val isImage: Boolean get() = mime.startsWith("image/")
    val isAudio: Boolean get() = mime.startsWith("audio/")
    val file: File get() = File(path)

    /** "PDF", "TXT", "PNG": the kind of file, as a tile shows it. */
    val kind: String
        get() = name.substringAfterLast('.', "").uppercase().takeIf { it.isNotEmpty() && it.length <= 5 }
            ?: mime.substringAfter('/').uppercase().take(5)
}

/**
 * Attachments: copied into files/attachments when picked (pictures made smaller, at most
 * [MAX_SIDE] pixels a side), and turned into what Gemini reads: pictures and PDFs as data,
 * text and code files as text. Other kinds are named to the model, which cannot read them.
 */
object Attachments {
    private const val TAG = "Attachments"
    private const val MAX_SIDE = 2048
    private const val MAX_BYTES = 15L * 1024 * 1024
    private const val MAX_TEXT = 120_000

    private lateinit var app: Context
    private val dir: File get() = File(app.filesDir, "attachments").apply { mkdirs() }

    /** The authority of the app's file provider (see AndroidManifest.xml). */
    val authority: String get() = app.packageName + ".updates"

    fun init(context: Context) {
        app = context.applicationContext
    }

    private val TEXT_EXTENSIONS = setOf(
        "txt", "md", "csv", "tsv", "json", "xml", "yaml", "yml", "toml", "ini", "log", "html", "htm", "css",
        "js", "ts", "jsx", "tsx", "kt", "kts", "java", "py", "rb", "php", "pl", "sh", "bash", "c", "h", "cpp",
        "hpp", "cc", "cs", "go", "rs", "swift", "sql", "gradle", "properties", "env", "conf", "srt", "vue", "dart", "lua", "r"
    )

    /** A new file for a voice message, in the attachments folder. */
    fun newVoiceFile(): File {
        val folder = File(dir, UUID.randomUUID().toString().take(12)).apply { mkdirs() }
        return File(folder, "voice-${System.currentTimeMillis()}.aac")
    }

    /** Long pasted [text] as a .txt file, the way it is sent: "Pasted text.txt". */
    fun fromText(text: String, name: String = "Pasted text.txt"): Attachment {
        val folder = File(dir, UUID.randomUUID().toString().take(12)).apply { mkdirs() }
        val out = File(folder, name)
        out.writeText(text)
        return Attachment(out.path, out.name, "text/plain", out.length()).also(::logged)
    }

    /** The recorded voice message [file] as an attachment. */
    fun voice(file: File): Attachment = Attachment(file.path, file.name, "audio/aac", file.length())

    /** A new file for the camera to write a photo to, and its address for the camera app. */
    fun cameraTarget(): Pair<File, Uri> {
        val file = File(File(app.cacheDir, "camera").apply { mkdirs() }, "photo-${System.currentTimeMillis()}.jpg")
        return file to FileProvider.getUriForFile(app, authority, file)
    }

    /** An address another app can open [attachment] with (to view it). */
    fun shareUri(attachment: Attachment): Uri = FileProvider.getUriForFile(app, authority, attachment.file)

    /** Copies what [uri] points to into the app. Call off the main thread. */
    fun import(uri: Uri, fallbackName: String? = null): Attachment {
        val resolver = app.contentResolver
        var name = fallbackName ?: "file"
        var size = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        if (size > MAX_BYTES) error("$name is too big (${size / (1024 * 1024)} MB). Files up to 15 MB can be attached.")
        val mime = resolver.getType(uri) ?: mimeOf(name)
        val folder = File(dir, UUID.randomUUID().toString().take(12)).apply { mkdirs() }
        val safe = name.replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { "file" }

        if (mime.startsWith("image/") && mime != "image/gif" && mime != "image/svg+xml") {
            val out = File(folder, safe.substringBeforeLast('.') + ".jpg")
            if (shrinkImage(uri, out)) {
                return Attachment(out.path, out.name, "image/jpeg", out.length()).also(::logged)
            }
        }
        val out = File(folder, safe)
        resolver.openInputStream(uri)?.use { input ->
            out.outputStream().use { output ->
                val copied = input.copyTo(output, 64 * 1024)
                if (copied > MAX_BYTES) { out.delete(); error("$name is too big. Files up to 15 MB can be attached.") }
            }
        } ?: error("Could not open $name")
        return Attachment(out.path, out.name, mime, out.length()).also(::logged)
    }

    private fun logged(a: Attachment) = AppLog.i(TAG, "Attached ${a.name} (${a.mime}, ${a.size / 1024} KB)")

    /** A picture at most [MAX_SIDE] a side, turned upright, as JPEG. */
    private fun shrinkImage(uri: Uri, out: File): Boolean = runCatching {
        val resolver = app.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return false
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        var bitmap = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return false
        val scale = MAX_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height)
        val rotation = runCatching {
            resolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        }.getOrDefault(0f)
        if (scale < 1f || rotation != 0f) {
            val m = Matrix().apply {
                if (scale < 1f) postScale(scale, scale)
                if (rotation != 0f) postRotate(rotation)
            }
            val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
            if (turned !== bitmap) bitmap.recycle()
            bitmap = turned
        }
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        bitmap.recycle()
        true
    }.getOrElse { AppLog.w(TAG, "Could not shrink a picture: ${it.message}"); false }

    private fun mimeOf(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: if (ext in TEXT_EXTENSIONS) "text/plain" else "application/octet-stream"
    }

    private fun isText(a: Attachment): Boolean =
        a.mime.startsWith("text/") || a.name.substringAfterLast('.', "").lowercase() in TEXT_EXTENSIONS ||
            a.mime in setOf("application/json", "application/xml", "application/javascript", "application/x-sh", "application/sql")

    /** What Gemini is sent for [a]: its data, its text, or a line naming it. */
    fun partsOf(a: Attachment): List<JSONObject> {
        if (!a.file.exists()) return listOf(JSONObject().put("text", "(The attached file ${a.name} is no longer on the phone.)"))
        return when {
            a.isImage || a.isAudio || a.mime == "application/pdf" -> listOf(
                JSONObject().put("text", "Attached: ${a.name}"),
                JSONObject().put(
                    "inlineData",
                    JSONObject().put("mimeType", a.mime).put("data", Base64.encodeToString(a.file.readBytes(), Base64.NO_WRAP))
                )
            )
            isText(a) -> {
                val text = runCatching { a.file.readText() }.getOrDefault("")
                val cut = if (text.length > MAX_TEXT) text.take(MAX_TEXT) + "\n… (the rest of the file was left out)" else text
                listOf(JSONObject().put("text", "Attached file ${a.name}:\n```\n$cut\n```"))
            }
            else -> listOf(
                JSONObject().put("text", "Attached file ${a.name} (${a.mime}, ${a.size / 1024} KB): this kind of file cannot be read here.")
            )
        }
    }

    /** About how many tokens [a] costs the model, for the free limit. */
    fun tokensOf(a: Attachment): Int = when {
        a.isImage -> 260
        // About 32 tokens a second; a voice note is about 8 KB a second.
        a.isAudio -> maxOf(100, (a.size / 250).toInt())
        a.mime == "application/pdf" -> maxOf(260, (a.size / 12).toInt())
        isText(a) -> (minOf(a.size, MAX_TEXT.toLong()) / 3).toInt()
        else -> 30
    }

    /** Removes the files of [list] from the phone. */
    fun delete(list: List<Attachment>) {
        list.forEach { a -> runCatching { a.file.delete(); a.file.parentFile?.takeIf { it.parentFile == dir }?.delete() } }
    }
}
