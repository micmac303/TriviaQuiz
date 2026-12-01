package com.timeless.triviaquiz.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import java.time.Instant

@Entity
class User(
    var login: String,
    var firstname: String,
    var lastname: String,
    var description: String? = null,
    @Id @GeneratedValue var id: Long? = null)

/**
 * One theme file kept in the database, for hosting where the disk doesn't last. [content] is the
 * file's JSON exactly as it would be on disk. A removed theme keeps its row with [removed] set, so
 * several removed themes may share a name; at most one active row has each name.
 */
@Entity
@Table(name = "theme_file", indexes = [Index(name = "theme_file_name", columnList = "name")])
class ThemeFile(
    @Column(nullable = false, length = 200)
    var name: String,
    // Not @Lob: on Postgres that becomes a large-object id rather than text.
    @Column(nullable = false, length = ThemeFile.MAX_CONTENT_LENGTH)
    var content: String,
    @Column(nullable = false)
    var removed: Boolean = false,
    @Column(nullable = false)
    var updatedAt: Instant = Instant.now(),
    @Id @GeneratedValue var id: Long? = null
) {
    companion object {
        const val MAX_CONTENT_LENGTH = 1_000_000
    }
}
