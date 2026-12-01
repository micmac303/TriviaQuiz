package com.timeless.triviaquiz.service

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.core.StreamReadFeature
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.json.JsonMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.timeless.triviaquiz.game.THEME_QUESTION_SPLIT
import com.timeless.triviaquiz.game.Theme
import com.timeless.triviaquiz.game.ThemeQuestion
import org.slf4j.LoggerFactory
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Path

/** Why a theme file was skipped. */
data class ThemeError(val file: String, val reason: String)

data class ThemeCatalog(val themes: List<Theme>, val errors: List<ThemeError>)

/**
 * Reads the themes afresh on every [load], so added or edited ones appear without a restart. A bad
 * file is reported and skipped; it never stops the others loading. This is also the only writer:
 * it sets and clears each question's "used" flag, counts a theme's "flags" (marked as a bad theme by
 * pickers), saves uploaded and generated themes, and sets removed ones aside.
 *
 * Where the files live is up to the [ThemeStore]: a folder, or a database when hosted.
 *
 * Error reasons give positions and field names but never values from the file: any device on the
 * LAN can open the host page that shows them, and the values include answers.
 */
class ThemeLoader(private val store: ThemeStore) {

    /** A folder of theme files, as most tests and the laptop use. */
    constructor(themesDir: String) : this(FolderThemeStore(Path.of(themesDir)))

    private val logger = LoggerFactory.getLogger(javaClass)

    // Strict, as these files are edited by hand: a repeated key or stray text after the closing
    // brace would otherwise silently lose questions.
    private val mapper = JsonMapper.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build()

    // The picker's phone causes a load every second, so only log problems when they change.
    @Volatile
    private var loggedErrors: List<ThemeError> = emptyList()

    // Windows won't replace a file that is open, so reads and writes must not overlap.
    private val fileLock = Any()

    /** Where the themes are kept, for the host page. */
    val storeDescription: String get() = store.description

    /** False when the themes will be lost on a restart. */
    val storeDurable: Boolean get() = store.durable

    fun load(): ThemeCatalog = synchronized(fileLock) { readCatalog() }

    /** Forgets anything the store cached, so changes made elsewhere show at once. */
    fun refresh() = synchronized(fileLock) { store.refresh() }

    /**
     * Sets "used" on one question. [themeId] must come from a loaded [Theme], never from a client.
     * A question since edited out, or whose theme has since been removed, is left alone. Returns
     * false if the save failed.
     */
    fun markUsed(themeId: String, question: String): Boolean = synchronized(fileLock) {
        if (!exists(themeId)) return true
        rewrite(themeId) { questions ->
            val match = questions.firstOrNull { it.path("question").asText().trim() == question }
            if (match is ObjectNode && !match.path("used").asBoolean()) {
                match.put("used", true)
                true
            } else {
                false
            }
        }
    }

    /**
     * Adds one to a theme's "flags", the count of pickers who marked it as a bad theme.
     * [themeId] must come from a loaded [Theme], never from a client. Returns false if the save failed.
     */
    fun flag(themeId: String): Boolean = synchronized(fileLock) {
        if (!exists(themeId)) return false
        rewriteRoot(themeId) { root ->
            root.put("flags", root.path("flags").asInt(0).coerceAtLeast(0) + 1)
            true
        }
    }

    /**
     * Sets a theme file, valid or not, aside where [load] doesn't read it. Moved rather than
     * deleted, as themes may exist nowhere else. [fileName] may come from a client: the store only
     * matches it against its own listing. Returns false if there was no such file or it couldn't be moved.
     */
    fun remove(fileName: String): Boolean = synchronized(fileLock) {
        try {
            store.remove(fileName)
        } catch (e: IOException) {
            logger.warn("Couldn't remove theme {} ({})", fileName, e.javaClass.simpleName)
            false
        }
    }

    /** Clears "used" from every valid theme. Returns false if any of them couldn't be saved. */
    fun resetUsed(): Boolean = synchronized(fileLock) {
        readCatalog().themes
            .filter { it.usedCount > 0 }
            .map { theme ->
                rewrite(theme.id) { questions ->
                    questions.filterIsInstance<ObjectNode>().forEach { it.remove("used") }
                    true
                }
            }
            .all { it } // After the map, so one failure doesn't stop the rest being reset.
    }

