package com.owlex.ai.linux

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TarReaderTest {

    /** Packs a small tree with the system's tar, as the Alpine archive is made. */
    private fun archive(format: String): ByteArray {
        val dir = Files.createTempDirectory("tar").toFile()
        val root = File(dir, "root").apply { mkdirs() }
        File(root, "bin").mkdirs()
        File(root, "bin/busybox").writeText("#!binary")
        File(root, "bin/busybox").setExecutable(true)
        Files.createSymbolicLink(File(root, "bin/sh").toPath(), File("/bin/busybox").toPath())
        val longDir = "a".repeat(60) + "/" + "b".repeat(60)
        File(root, longDir).mkdirs()
        File(root, "$longDir/long-file.txt").writeText("hello")
        File(root, "etc").mkdirs()
        File(root, "etc/empty").writeText("")

        val out = File(dir, "out.tar")
        val tar = runCatching {
            ProcessBuilder("tar", "--format=$format", "-cf", out.path, "-C", root.path, ".")
                .redirectErrorStream(true).start().waitFor()
        }.getOrDefault(-1)
        assumeTrue("system tar is available", tar == 0)
        return out.readBytes().also { dir.deleteRecursively() }
    }

    private fun read(bytes: ByteArray): Map<String, Pair<TarReader.Entry, String>> {
        val result = linkedMapOf<String, Pair<TarReader.Entry, String>>()
        TarReader(bytes.inputStream()).forEach { entry, body ->
            val text = if (entry.type == TarReader.Type.File) body.readBytes().decodeToString() else ""
            result[entry.path] = entry to text
        }
        return result
    }

    private fun check(format: String) {
        val entries = read(archive(format))
        val longPath = "a".repeat(60) + "/" + "b".repeat(60) + "/long-file.txt"

        assertEquals(TarReader.Type.File, entries.getValue("bin/busybox").first.type)
        assertEquals("#!binary", entries.getValue("bin/busybox").second)
        assertEquals(0b001_000_000, entries.getValue("bin/busybox").first.mode and 0b001_000_000)

        assertEquals(TarReader.Type.Symlink, entries.getValue("bin/sh").first.type)
        assertEquals("/bin/busybox", entries.getValue("bin/sh").first.linkTarget)

        assertEquals(TarReader.Type.Directory, entries.getValue("bin").first.type)
        assertEquals("hello", entries.getValue(longPath).second)
        assertEquals("", entries.getValue("etc/empty").second)
    }

    @Test
    fun readsGnuArchives() = check("gnu")

    @Test
    fun readsPaxArchives() = check("pax")

    @Test
    fun readsUstarArchives() = check("ustar")

    @Test
    fun parsesPaxRecords() {
        val records = "19 path=some/where\n" + "17 linkpath=/x/y\n"
        assertEquals(mapOf("path" to "some/where", "linkpath" to "/x/y"), TarReader.parsePax(records))
    }
}
