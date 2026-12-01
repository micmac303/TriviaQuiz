package com.timeless.triviaquiz.service

import com.timeless.triviaquiz.entity.ThemeFile
import com.timeless.triviaquiz.repository.ThemeFileRepository
import java.io.IOException
import java.nio.file.NoSuchFileException
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Themes as rows of `theme_file`, for hosting where the disk is wiped (Render's free tier). The
 * picker's phone loads the themes every second, so the active ones are kept in memory and writes go
 * through to the database.
 *
 * Another copy of the app (the laptop pointed at the same database) may change the rows too, so
 * every [checkEvery] a cheap count-and-latest query decides whether to reload. [refresh] reloads at
 * once.
 *
 * Calls are serialised by [ThemeLoader]; the lock here only guards the cache itself.
 */
class DatabaseThemeStore(
    private val repository: ThemeFileRepository,
    override val durable: Boolean,
    private val checkEvery: Duration = Duration.ofSeconds(10),
    private val clock: Clock = Clock.systemUTC()
) : ThemeStore {

    private val lock = Any()

    /** A row's values, copied out so the cache never holds an entity a persistence context could change. */
    private data class Cached(val id: Long?, val content: String)

    /** Active themes by name, or null until first loaded. */
    private var cache: Map<String, Cached>? = null
    private var stamp: Pair<Long, Instant?>? = null
    private var checkedAt: Instant = Instant.MIN

    override val description: String get() = if (durable) "the database" else "a temporary in-memory database"

    override fun list(): List<String> = active().keys.sorted()

    override fun read(name: String): String = active()[name]?.content ?: throw NoSuchFileException(name)

    override fun exists(name: String): Boolean = name in active()

    override fun write(name: String, content: String) {
        require(isSafeThemeName(name)) { "Not a theme file name" }
        if (content.length > ThemeFile.MAX_CONTENT_LENGTH) throw IOException("Theme too large")
        synchronized(lock) {
            // A new object rather than changing the cached one, so a failed save leaves the cache right.
            val existing = active()[name]
            save(ThemeFile(name = name, content = content, updatedAt = clock.instant(), id = existing?.id))
        }
    }

    override fun remove(name: String): Boolean = synchronized(lock) {
        val row = active()[name] ?: return false
        try {
            save(ThemeFile(name, row.content, removed = true, updatedAt = clock.instant(), id = row.id))
            true
        } catch (e: IOException) {
            false
        }
    }

    private fun save(row: ThemeFile) {
        guarded { repository.save(row) }
        reload()
    }

    override fun removed(): List<Pair<String, String>> =
        guarded { repository.findByRemoved(true) }
            .sortedWith(compareBy({ it.name }, { it.updatedAt }))
            .map { it.name to it.content }

    override fun refresh() {
        synchronized(lock) { reload() }
    }

    private fun active(): Map<String, Cached> = synchronized(lock) {
        val now = clock.instant()
        if (cache == null) {
            reload()
        } else if (Duration.between(checkedAt, now) >= checkEvery) {
            checkedAt = now
            if (currentStamp() != stamp) reload()
        }
        cache!!
    }

    private fun reload() {
        val rows = guarded { repository.findAll().toList() }
        cache = rows.filter { !it.removed }.associate { it.name to Cached(it.id, it.content) }
        stamp = stampOf(rows)
        checkedAt = clock.instant()
    }

    /** Changes whenever a row is added, changed or deleted, without fetching any content. */
    private fun currentStamp(): Pair<Long, Instant?> = guarded { repository.count() to repository.latestUpdate() }

    private fun stampOf(rows: List<ThemeFile>): Pair<Long, Instant?> =
        rows.size.toLong() to rows.maxOfOrNull { it.updatedAt }

    /** Database failures surface as [IOException], as the folder store's do. */
    private fun <T> guarded(block: () -> T): T =
        try {
            block()
        } catch (e: org.springframework.dao.DataAccessException) {
            throw IOException("Database error (${e.javaClass.simpleName})", e)
        }
}
