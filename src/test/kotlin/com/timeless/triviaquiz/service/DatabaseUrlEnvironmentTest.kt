package com.timeless.triviaquiz.service

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Turning a Neon-style connection string into Spring's datasource settings. */
class DatabaseUrlEnvironmentTest {

    @Test
    fun `a Neon connection string splits into url, user and password`() {
        val settings = DatabaseUrlEnvironment.datasourceSettings(
            "postgresql://quiz_owner:p%40ss:w0rd@ep-cool-name-123.eu-central-1.aws.neon.tech/neondb?sslmode=require&channel_binding=require"
        )

        assertEquals(
            mapOf(
                "spring.datasource.url" to "jdbc:postgresql://ep-cool-name-123.eu-central-1.aws.neon.tech/neondb?sslmode=require",
                "spring.datasource.username" to "quiz_owner",
                "spring.datasource.password" to "p@ss:w0rd"
            ),
            settings
        )
    }

    @Test
    fun `a port is kept`() {
        assertEquals(
            "jdbc:postgresql://localhost:5432/trivia",
            DatabaseUrlEnvironment.datasourceSettings("postgres://u:p@localhost:5432/trivia")!!["spring.datasource.url"]
        )
    }

    @Test
    fun `anything that isn't a postgres url is ignored`() {
        assertNull(DatabaseUrlEnvironment.datasourceSettings("jdbc:postgresql://localhost/trivia"))
        assertNull(DatabaseUrlEnvironment.datasourceSettings("mysql://u:p@localhost/trivia"))
        assertNull(DatabaseUrlEnvironment.datasourceSettings("not a url"))
    }
}
