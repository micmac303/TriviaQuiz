package com.timeless.triviaquiz.service.maker

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.timeless.triviaquiz.service.ThemeLoader
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Making a theme, with fake models and search (no network, no keys). */
class ThemeMakerTest {

    private val mapper = ObjectMapper()

    private val page = WebPage("https://example.org/b99", "Brooklyn Nine-Nine", "Facts about the show. ".repeat(40))

    /** Writes [count] questions per difficulty; question ids say which ones the checker should fail. */
    private class Writer(private val count: Int = 12, private val meaning: String = "The TV comedy") : LanguageModel {
        val prompts = mutableListOf<String>()
        override val label = "Fake writer"
        override suspend fun json(instructions: String, prompt: String, schema: Map<String, Any>?): JsonNode {
            prompts += prompt
            val mapper = ObjectMapper()
            if (instructions == ThemeMaker.PLAN_INSTRUCTIONS) {
                return mapper.readTree("""{"meaning": "$meaning", "queries": ["b99 cast", "b99 trivia", "b99 cast"]}""")
            }
            val questions = listOf("easy", "medium", "hard").flatMap { difficulty ->
                (1..count).map { n ->
                    mapOf(
                        "difficulty" to difficulty,
                        "question" to "$difficulty $n?",
                        "correct_answer" to "Right $difficulty $n",
                        "incorrect_answers" to listOf("Wrong A", "Wrong B", "Wrong C"),
                        "explanation" to "Because.",
                        "source" to 1
                    )
                }
            } + mapOf( // Breaks the rules: only two wrong answers.
                "difficulty" to "easy", "question" to "broken?", "correct_answer" to "x",
                "incorrect_answers" to listOf("y", "z"), "explanation" to "-", "source" to 1
            )
            return mapper.valueToTree(mapOf("theme" to "Nine-Nine!", "questions" to questions))
        }
    }

    /**
     * Answers blind from the options it's shown, like a real checker: right unless the question is
     * one of [wrong], where it picks a wrong option. Records what it was shown.
     */
    private class Checker(private val wrong: Set<String> = emptySet(), private val fail: Boolean = false) : LanguageModel {
        val prompts = mutableListOf<String>()
        override val label = "Fake checker"
        override suspend fun json(instructions: String, prompt: String, schema: Map<String, Any>?): JsonNode {
            if (fail) throw ModelException("Fake checker is down.")
            prompts += prompt
            val results = Regex("id (\\d+) \\(source \\d+\\): (.+)\\n((?:[A-D]\\) .+\\n){4})").findAll(prompt).map { match ->
                val id = match.groupValues[1].toInt()
                val question = match.groupValues[2]
                val options = match.groupValues[3].trim().lines()
                val pick = options.first { (it.contains("Right")) != (question in wrong) }.take(1)
                mapOf("id" to id, "answer" to pick, "one_right" to true, "sure" to true)
            }.toList()
            return ObjectMapper().valueToTree(mapOf("results" to results))
        }
    }

    private class Search(private val pages: List<WebPage>) : WebSearch {
        val queries = mutableListOf<String>()
        override val label = "Fake search"
        override suspend fun search(query: String, maxResults: Int): List<WebPage> = pages.also { queries += query }
        override suspend fun extract(urls: List<String>): List<WebPage> = emptyList()
    }

    private fun maker(dir: Path, writer: LanguageModel = Writer(), checker: LanguageModel = Checker(), search: WebSearch = Search(listOf(page))) =
        ThemeMaker(writer, checker, search, wikipedia = null, themeLoader = ThemeLoader(dir.toString()), random = Random(1))

    @Test
    fun `a theme is made from the searched pages and saved, keeping ten of each`(@TempDir dir: Path) {
        val search = Search(listOf(page))
        val result = runBlocking { maker(dir, search = search).make("Brooklyn Nine-Nine") }

        val made = assertIs<MakeResult.Made>(result)
        assertEquals("brooklyn-nine-nine.json", made.file)
        assertEquals(mapOf("easy" to 10, "medium" to 10, "hard" to 10), made.kept)
        assertEquals(listOf("b99 cast", "b99 trivia"), search.queries, "the writer's plan drives the searches, without repeats")

        val saved = mapper.readTree(dir.resolve("brooklyn-nine-nine.json").readText())
        assertEquals("Nine-Nine!", saved.path("theme").asText())
        assertEquals(30, saved.path("questions").size())
        assertFalse(saved.path("questions").any { it.has("source") }, "the source number isn't part of the theme format")
        assertEquals(1, ThemeLoader(dir.toString()).load().themes.size, "it loads as a valid theme")
    }