    /**
     * Checks [text] as a theme file called [fileName] without saving it. Null if it's valid,
     * otherwise why not (never quoting the file, as for [load]).
     */
    fun validate(fileName: String, text: String): ThemeError? =
        try {
            parse(fileName, text)
            null
        } catch (e: InvalidThemeException) {
            ThemeError(fileName, e.reason)
        } catch (e: JsonProcessingException) {
            ThemeError(fileName, notJson(e))
        }

    /**
     * Saves an uploaded theme, replacing any active one of the same name. [fileName] may come from
     * a client: it must be a plain `.json` name. Null if saved, otherwise why not.
     */
    fun save(fileName: String, text: String): ThemeError? = synchronized(fileLock) {
        if (!isSafeThemeName(fileName)) {
            return ThemeError(fileName, "The name must end in .json and use only letters, numbers, spaces, dots, dashes and brackets.")
        }
        validate(fileName, text)?.let { return it }
        try {
            store.write(fileName, text)
            null
        } catch (e: IOException) {
            logger.warn("Couldn't save theme {} ({})", fileName, e.javaClass.simpleName)
            ThemeError(fileName, "Couldn't save it (${e.javaClass.simpleName}).")
        }
    }

    /**
     * Saves a theme built in code, such as a generated one, laid out like a hand-written file,
     * under [baseName] or the first free variation of it. Returns the name used, or an error.
     */
    fun saveNew(baseName: String, root: ObjectNode): Result<String> = synchronized(fileLock) {
        val name = freeName(baseName)
        val text = format(root) + "\n"
        save(name, text)?.let { return Result.failure(IllegalArgumentException(it.reason)) }
        Result.success(name)
    }

    /** Every active theme as (name, text), plus removed ones as ("removed/name", text), for a download. */
    fun export(): List<Pair<String, String>> = synchronized(fileLock) {
        val active = store.list().map { it to store.read(it) }
        val removed = store.removed()
            .groupBy { it.first }
            .flatMap { (name, copies) ->
                copies.mapIndexed { index, (_, text) ->
                    val unique = if (index == 0) name else "${index + 1}-$name"
                    "removed/$unique" to text
                }
            }
        active + removed
    }

    /** [baseName] (without ".json"), or with -2, -3... added, whichever isn't taken. */
    private fun freeName(baseName: String): String {
        val stem = baseName.removeSuffix(".json").trim('-', ' ').ifEmpty { "theme" }.take(100)
        val taken = store.list().map { it.lowercase() }.toSet()
        return generateSequence(1) { it + 1 }
            .map { if (it == 1) "$stem.json" else "$stem-$it.json" }
            .first { it.lowercase() !in taken }
    }

    private fun exists(themeId: String): Boolean =
        try {
            store.exists(themeId)
        } catch (e: IOException) {
            false
        }

    /** Applies [change] to a file's questions, saving only if it reports a change. */
    private fun rewrite(themeId: String, change: (JsonNode) -> Boolean): Boolean =
        rewriteRoot(themeId) { change(it.path("questions")) }

    /** Applies [change] to a file's top-level object, saving only if it reports a change. */
    private fun rewriteRoot(themeId: String, change: (ObjectNode) -> Boolean): Boolean {
        return try {
            val original = store.read(themeId)
            val root = mapper.readTree(original) as? ObjectNode ?: return false
            if (!change(root)) return true

            var json = format(root)
            if (original.endsWith("\n")) json += "\n"
            if ("\r\n" in original) json = json.replace("\n", "\r\n")
            store.write(themeId, json)
            true
        } catch (e: IOException) {
            // Not e.message: as in readCatalog, it may quote an answer.
            logger.warn("Couldn't update {} ({})", themeId, e.javaClass.simpleName)
            false
        }
    }

    /**
     * The layout theme files are written in by hand: two-space indents, with lists of plain values
     * on one line. Jackson's own pretty printer would reformat every line.
     */
    private fun format(node: JsonNode, indent: String = ""): String {
        val inner = "$indent  "
        return when {
            node.isObject && !node.isEmpty -> node.properties().joinToString(",\n", "{\n", "\n$indent}") {
                inner + mapper.writeValueAsString(it.key) + ": " + format(it.value, inner)
            }
            node.isArray && node.all { it.isValueNode } ->
                node.joinToString(", ", "[", "]") { mapper.writeValueAsString(it) }
            node.isArray -> node.joinToString(",\n", "[\n", "\n$indent]") { inner + format(it, inner) }
            else -> mapper.writeValueAsString(node)
        }
    }

