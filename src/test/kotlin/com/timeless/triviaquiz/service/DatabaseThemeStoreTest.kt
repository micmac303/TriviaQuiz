package com.timeless.triviaquiz.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.timeless.triviaquiz.entity.ThemeFile
import com.timeless.triviaquiz.repository.ThemeFileRepository
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Themes kept in the database (H2 here, Postgres when hosted), through [ThemeLoader]. */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED) // Each save commits, as it does in the app.
class DatabaseThemeStoreTest @Autowired constructor(private val repository: ThemeFileRepository) {

    private val difficulties = listOf("easy", "easy", "medium", "medium", "hard", "hard")

    private fun themeJson(name: String = "Space") = ObjectMapper().writeValueAsString(
        mapOf(
            "theme" to name,
            "questions" to difficulties.mapIndexed { index, difficulty ->
                mapOf(
                    "difficulty" to difficulty,
                    "question" to "Question $index",
                    "correct_answer" to "Right $index",
                    "incorrect_answers" to listOf("Wrong A", "Wrong B", "Wrong C"),
                    "explanation" to "Because $index."
                )
            }
        )
    )

    private class MovableClock(var now: Instant = Instant.parse("2026-12-01T00:00:00Z")) : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?) = this
        override fun instant() = now
    }

    @BeforeEach
    fun empty() = repository.deleteAll()

    private fun loader(clock: Clock = Clock.systemUTC()) =
        ThemeLoader(DatabaseThemeStore(repository, durable = true, checkEvery = Duration.ofSeconds(10), clock = clock))

    @Test
    fun `a saved theme loads, and used and flags are saved back`() {
        val loader = loader()
        assertNull(loader.save("space.json", themeJson()))

        assertTrue(loader.markUsed("space.json", "Question 2"))
        assertTrue(loader.flag("space.json"))

        val theme = ThemeLoader(DatabaseThemeStore(repository, durable = true)).load().themes.single()
        assertEquals("Space", theme.name)
        assertEquals(listOf("Question 2"), theme.questions.filter { it.used }.map { it.question })
        assertEquals(1, theme.flags)

        assertTrue(loader.resetUsed())
        assertEquals(0, loader.load().themes.single().usedCount)
    }

    @Test
    fun `saving the same name replaces it`() {
        val loader = loader()
        loader.save("space.json", themeJson("Space"))
        loader.save("space.json", themeJson("Outer Space"))

        assertEquals(listOf("Outer Space"), loader.load().themes.map { it.name })
        assertEquals(1, repository.count())
    }

    @Test
    fun `an invalid or badly named upload is refused and nothing is saved`() {
        val loader = loader()

        assertNotNull(loader.save("space.json", "{ \"theme\": \"Space\" }"))
        assertNotNull(loader.save("../space.json", themeJson()))
        assertNotNull(loader.save("space.txt", themeJson()))
        assertEquals(0, repository.count())
    }

    @Test
    fun `removing keeps the row, and removed copies all come out in the export`() {
        val loader = loader()
        repeat(2) {
            loader.save("space.json", themeJson())
            assertTrue(loader.remove("space.json"))
        }
        loader.save("moon.json", themeJson("Moon"))

        assertEquals(listOf("Moon"), loader.load().themes.map { it.name })
        assertFalse(loader.remove("space.json"))
        assertEquals(
            listOf("moon.json", "removed/space.json", "removed/2-space.json"),
            loader.export().map { it.first }
        )
        assertTrue(loader.markUsed("space.json", "Question 0"), "a theme removed mid-question isn't an error")
    }

    @Test
    fun `a change made by another copy of the app shows after the check interval`() {
        val clock = MovableClock()
        val loader = loader(clock)
        assertEquals(emptyList(), loader.load().themes)

        repository.save(ThemeFile("moon.json", themeJson("Moon"), updatedAt = clock.now))
        assertEquals(emptyList(), loader.load().themes, "cached until the next check")

        clock.now = clock.now.plusSeconds(11)
        assertEquals(listOf("Moon"), loader.load().themes.map { it.name })
    }

    @Test
    fun `refresh shows another copy's change at once`() {
        val loader = loader(MovableClock())
        loader.load()
        repository.save(ThemeFile("moon.json", themeJson("Moon")))

        loader.refresh()

        assertEquals(listOf("Moon"), loader.load().themes.map { it.name })
    }

    @Test
    fun `a generated theme gets a free name`() {
        val loader = loader()
        loader.save("space.json", themeJson())
        val root = ObjectMapper().readTree(themeJson("Space again")) as com.fasterxml.jackson.databind.node.ObjectNode

        assertEquals("space-2.json", loader.saveNew("space", root).getOrThrow())
        assertEquals(listOf("Space", "Space again"), loader.load().themes.map { it.name })
    }
}