    @Test
    fun `the checker never sees which answer is right`(@TempDir dir: Path) {
        val checker = Checker()
        runBlocking { maker(dir, checker = checker).make("Brooklyn Nine-Nine") }

        val shown = checker.prompts.joinToString("\n")
        assertFalse("correct" in shown.lowercase(), "no hint of the intended answer")
        assertTrue("Facts about the show" in shown, "it gets the sources")
        // Options are shuffled, so the right one isn't always in the same place.
        val rightLetters = Regex("([A-D])\\) Right").findAll(shown).map { it.groupValues[1] }.toSet()
        assertTrue(rightLetters.size > 1, rightLetters.toString())
    }

    @Test
    fun `questions the checker answers differently are dropped`(@TempDir dir: Path) {
        val wrong = (1..12).map { "hard $it?" }.take(5).toSet()
        val result = runBlocking { maker(dir, checker = Checker(wrong)).make("Brooklyn Nine-Nine") }

        val made = assertIs<MakeResult.Made>(result)
        assertEquals(7, made.kept["hard"])
        assertEquals(5, made.dropped)
        val saved = dir.resolve("brooklyn-nine-nine.json").readText()
        assertFalse(wrong.any { it in saved })
    }

    @Test
    fun `too few passing the check fails, saving nothing`(@TempDir dir: Path) {
        val wrong = (1..12).map { "easy $it?" }.toSet()
        val result = runBlocking { maker(dir, checker = Checker(wrong)).make("Brooklyn Nine-Nine") }

        val failed = assertIs<MakeResult.Failed>(result)
        assertTrue("0 easy" in failed.reason, failed.reason)
        assertEquals(emptyList(), ThemeLoader(dir.toString()).load().themes)
    }

    @Test
    fun `a checker that can't be reached keeps nothing and says so`(@TempDir dir: Path) {
        val result = runBlocking { maker(dir, checker = Checker(fail = true)).make("Brooklyn Nine-Nine") }

        assertTrue("fact-checker" in assertIs<MakeResult.Failed>(result).reason)
        assertEquals(emptyList(), ThemeLoader(dir.toString()).load().themes)
    }

    @Test
    fun `nothing found fails with advice`(@TempDir dir: Path) {
        val result = runBlocking { maker(dir, search = Search(emptyList())).make("Xyzzy") }

        assertTrue("Couldn't find anything" in assertIs<MakeResult.Failed>(result).reason)
    }

    @Test
    fun `a name that's taken gets a number`(@TempDir dir: Path) {
        runBlocking { maker(dir).make("Brooklyn Nine-Nine") }
        val second = runBlocking { maker(dir).make("Brooklyn Nine-Nine") }

        assertEquals("brooklyn-nine-nine-2.json", assertIs<MakeResult.Made>(second).file)
    }

    @Test
    fun `big sources are split across several check calls`(@TempDir dir: Path) {
        val pages = (1..4).map { WebPage("https://example.org/$it", "Page $it", "Fact $it. ".repeat(1000)) }
        val checker = Checker()
        val maker = ThemeMaker(Writer(), checker, Search(pages), null, ThemeLoader(dir.toString()), checkBudgetChars = 12_000, random = Random(1))

        runBlocking { maker.make("Brooklyn Nine-Nine") }

        assertTrue(checker.prompts.size > 1)
        assertTrue(checker.prompts.all { it.length < 40_000 }, checker.prompts.map { it.length }.toString())
    }

    @Test
    fun `an empty topic is refused`(@TempDir dir: Path) {
        assertIs<MakeResult.Failed>(runBlocking { maker(dir).make("   ") })
    }
}