    private fun readCatalog(): ThemeCatalog {
        val themes = mutableListOf<Theme>()
        val errors = mutableListOf<ThemeError>()

        val names = try {
            store.list()
        } catch (e: IOException) {
            errors.add(storeError(e))
            emptyList()
        } catch (e: UncheckedIOException) { // Files.list reports failures mid-listing this way.
            errors.add(storeError(e))
            emptyList()
        }

        for (name in names) {
            try {
                themes.add(parse(name, store.read(name)))
            } catch (e: InvalidThemeException) {
                errors.add(ThemeError(name, e.reason))
            } catch (e: JsonProcessingException) {
                errors.add(ThemeError(name, notJson(e)))
            } catch (e: IOException) {
                errors.add(ThemeError(name, "Couldn't read the file (${e.javaClass.simpleName})."))
            }
        }

        if (errors != loggedErrors) {
            errors.forEach { logger.warn("Skipped theme {} in {}: {}", it.file, store.description, it.reason) }
            loggedErrors = errors
        }
        return ThemeCatalog(themes.sortedBy { it.name.lowercase() }, errors)
    }

    // Not e.message: Jackson quotes the offending text, which may be an answer.
    private fun notJson(e: JsonProcessingException): String {
        val where = e.location?.let { " at line ${it.lineNr}, column ${it.columnNr}" }.orEmpty()
        return "Not valid JSON$where."
    }

    private fun storeError(e: Exception) =
        ThemeError(store.description, "Couldn't list the themes (${e.javaClass.simpleName}).")

    private fun parse(name: String, text: String): Theme {
        val root = mapper.readTree(text)
        if (root == null || !root.isObject) invalid("The file must contain a JSON object.")

        val themeName = text(root.path("theme"), "\"theme\"")
        val questionsNode = root.path("questions")
        if (!questionsNode.isArray) invalid("\"questions\" must be a list.")
        val questions = questionsNode.mapIndexed { index, node -> parseQuestion(node, index + 1) }

        if (questions.distinctBy { it.question }.size != questions.size) {
            invalid("The same question appears more than once.")
        }
        val shortfalls = THEME_QUESTION_SPLIT.mapNotNull { (difficulty, needed) ->
            val found = questions.count { it.difficulty == difficulty }
            if (found < needed) "$needed $difficulty (found $found)" else null
        }
        if (shortfalls.isNotEmpty()) invalid("Not enough questions: needs ${shortfalls.joinToString()}.")

        val flags = root.path("flags")
        if (!flags.isMissingNode && !(flags.isIntegralNumber && flags.asInt() >= 0)) {
            invalid("\"flags\" must be a whole number, 0 or more.")
        }

        return Theme(id = name, name = themeName, questions = questions, flags = flags.asInt(0))
    }

    private fun parseQuestion(node: JsonNode, number: Int): ThemeQuestion {
        val at = "Question $number:"

        val difficulty = text(node.path("difficulty"), "$at \"difficulty\"")
        if (difficulty !in THEME_QUESTION_SPLIT) {
            invalid("$at \"difficulty\" must be one of ${THEME_QUESTION_SPLIT.keys.joinToString()}.")
        }

        val correct = text(node.path("correct_answer"), "$at \"correct_answer\"")
        val incorrectNode = node.path("incorrect_answers")
        if (!incorrectNode.isArray || incorrectNode.isEmpty) {
            invalid("$at \"incorrect_answers\" must be a non-empty list.")
        }
        val incorrect = incorrectNode.map { text(it, "$at each of \"incorrect_answers\"") }
        // Answers are graded by their text, so two identical ones would both count as right.
        if ((incorrect + correct).toSet().size != incorrect.size + 1) {
            invalid("$at the answers must all be different.")
        }

        val used = node.path("used")
        if (!used.isMissingNode && !used.isBoolean) {
            invalid("$at \"used\" must be true or false, without quotes.")
        }

        return ThemeQuestion(
            difficulty = difficulty,
            question = text(node.path("question"), "$at \"question\""),
            correctAnswer = correct,
            incorrectAnswers = incorrect,
            explanation = text(node.path("explanation"), "$at \"explanation\""),
            used = used.asBoolean()
        )
    }

    private fun text(node: JsonNode, label: String): String {
        if (!node.isTextual || node.textValue().isBlank()) invalid("$label must be non-empty text in quotes.")
        return node.textValue().trim()
    }

    private class InvalidThemeException(val reason: String) : Exception(reason)

    private fun invalid(reason: String): Nothing = throw InvalidThemeException(reason)
}
