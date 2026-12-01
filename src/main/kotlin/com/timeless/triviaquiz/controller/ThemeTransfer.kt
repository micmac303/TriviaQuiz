package com.timeless.triviaquiz.controller

import com.timeless.triviaquiz.service.ThemeError
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Limits on an upload, so a zip can't unpack into something huge. */
internal object UploadLimits {
    const val MAX_FILES = 200
    const val MAX_FILE_BYTES = 1_000_000
    const val MAX_TOTAL_BYTES = 20_000_000
}

/** Theme files found in an upload, and the ones that couldn't be read. */
internal data class UploadedThemes(val files: List<Pair<String, String>>, val skipped: List<ThemeError>)

/**
 * The theme files in one uploaded file: itself if it's a `.json`, or the `.json` files in a `.zip`.
 * Zip entries are known by their base name only, so `../x.json` or `a/b/x.json` is just `x.json`;
 * those under `removed/` (as in a download) are left out, so an upload never brings back a removed
 * theme. Folders, other files and the Mac's `__MACOSX` copies are ignored.
 */
internal fun readUpload(fileName: String, bytes: ByteArray): UploadedThemes {
    val name = baseName(fileName)
    return when {
        name.endsWith(".json", ignoreCase = true) -> {
            if (bytes.size > UploadLimits.MAX_FILE_BYTES) {
                UploadedThemes(emptyList(), listOf(ThemeError(name, "Too large.")))
            } else {
                decode(name, bytes)
            }
        }
        name.endsWith(".zip", ignoreCase = true) -> readZip(name, bytes)
        else -> UploadedThemes(emptyList(), listOf(ThemeError(name, "Not a .json or .zip file.")))
    }
}

private fun readZip(zipName: String, bytes: ByteArray): UploadedThemes {
    val files = mutableListOf<Pair<String, String>>()
    val skipped = mutableListOf<ThemeError>()
    var total = 0L
    try {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val path = entry.name.replace('\\', '/')
                val name = baseName(path)
                val wanted = !entry.isDirectory && name.endsWith(".json", ignoreCase = true) &&
                    !path.startsWith("removed/") && "/removed/" !in "/$path" && !path.startsWith("__MACOSX/") && !name.startsWith("._")
                if (!wanted) continue
                if (files.size + skipped.size >= UploadLimits.MAX_FILES) {
                    skipped.add(ThemeError(zipName, "Has more than ${UploadLimits.MAX_FILES} theme files; the rest were left out."))
                    break
                }
                val content = readLimited(zip, UploadLimits.MAX_FILE_BYTES)
                if (content == null) {
                    skipped.add(ThemeError(name, "Too large."))
                    continue
                }
                total += content.size
                if (total > UploadLimits.MAX_TOTAL_BYTES) {
                    skipped.add(ThemeError(zipName, "Unpacks too large; the rest were left out."))
                    break
                }
                val decoded = decode(name, content)
                files += decoded.files
                skipped += decoded.skipped
            }
        }
    } catch (e: IOException) {
        skipped.add(ThemeError(zipName, "Not a readable zip file."))
    }
    return UploadedThemes(files, skipped)
}

/** The entry's bytes, or null if there are more than [limit]. Reads no further than that. */
private fun readLimited(zip: ZipInputStream, limit: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val read = zip.read(buffer)
        if (read < 0) return out.toByteArray()
        out.write(buffer, 0, read)
        if (out.size() > limit) return null
    }
}

private fun decode(name: String, bytes: ByteArray): UploadedThemes =
    try {
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = decoder.decode(ByteBuffer.wrap(bytes)).toString().removePrefix("﻿")
        UploadedThemes(listOf(name to text), emptyList())
    } catch (e: CharacterCodingException) {
        UploadedThemes(emptyList(), listOf(ThemeError(name, "Not UTF-8 text.")))
    }

private fun baseName(path: String): String = path.replace('\\', '/').substringAfterLast('/').trim()

/** [files] as (path in the zip, text) zipped up, for the download. */
internal fun zipThemes(files: List<Pair<String, String>>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        for ((path, text) in files) {
            zip.putNextEntry(ZipEntry(path))
            zip.write(text.toByteArray(StandardCharsets.UTF_8))
            zip.closeEntry()
        }
    }
    return out.toByteArray()
}
