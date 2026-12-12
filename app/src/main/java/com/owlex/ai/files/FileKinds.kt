package com.owlex.ai.files

import java.io.File
import java.util.Locale

/** What a file is, which decides the reader it opens in. */
enum class FileKind {
    Folder, Text, Code, Markdown, Html, Svg, Json, Csv, Image, Pdf, Audio, Video, Archive, Font, Database, Binary;

    /** Read as text, so it can also be edited. */
    val isText get() = this == Text || this == Code || this == Markdown || this == Html || this == Svg || this == Json || this == Csv
}

object FileKinds {
    private val code = mapOf(
        "kt" to "kotlin", "kts" to "kotlin", "java" to "java", "py" to "python", "pyw" to "python",
        "js" to "javascript", "mjs" to "javascript", "cjs" to "javascript", "jsx" to "javascript",
        "ts" to "typescript", "tsx" to "typescript", "c" to "c", "h" to "c", "cc" to "c", "cpp" to "c",
        "cxx" to "c", "hpp" to "c", "cs" to "java", "go" to "go", "rs" to "rust", "swift" to "swift",
        "rb" to "ruby", "php" to "php", "sh" to "shell", "bash" to "shell", "zsh" to "shell", "fish" to "shell",
        "ps1" to "shell", "sql" to "sql", "lua" to "lua", "pl" to "perl", "r" to "r", "dart" to "java",
        "scala" to "java", "groovy" to "java", "gradle" to "kotlin", "css" to "javascript", "scss" to "javascript",
        "less" to "javascript", "vue" to "javascript", "svelte" to "javascript", "yaml" to "yaml", "yml" to "yaml",
        "toml" to "toml", "ini" to "toml", "cfg" to "toml", "conf" to "shell", "xml" to "javascript",
        "hs" to "haskell", "ex" to "ruby", "exs" to "ruby", "jl" to "python", "m" to "c", "zig" to "rust",
        "asm" to "c", "s" to "c", "bat" to "shell", "cmd" to "shell", "proto" to "c", "graphql" to "javascript",
        "dockerfile" to "dockerfile", "makefile" to "makefile", "cmake" to "shell", "nim" to "python", "v" to "go"
    )
    private val text = setOf(
        "txt", "log", "text", "env", "properties", "gitignore", "gitattributes", "editorconfig", "lock",
        "rst", "adoc", "tex", "bib", "srt", "vtt", "diff", "patch", "pem", "crt", "pub", "service", "desktop",
        "list", "sources", "rc", "profile", "bashrc", "npmrc", "license", "readme", "nfo", "mod", "sum", "in", "out"
    )
    private val images = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "heif", "avif", "ico", "wbmp")
    private val audio = setOf("mp3", "wav", "ogg", "oga", "opus", "m4a", "aac", "flac", "amr", "mid", "midi", "3ga", "weba")
    private val video = setOf("mp4", "m4v", "webm", "mkv", "3gp", "mov", "ts_video", "avi")
    private val archives = setOf("zip", "jar", "apk", "aar", "whl", "war", "epub", "docx", "xlsx", "pptx", "odt", "ods", "odp",
        "tar", "tgz", "gz", "deb", "ipa", "xpi", "crx", "nupkg", "vsix")
    private val fonts = setOf("ttf", "otf", "ttc")
    private val databases = setOf("db", "sqlite", "sqlite3", "db3")

    fun extensionOf(name: String): String {
        val lower = name.lowercase(Locale.ROOT)
        return when {
            lower == "dockerfile" || lower == "makefile" || lower == "license" || lower == "readme" -> lower
            lower.endsWith(".tar.gz") -> "tgz"
            '.' in lower.trimStart('.') -> lower.substringAfterLast('.')
            lower.startsWith(".") -> lower.removePrefix(".")
            else -> ""
        }
    }

    /** The highlighting language of a code file. */
    fun languageOf(name: String): String = code[extensionOf(name)] ?: when (extensionOf(name)) {
        "json" -> "javascript"
        "html", "htm", "svg" -> "javascript"
        "md", "markdown" -> "markdown"
        else -> ""
    }

    /** By its name, then by its first bytes when the name says nothing. */
    fun of(file: File): FileKind {
        if (file.isDirectory) return FileKind.Folder
        return guess(file.name) ?: sniff(file)
    }

    /** By the name alone (for long lists): null when the name does not tell. */
    fun guess(name: String): FileKind? {
        return when (extensionOf(name)) {
            "md", "markdown", "mdx" -> FileKind.Markdown
            "html", "htm", "xhtml" -> FileKind.Html
            "svg" -> FileKind.Svg
            "json", "jsonc", "geojson", "ipynb", "webmanifest" -> FileKind.Json
            "csv", "tsv" -> FileKind.Csv
            "pdf" -> FileKind.Pdf
            in images -> FileKind.Image
            in audio -> FileKind.Audio
            in video -> FileKind.Video
            in archives -> FileKind.Archive
            in fonts -> FileKind.Font
            in databases -> FileKind.Database
            in code -> FileKind.Code
            in text -> FileKind.Text
            else -> null
        }
    }

    /** Looks at the start of a file with no telling name. */
    private fun sniff(file: File): FileKind {
        val head = runCatching { file.inputStream().use { s -> ByteArray(4096).let { b -> b.copyOf(s.read(b).coerceAtLeast(0)) } } }
            .getOrNull() ?: return FileKind.Binary
        if (head.isEmpty()) return FileKind.Text
        fun starts(vararg bytes: Int) = head.size >= bytes.size && bytes.indices.all { head[it] == bytes[it].toByte() }
        return when {
            starts(0x89, 0x50, 0x4E, 0x47) || starts(0xFF, 0xD8, 0xFF) || starts(0x47, 0x49, 0x46) -> FileKind.Image
            starts(0x25, 0x50, 0x44, 0x46) -> FileKind.Pdf
            starts(0x50, 0x4B, 0x03, 0x04) -> FileKind.Archive
            starts(0x1F, 0x8B) -> FileKind.Archive
            String(head.copyOf(minOf(16, head.size)), Charsets.ISO_8859_1).startsWith("SQLite format 3") -> FileKind.Database
            starts(0x23, 0x21) -> FileKind.Code                       // #! a script
            isText(head) -> FileKind.Text
            else -> FileKind.Binary
        }
    }

    /** No NUL bytes and mostly printable: text, in UTF-8 or close to it. */
    fun isText(bytes: ByteArray): Boolean {
        if (bytes.any { it == 0.toByte() }) return false
        val odd = bytes.count { val b = it.toInt() and 0xFF; b < 0x09 || (b in 0x0E..0x1F) || b == 0x7F }
        return odd <= bytes.size / 50
    }

    /** "/root/app" and "index.js" → "/root/app/index.js". */
    fun join(dir: String, name: String) = if (dir == "/") "/$name" else "$dir/$name"

    fun parentOf(path: String): String = path.substringBeforeLast('/', "").ifEmpty { "/" }

    fun sizeText(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        else -> String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
    }

    /** A name for a new file or folder: no slashes, not "." or "..". */
    fun isValidName(name: String) = name.isNotBlank() && '/' !in name && name != "." && name != ".." && '\u0000' !in name
}
