package com.owlex.ai.linux

import java.io.EOFException
import java.io.InputStream

/**
 * Reads a tar archive (ustar, with GNU long names and pax headers): enough to unpack a
 * Linux root file system. Plain Kotlin, so it can be tested off the phone.
 */
class TarReader(private val input: InputStream) {

    enum class Type { File, Directory, Symlink, HardLink, Other }

    class Entry(
        val path: String,
        val type: Type,
        val mode: Int,
        val size: Long,
        val linkTarget: String
    )

    /**
     * Calls [onEntry] for every entry, in order. For a [Type.File] the stream it gets holds
     * exactly that file's bytes; reading it is optional.
     */
    fun forEach(onEntry: (Entry, InputStream) -> Unit) {
        val header = ByteArray(BLOCK)
        var longName: String? = null
        var longLink: String? = null
        var pax = emptyMap<String, String>()
        while (true) {
            if (!readBlock(header)) return
            if (header.all { it == 0.toByte() }) return // end of archive

            val size = octal(header, 124, 12)
            val flag = header[156].toInt().toChar()
            when (flag) {
                'L' -> { longName = readText(size); continue }
                'K' -> { longLink = readText(size); continue }
                'x' -> { pax = parsePax(readText(size)); continue }
                'g' -> { skip(padded(size)); continue }
            }

            val prefix = text(header, 345, 155)
            val name = text(header, 0, 100)
            val path = pax["path"] ?: longName ?: if (prefix.isNotEmpty()) "$prefix/$name" else name
            val link = pax["linkpath"] ?: longLink ?: text(header, 157, 100)
            val type = when (flag) {
                '0', '\u0000', '7' -> Type.File
                '5' -> Type.Directory
                '2' -> Type.Symlink
                '1' -> Type.HardLink
                else -> Type.Other
            }
            val entry = Entry(
                path = path.removePrefix("./").trimEnd('/').let { if (it == ".") "" else it },
                type = type,
                mode = octal(header, 100, 8).toInt(),
                size = if (type == Type.File) size else 0L,
                linkTarget = link
            )
            longName = null
            longLink = null
            pax = emptyMap()

            val body = Bounded(input, entry.size)
            if (entry.path.isNotEmpty()) onEntry(entry, body)
            body.drain()
            // Data of non-file entries (rare) and the padding up to the next block.
            val dataSize = if (type == Type.File) size else if (flag == '5' || flag == '2' || flag == '1') 0L else size
            skip(padded(dataSize) - entry.size)
        }
    }

    private fun readBlock(block: ByteArray): Boolean {
        var read = 0
        while (read < block.size) {
            val n = input.read(block, read, block.size - read)
            if (n < 0) {
                if (read == 0) return false
                throw EOFException("Archive ends inside a header")
            }
            read += n
        }
        return true
    }

    private fun readText(size: Long): String {
        val bytes = ByteArray(size.toInt())
        var read = 0
        while (read < bytes.size) {
            val n = input.read(bytes, read, bytes.size - read)
            if (n < 0) throw EOFException()
            read += n
        }
        skip(padded(size) - size)
        return String(bytes, Charsets.UTF_8).trimEnd('\u0000')
    }

    private fun skip(count: Long) {
        var left = count
        val buffer = ByteArray(BLOCK)
        while (left > 0) {
            val n = input.read(buffer, 0, minOf(left, BLOCK.toLong()).toInt())
            if (n < 0) throw EOFException()
            left -= n
        }
    }

    /** Only reads up to [limit] bytes of the archive: one file's content. */
    private class Bounded(private val source: InputStream, private val limit: Long) : InputStream() {
        private var position = 0L

        override fun read(): Int {
            if (position >= limit) return -1
            val b = source.read()
            if (b >= 0) position++ else throw EOFException()
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (position >= limit) return -1
            val n = source.read(b, off, minOf(len.toLong(), limit - position).toInt())
            if (n < 0) throw EOFException()
            position += n
            return n
        }

        fun drain() {
            val buffer = ByteArray(8192)
            while (read(buffer, 0, buffer.size) >= 0) Unit
        }

        override fun close() = Unit
    }

    companion object {
        private const val BLOCK = 512

        private fun padded(size: Long) = (size + BLOCK - 1) / BLOCK * BLOCK

        private fun text(block: ByteArray, offset: Int, length: Int): String {
            var end = offset
            while (end < offset + length && block[end] != 0.toByte()) end++
            return String(block, offset, end - offset, Charsets.UTF_8)
        }

        private fun octal(block: ByteArray, offset: Int, length: Int): Long {
            // Large sizes use base-256: the first byte has its top bit set.
            if (block[offset].toInt() and 0x80 != 0) {
                var value = 0L
                for (i in offset + 1 until offset + length) value = (value shl 8) or (block[i].toLong() and 0xFF)
                return value
            }
            val digits = text(block, offset, length).trim()
            return if (digits.isEmpty()) 0L else digits.toLong(8)
        }

        /** "LEN key=value\n" records. */
        internal fun parsePax(text: String): Map<String, String> {
            val result = mutableMapOf<String, String>()
            val bytes = text.toByteArray(Charsets.UTF_8)
            var i = 0
            while (i < bytes.size) {
                var space = i
                while (space < bytes.size && bytes[space] != ' '.code.toByte()) space++
                val length = String(bytes, i, space - i).toIntOrNull() ?: break
                if (length <= 0 || i + length > bytes.size) break
                val record = String(bytes, space + 1, i + length - space - 2, Charsets.UTF_8)
                val eq = record.indexOf('=')
                if (eq > 0) result[record.substring(0, eq)] = record.substring(eq + 1)
                i += length
            }
            return result
        }
    }
}
