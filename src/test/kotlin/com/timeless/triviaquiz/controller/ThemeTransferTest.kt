package com.timeless.triviaquiz.controller

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Reading uploaded theme files and zips (no Spring). */
class ThemeTransferTest {

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun `a json file is read as it is, without a byte order mark`() {
        val upload = readUpload("C:\\Users\\me\\space.json", "\uFEFF{}".toByteArray())

        assertEquals(listOf("space.json" to "{}"), upload.files)
        assertEquals(emptyList(), upload.skipped)
    }

    @Test
    fun `zip entries are known by base name, and removed, Mac and other files are left out`() {
        val upload = readUpload(
            "themes.zip",
            zip(
                "space.json" to "1".toByteArray(),
                "../../etc/moon.json" to "2".toByteArray(),
                "themes/sun.json" to "3".toByteArray(),
                "removed/old.json" to "4".toByteArray(),
                "themes/removed/older.json" to "5".toByteArray(),
                "__MACOSX/._space.json" to "6".toByteArray(),
                "notes.txt" to "7".toByteArray()
            )
        )

        assertEquals(listOf("space.json" to "1", "moon.json" to "2", "sun.json" to "3"), upload.files)
    }

    @Test
    fun `an entry that unpacks too large is left out without reading it all`() {
        val upload = readUpload("big.zip", zip("big.json" to ByteArray(UploadLimits.MAX_FILE_BYTES + 1) { ' '.code.toByte() }))

        assertEquals(emptyList(), upload.files)
        assertEquals("big.json", upload.skipped.single().file)
    }

    @Test
    fun `text that isn't UTF-8, a broken zip and other file types are reported`() {
        assertEquals("Not UTF-8 text.", readUpload("a.json", byteArrayOf(0xC3.toByte(), 0x28)).skipped.single().reason)
        assertTrue(readUpload("a.zip", "not a zip".toByteArray()).files.isEmpty())
        assertEquals("Not a .json or .zip file.", readUpload("a.txt", "{}".toByteArray()).skipped.single().reason)
    }

    @Test
    fun `a download unzips to the same files`() {
        val files = listOf("space.json" to "{\"theme\": \"Space ²\"}", "removed/moon.json" to "{}")

        val entries = ZipInputStream(zipThemes(files).inputStream()).use { zip ->
            generateSequence { zip.nextEntry }.map { it.name to zip.readBytes().toString(Charsets.UTF_8) }.toList()
        }

        assertEquals(files, entries)
    }
}
