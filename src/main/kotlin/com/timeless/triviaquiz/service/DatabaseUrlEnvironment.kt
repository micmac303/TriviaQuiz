package com.timeless.triviaquiz.service

import org.springframework.boot.SpringApplication
import org.springframework.boot.env.EnvironmentPostProcessor
import org.springframework.core.env.ConfigurableEnvironment
import org.springframework.core.env.MapPropertySource
import java.net.URI

/**
 * Lets one setting, `DATABASE_URL`, point the app at a Postgres database such as Neon. Neon shows
 * connection strings as `postgresql://user:password@host/db?sslmode=require`, which JDBC can't use
 * as they are, so this splits one into Spring's datasource settings. It also switches themes to the
 * database and lets Hibernate create the table. Anything set explicitly still wins.
 */
class DatabaseUrlEnvironment : EnvironmentPostProcessor {

    override fun postProcessEnvironment(environment: ConfigurableEnvironment, application: SpringApplication) {
        val url = environment.getProperty("DATABASE_URL")?.trim().orEmpty()
        if (url.isEmpty()) return
        val settings = datasourceSettings(url) ?: return
        val defaults = mapOf(
            "trivia.theme-store" to "database",
            "spring.jpa.hibernate.ddl-auto" to "update"
        )
        val wanted = (settings + defaults).filterKeys { environment.getProperty(it).isNullOrEmpty() }
        // Last, so application.properties and command-line settings override it.
        environment.propertySources.addLast(MapPropertySource("databaseUrl", wanted))
    }

    companion object {
        /** Spring datasource settings for a `postgres://` or `postgresql://` URL, or null if it isn't one. */
        fun datasourceSettings(url: String): Map<String, String>? {
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            if (uri.scheme !in setOf("postgres", "postgresql") || uri.host.isNullOrEmpty()) return null

            val port = if (uri.port > 0) ":${uri.port}" else ""
            // pgjdbc spells channel binding differently, and Neon works without it.
            val query = uri.rawQuery?.split('&')
                ?.filter { it.isNotEmpty() && !it.startsWith("channel_binding=") }
                ?.joinToString("&")
                ?.takeIf { it.isNotEmpty() }
            // userInfo is already percent-decoded; only the first colon separates the two.
            val (user, password) = (uri.userInfo ?: "").split(':', limit = 2).let {
                it.getOrElse(0) { "" } to it.getOrElse(1) { "" }
            }
            return buildMap {
                put("spring.datasource.url", "jdbc:postgresql://${uri.host}$port${uri.rawPath}" + (query?.let { "?$it" } ?: ""))
                if (user.isNotEmpty()) put("spring.datasource.username", user)
                if (password.isNotEmpty()) put("spring.datasource.password", password)
            }
        }
    }
}
