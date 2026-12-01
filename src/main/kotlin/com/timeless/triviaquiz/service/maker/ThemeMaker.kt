package com.timeless.triviaquiz.service.maker

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.timeless.triviaquiz.extension.toSlug
import com.timeless.triviaquiz.game.THEME_QUESTION_SPLIT
import com.timeless.triviaquiz.service.ThemeLoader
import kotlinx.coroutines.sync.Mutex
import org.slf4j.LoggerFactory
import kotlin.random.Random

/** What came of making a theme. Never includes the questions: the host plays too. */
sealed interface MakeResult {
    data class Made(
        val file: String,
        val name: String,
        /** Questions kept, per difficulty. */
        val kept: Map<String, Int>,
        /** Questions the fact-check dropped. */
        val dropped: Int,
        val sources: Int
    ) : MakeResult

    data class Failed(val reason: String) : MakeResult
}

/**
 * Makes a theme from a topic, in four steps, so the questions come from real pages rather than a
 * model's memory:
 *
 * 1. **Plan** ([writer]): about [QUERY_COUNT] web searches from different angles, and a line saying
 *    which meaning of the topic is meant.
 * 2. **Search** ([search], then [wikipedia]): the pages' text, plus any links the host pasted.
 * 3. **Write** ([writer]): about [WRITE_PER_DIFFICULTY] questions per difficulty, each naming the
 *    source it came from.
 * 4. **Check** ([checker], a separate model): blind. It sees only the sources, the question and
 *    the four options shuffled, never which one the writer marked right, and answers itself. A
 *    question is kept only if it picks the writer's answer, is sure, and finds exactly one right
 *    option.
 *
 * Then up to [KEEP_PER_DIFFICULTY] of each difficulty are saved as a new theme.
 */
