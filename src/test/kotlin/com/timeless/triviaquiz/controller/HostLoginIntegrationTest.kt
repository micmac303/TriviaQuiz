package com.timeless.triviaquiz.controller

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.client.ClientHttpResponse
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.ResponseErrorHandler
import org.springframework.web.client.RestTemplate
import java.net.HttpURLConnection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Hosting online, as on Render: every request comes through a proxy, so host pages need the host
 * password. Players are unaffected.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["trivia.host-password=correct horse", "trivia.lan-links=false", "trivia.public-url=https://quiz.example", "trivia.themes-dir=build/no-themes"]
)
class HostLoginIntegrationTest {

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

    /** One browser on the internet, with its own cookies and (fake) public address. */
    private inner class OnlineBrowser(private val address: String = "203.0.113.5") {
        var cookie: String? = null

        fun get(path: String): ResponseEntity<String> = send(HttpMethod.GET, path, null)

        fun post(path: String, form: Map<String, String> = emptyMap()): ResponseEntity<String> =
            send(HttpMethod.POST, path, LinkedMultiValueMap<String, String>().apply { form.forEach { (k, v) -> add(k, v) } })

        private fun send(method: HttpMethod, path: String, body: Any?): ResponseEntity<String> {
            val headers = HttpHeaders().apply {
                add("X-Forwarded-For", address)
                add("X-Forwarded-Proto", "https")
                cookie?.let { add(HttpHeaders.COOKIE, it) }
                if (body != null) contentType = MediaType.APPLICATION_FORM_URLENCODED
            }
            val response = http.exchange("http://localhost:$port$path", method, HttpEntity(body, headers), String::class.java)
            response.headers[HttpHeaders.SET_COOKIE]?.firstOrNull { it.startsWith("JSESSIONID=") }?.let {
                cookie = it.substringBefore(';')
            }
            return response
        }
    }

    @Test
    fun `host pages are refused online until signed in, then work`() {
        val browser = OnlineBrowser()
        val refused = browser.get("/party/host")
        assertEquals(HttpStatus.NOT_FOUND, refused.statusCode)
        assertTrue("/host/login" in refused.body.orEmpty(), "the 404 points the host at signing in")

        assertEquals(HttpStatus.OK, browser.get("/host/login").statusCode)
        val signedIn = browser.post("/host/login", mapOf("password" to "correct horse"))
        assertEquals(HttpStatus.FOUND, signedIn.statusCode)
        assertTrue(signedIn.headers.location.toString().endsWith("/party/host"))

        val host = browser.get("/party/host")
        assertEquals(HttpStatus.OK, host.statusCode)
        val page = host.body.orEmpty()
        assertTrue("https://quiz.example/j/" in page, "the public join link is shown")
        assertTrue("same Wi-Fi" !in page, "no Wi-Fi advice when hosted online")
        assertTrue("Reset used questions" in page, "a signed-in host may manage themes")
        assertTrue("Sign out" in page)

        browser.post("/host/logout")
        assertEquals(HttpStatus.NOT_FOUND, browser.get("/party/host").statusCode)
    }

    @Test
    fun `the session id changes on signing in`() {
        val browser = OnlineBrowser("203.0.113.6")
        browser.get("/host/login")
        val before = browser.cookie
        browser.post("/host/login", mapOf("password" to "correct horse"))

        assertNotNull(browser.cookie)
        assertTrue(before != browser.cookie, "a session id seen before signing in mustn't carry the sign-in")
    }

    @Test
    fun `a wrong password is refused, and repeated guesses lock that address out`() {
        val guesser = OnlineBrowser("203.0.113.7")
        repeat(5) {
            assertEquals(HttpStatus.UNAUTHORIZED, guesser.post("/host/login", mapOf("password" to "guess $it")).statusCode)
        }
        val locked = guesser.post("/host/login", mapOf("password" to "correct horse"))
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, locked.statusCode)
        assertEquals(HttpStatus.NOT_FOUND, guesser.get("/party/host").statusCode)

        val host = OnlineBrowser("203.0.113.8")
        assertEquals(HttpStatus.FOUND, host.post("/host/login", mapOf("password" to "correct horse")).statusCode)
    }

    @Test
    fun `players still reach the player pages without signing in`() {
        val player = OnlineBrowser("203.0.113.9")
        assertEquals(HttpStatus.OK, player.get("/j/ZZZZ").statusCode)
        assertEquals(HttpStatus.OK, player.get("/css/styles.css").statusCode)
    }
}

/** Without a host password, nothing about online access changes: there's no sign-in page at all. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = ["trivia.host-password="])
class NoHostPasswordIntegrationTest {

    @LocalServerPort
    private var port: Int = 0

    @Test
    fun `the sign-in page doesn't exist online or locally`() {
        val http = RestTemplate().apply {
            errorHandler = object : ResponseErrorHandler {
                override fun hasError(response: ClientHttpResponse) = false
                override fun handleError(response: ClientHttpResponse) = Unit
            }
        }
        val online = HttpHeaders().apply { add("X-Forwarded-For", "203.0.113.5") }
        val viaInternet = http.exchange("http://localhost:$port/host/login", HttpMethod.GET, HttpEntity<Any>(online), String::class.java)
        val local = http.getForEntity("http://localhost:$port/host/login", String::class.java)

        assertEquals(HttpStatus.NOT_FOUND, viaInternet.statusCode)
        assertEquals(HttpStatus.NOT_FOUND, local.statusCode)
    }
}
