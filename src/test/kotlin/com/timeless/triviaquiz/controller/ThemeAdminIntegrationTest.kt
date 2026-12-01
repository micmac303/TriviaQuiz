package com.timeless.triviaquiz.controller

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.core.io.ByteArrayResource
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.client.ClientHttpResponse
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.ResponseErrorHandler
import org.springframework.web.client.RestTemplate
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Downloading and uploading themes from the host page, over HTTP. Uses a temporary themes folder. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ThemeAdminIntegrationTest {

    companion object {
        private val mapper = ObjectMapper()

        private val themesDir: Path = Files.createTempDirectory("admin-themes").also { it.toFile().deleteOnExit() }

        fun themeJson(name: String): String = mapper.writeValueAsString(
            mapOf(
                "theme" to name,
                "questions" to listOf("easy", "easy", "medium", "medium", "hard", "hard").mapIndexed { index, difficulty ->
                    mapOf(
                        "difficulty" to difficulty,
                        "question" to "$name question $index",
                        "correct_answer" to "right",
                        "incorrect_answers" to listOf("wrong"),
                        "explanation" to "Because."
                    )
                }
            )
        )

        @JvmStatic
        @DynamicPropertySource
        fun themes(registry: DynamicPropertyRegistry) {
            registry.add("trivia.themes-dir") { themesDir.toString() }
            registry.add("trivia.gemini.api-key") { "" }
            registry.add("trivia.tavily.api-key") { "" }
        }
    }

    @LocalServerPort
    private var port: Int = 0

    private val http = RestTemplate(
        object : SimpleClientHttpRequestFactory() {
            override fun prepareConnection(connection: HttpURLConnection, httpMethod: String) {
                super.prepareConnection(connection, httpMethod)
                connection.instanceFollowRedirects = false
            }
        }
    ).apply {
        errorHandler = object : ResponseErrorHandler {
            override fun hasError(response: ClientHttpResponse) = false
            override fun handleError(response: ClientHttpResponse) = Unit
        }
    }

    private fun upload(vararg files: Pair<String, ByteArray>, headers: HttpHeaders = HttpHeaders()) =
        http.exchange(
            "http://localhost:$port/party/host/upload",
            HttpMethod.POST,
            HttpEntity(
                LinkedMultiValueMap<String, Any>().apply {
                    for ((name, bytes) in files) {
                        add("files", object : ByteArrayResource(bytes) { override fun getFilename() = name })
                    }
                },
                headers.apply { contentType = MediaType.MULTIPART_FORM_DATA }
            ),
            String::class.java
        )

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, text) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun `the host computer uploads json and zip files, and downloads them all again`() {
        assertEquals(HttpStatus.FOUND, upload("space.json" to themeJson("Space").toByteArray()).statusCode)
        upload("more.zip" to zip("moon.json" to themeJson("Moon"), "bad.json" to "{ nope"))

        assertTrue(themesDir.resolve("space.json").exists())
        assertTrue(themesDir.resolve("moon.json").exists())
        assertFalse(themesDir.resolve("bad.json").exists(), "an invalid theme isn't saved")

        val download = http.getForEntity("http://localhost:$port/party/host/themes.zip", ByteArray::class.java)
        assertEquals(HttpStatus.OK, download.statusCode)
        assertTrue(download.headers.contentDisposition.isAttachment)
        val names = ZipInputStream(download.body!!.inputStream()).use { zip ->
            generateSequence { zip.nextEntry }.map { it.name }.toList()
        }
        assertTrue(names.containsAll(listOf("space.json", "moon.json")), names.toString())
    }

    @Test
    fun `an upload replaces a theme of the same name`() {
        themesDir.resolve("swap.json").writeText(themeJson("Before"))

        upload("swap.json" to themeJson("After").toByteArray())

        assertTrue("\"After\"" in themesDir.resolve("swap.json").readText())
    }

    @Test
    fun `without its keys the theme maker says which are missing, and making one does nothing`() {
        val page = http.getForEntity("http://localhost:$port/party/host", String::class.java).body.orEmpty()
        assertTrue("set GEMINI_API_KEY and TAVILY_API_KEY" in page, "the host page says what to set")

        val before = Files.list(themesDir).use { it.count() }
        val response = http.postForEntity(
            "http://localhost:$port/party/host/make-theme",
            HttpEntity<LinkedMultiValueMap<String, String>>(LinkedMultiValueMap<String, String>().apply { add("topic", "Space") }),
            String::class.java
        )
        assertEquals(HttpStatus.FOUND, response.statusCode)
        assertEquals(before, Files.list(themesDir).use { it.count() })
    }

    @Test
    fun `nobody online gets the files without signing in`() {
        val online = HttpHeaders().apply { add("X-Forwarded-For", "203.0.113.5") }

        val download = http.exchange(
            "http://localhost:$port/party/host/themes.zip", HttpMethod.GET, HttpEntity<Any>(online), String::class.java
        )
        val sneaky = upload("sneaky.json" to themeJson("Sneaky").toByteArray(), headers = online)

        assertEquals(HttpStatus.NOT_FOUND, download.statusCode)
        assertEquals(HttpStatus.NOT_FOUND, sneaky.statusCode)
        assertFalse(themesDir.resolve("sneaky.json").exists())
    }
}
