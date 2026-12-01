package com.timeless.triviaquiz.service

import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.extension
import kotlin.io.path.name

/**
 * Where theme files are kept: a folder on this computer ([FolderThemeStore]) or a database
 * ([DatabaseThemeStore], for hosting where the disk is wiped). It holds the files' text only;
 * [ThemeLoader] does all the parsing, validation and formatting, and serialises calls.
 *
 * Names are file names such as `outer-banks.json`. A name may come from a client, so stores only
 * ever match it against their own listing or check it with [isSafeThemeName] before writing.
 */
interface ThemeStore {

    /** Shown on the host page, e.g. "the themes folder" or "the database". */
    val description: String

    /** False when the themes will be lost on a restart, such as an in-memory database. */
    val durable: Boolean

    /** The active themes' file names, sorted. Throws [IOException] if they can't be listed. */
    fun list(): List<String>

    /** One active theme's text. Throws [IOException] if it can't be read or doesn't exist. */
    fun read(name: String): String

    fun exists(name: String): Boolean

    /** Creates or replaces an active theme, all or nothing. [name] must pass [isSafeThemeName]. */
    fun write(name: String, content: String)

    /** Sets an active theme aside, never deleting it or an earlier one. False if there's no such theme. */
    fun remove(name: String): Boolean

    /** Themes set aside by [remove], as (name, text), for the download. */
    fun removed(): List<Pair<String, String>>

    /** Drops anything cached, so changes made elsewhere show at once. */
    fun refresh() {}
}

/** A plain file name ending in .json: no folders, no "..", nothing a shell or zip would treat specially. */
fun isSafeThemeName(name: String): Boolean =
    name.length <= 120 && SAFE_NAME.matches(name) && !name.startsWith(".")

private val SAFE_NAME = Regex("[A-Za-z0-9][A-Za-z0-9 ._()-]*\\.json", RegexOption.IGNORE_CASE)

/** Themes as `*.json` files in a folder, with removed ones moved into its `removed/` subfolder. */
class FolderThemeStore(folder: Path) : ThemeStore {

    private val logger = LoggerFactory.getLogger(javaClass)

    val folder: Path = folder.toAbsolutePath()

    override val description: String get() = "the ${folder.name} folder"

    override val durable: Boolean get() = true

    override fun list(): List<String> {
        if (!Files.exists(folder)) return emptyList()
        return Files.list(folder).use { paths ->
            paths.filter { it.extension.equals("json", ignoreCase = true) && Files.isRegularFile(it) }
                .map { it.name }
                .sorted()
                .toList()
        }
    }

    override fun read(name: String): String = Files.readString(file(name) ?: throw NoSuchFileException(name))

    override fun exists(name: String): Boolean = file(name)?.let { Files.exists(it) } ?: false

    override fun write(name: String, content: String) {
        // A hand-named file already in the folder may be rewritten (used flags) under its own name.
        require(isSafeThemeName(name) || (file(name) != null && exists(name))) { "Not a theme file name" }
        Files.createDirectories(folder)
        replaceFile(folder.resolve(name), content)
    }

    override fun remove(name: String): Boolean {
        return try {
            // Matched against the listing, so a name like "../x.json" can't reach outside the folder.
            val file = list().firstOrNull { it == name }?.let { folder.resolve(it) } ?: return false
            val removedFolder = Files.createDirectories(folder.resolve(REMOVED_FOLDER))
            var target = removedFolder.resolve(file.name)
            var copy = 1
            // Never overwrite a theme of the same name that was removed earlier.
            while (Files.exists(target)) target = removedFolder.resolve("${++copy}-${file.name}")
            Files.move(file, target)
            true
        } catch (e: IOException) {
            logger.warn("Couldn't remove theme {} ({})", name, e.javaClass.simpleName)
            false
        }
    }

    override fun removed(): List<Pair<String, String>> {
        val removedFolder = folder.resolve(REMOVED_FOLDER)
        if (!Files.isDirectory(removedFolder)) return emptyList()
        return Files.list(removedFolder).use { paths ->
            paths.filter { it.extension.equals("json", ignoreCase = true) && Files.isRegularFile(it) }
                .sorted()
                .toList()
        }.map { it.name to Files.readString(it) }
    }

    /**
     * Only names a listing could have produced: a file directly in the folder, never a path into
     * another one. Looser than [isSafeThemeName], so hand-named files already there still load.
     */
    private fun file(name: String): Path? =
        runCatching { folder.resolve(name).normalize() }.getOrNull()
            ?.takeIf { it.parent == folder && it.name == name }

    /** Writes beside [file] and renames over it, so a crash can't leave half a theme. */
    private fun replaceFile(file: Path, content: String) {
        val temp = Files.createTempFile(folder, ".theme-", ".tmp")
        try {
            Files.writeString(temp, content)
            var attempt = 1
            while (true) {
                try {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                    return
                } catch (e: IOException) {
                    // On Windows an editor or virus scanner can hold the file open for a moment.
                    if (attempt++ == MOVE_ATTEMPTS) throw e
                    Thread.sleep(MOVE_RETRY_MILLIS)
                }
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private companion object {
        const val REMOVED_FOLDER = "removed"
        const val MOVE_ATTEMPTS = 5
        const val MOVE_RETRY_MILLIS = 100L
    }
}
