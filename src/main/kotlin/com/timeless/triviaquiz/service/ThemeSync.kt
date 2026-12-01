package com.timeless.triviaquiz.service

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.SpringApplication
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.system.exitProcess

/**
 * Copies themes between the configured store (usually the hosted database) and a folder, then
 * exits, so they can be reviewed and edited as plain files:
 *
 * ```
 * DATABASE_URL=... ./gradlew bootRun --args='--trivia.sync=pull --trivia.sync-dir=/some/folder'
 * DATABASE_URL=... ./gradlew bootRun --args='--trivia.sync=push --trivia.sync-dir=/some/folder'
 * ```
 *
 * Pull writes every active theme into the folder, replacing files of the same name. Push saves every
 * valid `*.json` in the folder, replacing themes of the same name; invalid ones are listed and left
 * out. Neither ever deletes anything.
 */
@Component
class ThemeSync(
    private val themeLoader: ThemeLoader,
    private val context: ConfigurableApplicationContext,
    @Value("\${trivia.sync:}") private val direction: String,
    @Value("\${trivia.sync-dir:}") private val dir: String
) : ApplicationRunner {

    private val logger = LoggerFactory.getLogger(javaClass)

    override fun run(args: ApplicationArguments) {
        if (direction.isBlank()) return
        val ok = try {
            sync(direction.trim().lowercase(), Path.of(dir.ifBlank { error("Set trivia.sync-dir to a folder.") }))
        } catch (e: Exception) {
            logger.error("Theme sync failed: {}", e.message)
            false
        }
        exitProcess(SpringApplication.exit(context, { if (ok) 0 else 1 }))
    }

    /** Returns false if anything was left out. */
    fun sync(direction: String, folder: Path): Boolean = when (direction) {
        "pull" -> {
            Files.createDirectories(folder)
            val active = themeLoader.export().filter { !it.first.startsWith("removed/") }
            active.forEach { (name, text) -> Files.writeString(folder.resolve(name), text) }
            logger.info("Pulled {} themes from {} into {}", active.size, themeLoader.storeDescription, folder)
            true
        }
        "push" -> {
            val files = Files.list(folder).use { paths ->
                paths.filter { it.extension.equals("json", ignoreCase = true) && Files.isRegularFile(it) }.sorted().toList()
            }
            val errors = files.mapNotNull { themeLoader.save(it.name, Files.readString(it)) }
            errors.forEach { logger.warn("Not pushed {}: {}", it.file, it.reason) }
            logger.info("Pushed {} of {} themes to {}", files.size - errors.size, files.size, themeLoader.storeDescription)
            errors.isEmpty()
        }
        else -> error("trivia.sync must be pull or push.")
    }
}