class ThemeMaker(
    private val writer: LanguageModel,
    private val checker: LanguageModel,
    private val search: WebSearch,
    private val wikipedia: Wikipedia?,
    private val themeLoader: ThemeLoader,
    /** How many characters of sources one fact-check call may carry: small for Groq's free tier. */
    private val checkBudgetChars: Int = 24_000,
    private val random: Random = Random.Default
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val mapper = ObjectMapper()

    /** One theme at a time: free tiers allow only a few calls a minute. */
    val busy = Mutex()

    /** For the host page: who writes and who checks. */
    val description: String get() = "${writer.label} writes, ${checker.label} checks, ${search.label} searches"

    suspend fun make(topic: String, links: List<String> = emptyList()): MakeResult {
        val cleanTopic = topic.replace(Regex("\\s+"), " ").trim().take(MAX_TOPIC_LENGTH)
        if (cleanTopic.isEmpty()) return MakeResult.Failed("Type a theme to make.")
        return try {
            makeFrom(cleanTopic, links.map { it.trim() }.filter { it.startsWith("https://") || it.startsWith("http://") }.take(MAX_LINKS))
        } catch (e: ModelException) {
            logger.warn("Making a theme failed: {}", e.message)
            MakeResult.Failed(e.message ?: "The AI couldn't make the theme.")
        } catch (e: SearchException) {
            logger.warn("Making a theme failed: {}", e.message)
            MakeResult.Failed(e.message ?: "The search failed.")
        }
    }

    private suspend fun makeFrom(topic: String, links: List<String>): MakeResult {
        val plan = plan(topic)
        val sources = research(topic, plan, links)
        if (sources.isEmpty()) {
            return MakeResult.Failed("Couldn't find anything about \"$topic\". Check the spelling, or paste a link about it.")
        }

        val written = write(topic, plan.meaning, sources)
        if (written.questions.isEmpty()) return MakeResult.Failed("The AI didn't write any usable questions. Try again.")

        val (passed, checkerReached) = check(written.questions, sources)
        if (!checkerReached) {
            return MakeResult.Failed("The fact-checker (${checker.label}) couldn't be reached. Try again in a minute.")
        }

        val kept = THEME_QUESTION_SPLIT.keys.associateWith { difficulty ->
            passed.filter { it.difficulty == difficulty }.take(KEEP_PER_DIFFICULTY)
        }
        val short = THEME_QUESTION_SPLIT.filter { (difficulty, needed) -> kept.getValue(difficulty).size < needed }
        if (short.isNotEmpty()) {
            val counts = kept.entries.joinToString { "${it.value.size} ${it.key}" }
            return MakeResult.Failed(
                "Not enough questions passed the fact-check ($counts). Try again, or paste a link with more about it."
            )
        }

        val name = written.name.ifBlank { topic }
        val saved = themeLoader.saveNew(topic.toSlug(), themeJson(name, kept.values.flatten()))
        return saved.fold(
            onSuccess = { file ->
                logger.info("Made theme {} from {} sources: {} kept, {} dropped", file, sources.size, kept.values.sumOf { it.size }, written.questions.size - passed.size)
                MakeResult.Made(file, name, kept.mapValues { it.value.size }, written.questions.size - passed.size, sources.size)
            },
            onFailure = { MakeResult.Failed("The theme couldn't be saved: ${it.message}") }
        )
    }

    // ---- 1. Plan -------------------------------------------------------------------------------

    internal data class Plan(val meaning: String, val queries: List<String>)

    private suspend fun plan(topic: String): Plan {
        val answer = writer.json(PLAN_INSTRUCTIONS, "Topic: $topic", PLAN_SCHEMA)
        val meaning = answer.path("meaning").asText("").trim().take(300)
        val queries = answer.path("queries").map { it.asText("").trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .take(QUERY_COUNT)
        return Plan(meaning.ifEmpty { topic }, queries.ifEmpty { listOf(topic, "$topic trivia", "$topic facts") })
    }

    // ---- 2. Search -----------------------------------------------------------------------------

    private suspend fun research(topic: String, plan: Plan, links: List<String>): List<WebPage> {
        val pages = mutableListOf<WebPage>()
        var searchError: SearchException? = null

        if (links.isNotEmpty()) {
            try {
                pages += search.extract(links)
            } catch (e: SearchException) {
                logger.warn("Couldn't fetch the pasted links: {}", e.message)
            }
        }
        for (query in plan.queries) {
            try {
                pages += search.search(query, RESULTS_PER_QUERY)
            } catch (e: SearchException) {
                logger.warn("Search for a theme failed: {}", e.message)
                searchError = e
            }
        }
        wikipedia?.let {
            try {
                it.article(plan.meaning.takeIf { m -> m.length <= 80 } ?: topic)?.let { page -> pages += page }
            } catch (e: SearchException) {
                logger.warn("Wikipedia lookup failed: {}", e.message)
            }
        }

        val chosen = pages
            .map { it.copy(text = it.text.replace(Regex("\\s+"), " ").trim().take(MAX_SOURCE_CHARS)) }
            .filter { it.text.length >= MIN_SOURCE_CHARS }
            .distinctBy { it.url.substringBefore('#').trimEnd('/').lowercase() }
        val within = mutableListOf<WebPage>()
        var total = 0
        for (page in chosen) {
            if (within.size == MAX_SOURCES || total + page.text.length > MAX_TOTAL_SOURCE_CHARS) break
            within += page
            total += page.text.length
        }
        if (within.isEmpty() && searchError != null) throw searchError
        return within
    }

    // ---- 3. Write ------------------------------------------------------------------------------

    internal data class Draft(
        val difficulty: String,
        val question: String,
        val correct: String,
        val incorrect: List<String>,
        val explanation: String,
        /** Index into the sources. */
        val source: Int
    )

    private data class Written(val name: String, val questions: List<Draft>)

    private suspend fun write(topic: String, meaning: String, sources: List<WebPage>): Written {
        val prompt = buildString {
            append("Topic: ").append(topic).append('\n')
            append("Meaning: ").append(meaning).append("\n\n")
            append("Write $WRITE_PER_DIFFICULTY easy, $WRITE_PER_DIFFICULTY medium and $WRITE_PER_DIFFICULTY hard questions ")
            append("using only these sources.\n\n")
            append(sourcesBlock(sources.withIndex().toList()))
        }
        val answer = writer.json(WRITE_INSTRUCTIONS, prompt, WRITE_SCHEMA)
        val questions = answer.path("questions").mapNotNull { draft(it, sources.size) }
            .distinctBy { it.question.lowercase() }
        return Written(answer.path("theme").asText("").trim().take(80), questions)
    }

    /** A written question, or null if it breaks the rules that are easy to check without a model. */
    private fun draft(node: JsonNode, sourceCount: Int): Draft? {
        val difficulty = node.path("difficulty").asText("").trim().lowercase()
        val question = node.path("question").asText("").trim()
        val correct = node.path("correct_answer").asText("").trim()
        val incorrect = node.path("incorrect_answers").map { it.asText("").trim() }.filter { it.isNotEmpty() }
        val explanation = node.path("explanation").asText("").trim()
        val source = node.path("source").asInt(0) - 1 // The prompt numbers sources from 1.
        val distinct = (incorrect + correct).map { it.lowercase() }.toSet().size == incorrect.size + 1
        val ok = difficulty in THEME_QUESTION_SPLIT && question.isNotEmpty() && correct.isNotEmpty() &&
            incorrect.size == 3 && distinct && explanation.isNotEmpty() && source in 0 until sourceCount &&
            question.length <= 300 && (incorrect + correct).all { it.length <= 120 }
        return if (ok) Draft(difficulty, question, correct, incorrect, explanation, source) else null
    }

    // ---- 4. Check ------------------------------------------------------------------------------

    /**
     * The drafts that passed, in order, and whether any fact-check call worked at all, so a checker
     * that can't be reached isn't reported as every question being wrong.
     */
    private suspend fun check(drafts: List<Draft>, sources: List<WebPage>): Pair<List<Draft>, Boolean> {
        val passed = mutableSetOf<Draft>()
        var anySucceeded = false
        for (batch in checkBatches(drafts, sources)) {
            val sourceIndexes = batch.map { it.source }.distinct().sorted()
            val labelled = batch.mapIndexed { id, draft ->
                val options = (draft.incorrect + draft.correct).shuffled(random)
                Triple(id, draft, options)
            }
            val prompt = buildString {
                append(sourcesBlock(sourceIndexes.map { IndexedValue(it, sources[it]) }))
                append("\nQUESTIONS\n")
                for ((id, draft, options) in labelled) {
                    append("\nid ").append(id).append(" (source ").append(draft.source + 1).append("): ").append(draft.question).append('\n')
                    options.forEachIndexed { index, option -> append(LETTERS[index]).append(") ").append(option).append('\n') }
                }
            }
            val answer = try {
                checker.json(CHECK_INSTRUCTIONS, prompt, CHECK_SCHEMA).also { anySucceeded = true }
            } catch (e: ModelException) {
                logger.warn("A fact-check call failed: {}", e.message)
                continue // Unchecked questions are dropped, never kept.
            }
            val verdicts = answer.path("results").associateBy { it.path("id").asInt(-1) }
            for ((id, draft, options) in labelled) {
                val verdict = verdicts[id] ?: continue
                val letter = verdict.path("answer").asText("").trim().uppercase().take(1)
                val chosen = LETTERS.indexOf(letter).takeIf { it in options.indices }?.let { options[it] }
                if (chosen == draft.correct && verdict.path("one_right").asBoolean(false) && verdict.path("sure").asBoolean(false)) {
                    passed += draft
                }
            }
        }
        return drafts.filter { it in passed } to anySucceeded
    }

    /** Questions grouped so each call carries at most [checkBudgetChars] of sources (at least one source). */
    private fun checkBatches(drafts: List<Draft>, sources: List<WebPage>): List<List<Draft>> {
        val batches = mutableListOf<List<Draft>>()
        var current = mutableListOf<Draft>()
        var currentSources = mutableSetOf<Int>()
        for ((source, group) in drafts.groupBy { it.source }) {
            val size = sources[source].text.length
            val currentSize = currentSources.sumOf { sources[it].text.length }
            if (current.isNotEmpty() && (currentSize + size > checkBudgetChars || current.size + group.size > MAX_CHECK_BATCH)) {
                batches += current
                current = mutableListOf()
                currentSources = mutableSetOf()
            }
            current += group
            currentSources += source
        }
        if (current.isNotEmpty()) batches += current
        return batches.flatMap { it.chunked(MAX_CHECK_BATCH) }
    }

    private fun sourcesBlock(sources: List<IndexedValue<WebPage>>): String = buildString {
        append("SOURCES\n")
        for ((index, page) in sources) {
            append("\n[source ").append(index + 1).append("] ").append(page.title).append(" (").append(page.url).append(")\n")
            append(page.text).append('\n')
        }
    }

    private fun themeJson(name: String, questions: List<Draft>): ObjectNode {
        val root = mapper.createObjectNode()
        root.put("theme", name)
        val list = root.putArray("questions")
        for (draft in questions) {
            list.addObject().apply {
                put("difficulty", draft.difficulty)
                put("question", draft.question)
                put("correct_answer", draft.correct)
                putArray("incorrect_answers").apply { draft.incorrect.forEach { add(it) } }
                put("explanation", draft.explanation)
            }
        }
        return root
    }

    companion object {
        const val QUERY_COUNT = 6
        const val RESULTS_PER_QUERY = 3
        const val WRITE_PER_DIFFICULTY = 14
        const val KEEP_PER_DIFFICULTY = 10
        const val MAX_TOPIC_LENGTH = 100
        const val MAX_LINKS = 5
        const val MAX_SOURCES = 12
        const val MIN_SOURCE_CHARS = 300
        const val MAX_SOURCE_CHARS = 12_000
        const val MAX_TOTAL_SOURCE_CHARS = 100_000
        const val MAX_CHECK_BATCH = 15
        private const val LETTERS = "ABCD"

        private val STRING = mapOf("type" to "STRING")

        private val PLAN_SCHEMA: Map<String, Any> = mapOf(
            "type" to "OBJECT",
            "properties" to mapOf("meaning" to STRING, "queries" to mapOf("type" to "ARRAY", "items" to STRING)),
            "required" to listOf("meaning", "queries")
        )

        private val WRITE_SCHEMA: Map<String, Any> = mapOf(
            "type" to "OBJECT",
            "properties" to mapOf(
                "theme" to STRING,
                "questions" to mapOf(
                    "type" to "ARRAY",
                    "items" to mapOf(
                        "type" to "OBJECT",
                        "properties" to mapOf(
                            "difficulty" to mapOf("type" to "STRING", "enum" to listOf("easy", "medium", "hard")),
                            "question" to STRING,
                            "correct_answer" to STRING,
                            "incorrect_answers" to mapOf("type" to "ARRAY", "items" to STRING),
                            "explanation" to STRING,
                            "source" to mapOf("type" to "INTEGER")
                        ),
                        "required" to listOf("difficulty", "question", "correct_answer", "incorrect_answers", "explanation", "source")
                    )
                )
            ),
            "required" to listOf("theme", "questions")
        )

        private val CHECK_SCHEMA: Map<String, Any> = mapOf(
            "type" to "OBJECT",
            "properties" to mapOf(
                "results" to mapOf(
                    "type" to "ARRAY",
                    "items" to mapOf(
                        "type" to "OBJECT",
                        "properties" to mapOf(
                            "id" to mapOf("type" to "INTEGER"),
                            "answer" to STRING,
                            "one_right" to mapOf("type" to "BOOLEAN"),
                            "sure" to mapOf("type" to "BOOLEAN")
                        ),
                        "required" to listOf("id", "answer", "one_right", "sure")
                    )
                )
            ),
            "required" to listOf("results")
        )

        internal val PLAN_INSTRUCTIONS = """
            You plan web research for a pub-quiz theme. Given a topic, decide which meaning is most
            likely wanted (e.g. "Outer Banks" is usually the Netflix series, not the islands) and write
            $QUERY_COUNT different web search queries that together cover it well for trivia: key
            people or characters, plot or history, behind the scenes, records and numbers, quotes,
            lesser-known facts. Make each query specific enough to find that meaning, not another.
            Answer in JSON: {"meaning": one sentence saying exactly what the topic is, "queries": [...]}.
        """.trimIndent()

        internal val WRITE_INSTRUCTIONS = """
            You write multiple-choice questions for a fun pub-quiz theme, played by friends on their
            phones. Use ONLY facts stated in the sources given: never your own memory. Prefer facts
            that more than one source agrees on.

            Rules for every question:
            - Exactly one right answer, unarguably right from the sources. No "which of these" where
              two could fit, no opinions, no "best", no facts that change over time unless dated.
            - Three wrong answers that are plausible, the same kind of thing as the right one, and
              clearly wrong according to the sources. No "all of the above", no jokes.
            - The question must make sense on its own and not give its answer away.
            - Short: the question under 200 characters, each answer under 60.
            - A one-sentence explanation adding an interesting detail, without repeating the question.
            - "source" is the number N of the [source N] the fact comes from.
            - Easy: most people who know the topic a little would get it. Medium: a fan would. Hard:
              only a real expert, but still fair and checkable.
            - Spread the questions across different parts of the topic; no two about the same fact.

            Also give the theme a short, catchy display name in "theme".
            Answer in JSON matching the schema.
        """.trimIndent()

        internal val CHECK_INSTRUCTIONS = """
            You are a strict, independent quiz fact-checker. For each question, read the given sources
            and answer it yourself, choosing a letter from its options. You are not told which answer
            the writer intended. Use only the sources, not your own memory.

            For each question give:
            - "answer": the letter of the option the sources show is right, or "none" if no option is.
            - "one_right": true only if exactly one option is right; false if two or more could be
              argued right, or the question is ambiguous or unclear.
            - "sure": true only if the sources clearly state the fact; false if you are guessing or
              they don't say.

            Answer in JSON: {"results": [{"id": number, "answer": "A"|"B"|"C"|"D"|"none",
            "one_right": true|false, "sure": true|false}, ...]} with one entry per question id.
        """.trimIndent()
    }
}
