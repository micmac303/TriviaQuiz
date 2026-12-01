package com.timeless.triviaquiz.repository

import com.timeless.triviaquiz.entity.ThemeFile
import com.timeless.triviaquiz.entity.User
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.CrudRepository
import java.time.Instant

interface UserRepository : CrudRepository<User, Long> {
    fun findByLogin(login: String): User?
}

interface ThemeFileRepository : CrudRepository<ThemeFile, Long> {
    fun findByRemoved(removed: Boolean): List<ThemeFile>

    /** The newest change to any row, to spot changes without fetching the themes. */
    @Query("select max(t.updatedAt) from ThemeFile t")
    fun latestUpdate(): Instant?
}
