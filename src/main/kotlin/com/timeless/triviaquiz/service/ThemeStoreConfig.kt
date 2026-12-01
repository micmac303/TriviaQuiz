package com.timeless.triviaquiz.service

import com.timeless.triviaquiz.repository.ThemeFileRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.nio.file.Path

/**
 * Picks where themes live: `trivia.theme-store=folder` (the default, `trivia.themes-dir`) or
 * `database` (the `theme_file` table, for hosting). Setting `DATABASE_URL` switches to the database
 * on its own (see [DatabaseUrlEnvironment]).
 */
@Configuration
class ThemeStoreConfig {

    @Bean
    fun themeStore(
        @Value("\${trivia.theme-store:folder}") kind: String,
        @Value("\${trivia.themes-dir:themes}") themesDir: String,
        @Value("\${spring.datasource.url:}") datasourceUrl: String,
        /** Render sets RENDER on its services, whose disk is wiped on every deploy and restart. */
        @Value("\${RENDER:}") onRender: String,
        repository: ThemeFileRepository
    ): ThemeStore = when (kind.trim().lowercase()) {
        "folder" -> FolderThemeStore(Path.of(themesDir), durable = onRender.isBlank())
        // An in-memory H2 database is fine for tests, but a host must be told it won't last.
        "database" -> DatabaseThemeStore(repository, durable = !datasourceUrl.startsWith("jdbc:h2:mem") && datasourceUrl.isNotBlank())
        else -> throw IllegalArgumentException("trivia.theme-store must be folder or database, not $kind")
    }

    @Bean
    fun themeLoader(store: ThemeStore): ThemeLoader = ThemeLoader(store)
}
