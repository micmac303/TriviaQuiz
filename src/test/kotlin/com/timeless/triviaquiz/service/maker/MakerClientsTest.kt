package com.timeless.triviaquiz.service.maker

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.runBlocking
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.client.reactive.ClientHttpRequest
import org.springframework.mock.http.client.reactive.MockClientHttpRequest
import org.springframework.web.reactive.function.BodyInserter
import org.springframework.web.reactive.function.client.ClientRequest
import org.springframework.web.reactive.function.client.ClientResponse
import org.springframework.web.reactive.function.client.WebClient
import reactor.core.publisher.Mono
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The Gemini, Groq, Tavily and Wikipedia clients against canned responses (no network). */
class MakerClientsTest {

    private val mapper = ObjectMapper()

    private data class Sent(val method: String, val url: String, val headers: HttpHeaders, val body: JsonNode?)

    /** A WebClient that answers each request from [replies] in turn, recording what was sent. */
    private class Stub(vararg replies: Pair<HttpStatus, String>) {
        private val queue = ArrayDeque(replies.toList())
        val sent = mutableListOf<Sent>()

        val client: WebClient = WebClient.builder().exchangeFunction { request ->
            val body = bodyOf(request)
            sent += Sent(request.method().name(), request.url().toString(), request.headers(), body)
            val (status, json) = queue.removeFirst()
            Mono.just(
                ClientResponse.create(status)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body(json)
                    .build()
            )
        }.build()

        private fun bodyOf(request: ClientRequest): JsonNode? {
            val mock = MockClientHttpRequest(request.method(), request.url())
            @Suppress("UNCHECKED_CAST")
            (request.body() as BodyInserter<Any, ClientHttpRequest>)
                .insert(mock, object : BodyInserter.Context {
                    override fun messageWriters() = org.springframework.http.codec.support.DefaultClientCodecConfigurer().writers
                    override fun serverRequest() = java.util.Optional.empty<org.springframework.http.server.reactive.ServerHttpRequest>()
                    override fun hints() = emptyMap<String, Any>()
                }).block()
            val text = mock.bodyAsString.block().orEmpty()
            return if (text.isEmpty()) null else ObjectMapper().readTree(text)
        }
    }

    @Test
    fun `Gemini sends the key in a header, asks for JSON with the schema, and reads the answer`() {
        val stub = Stub(HttpStatus.OK to """{"candidates":[{"content":{"parts":[{"text":"```json\n{\"ok\": true}\n```"}]}}]}""")
        val gemini = GeminiModel(stub.client, "secret", "gemini-test", baseUrl = "https://gemini.test")

        val answer = runBlocking { gemini.json("Be good.", "Hello", mapOf("type" to "OBJECT")) }

        assertEquals(true, answer.path("ok").asBoolean())
        val sent = stub.sent.single()
        assertEquals("https://gemini.test/v1beta/models/gemini-test:generateContent", sent.url)
        assertEquals("secret", sent.headers.getFirst("x-goog-api-key"))
        assertTrue("secret" !in sent.url, "the key never goes in the URL, where logs would keep it")
        assertEquals("application/json", sent.body!!.path("generationConfig").path("responseMimeType").asText())
        assertEquals("OBJECT", sent.body.path("generationConfig").path("responseSchema").path("type").asText())
        assertEquals("Be good.", sent.body.path("systemInstruction").path("parts").path(0).path("text").asText())
    }

    @Test
    fun `a busy Gemini is retried, then gives up with a clear message`() {
        val busy = HttpStatus.TOO_MANY_REQUESTS to """{"error":{}}"""
        val ok = HttpStatus.OK to """{"candidates":[{"content":{"parts":[{"text":"{}"}]}}]}"""
        val retried = Stub(busy, ok)
        runBlocking { GeminiModel(retried.client, "k", "m", retryDelay = Duration.ZERO).json("i", "p") }
        assertEquals(2, retried.sent.size)

        val stillBusy = Stub(busy, busy, busy)
        val error = assertFailsWith<ModelException> {
            runBlocking { GeminiModel(stillBusy.client, "k", "m", retryDelay = Duration.ZERO).json("i", "p") }
        }
        assertTrue("busy" in error.message!!)
    }

    @Test
    fun `a blocked Gemini answer is an error, not an empty theme`() {
        val stub = Stub(HttpStatus.OK to """{"candidates":[{"finishReason":"SAFETY"}]}""")

        val error = assertFailsWith<ModelException> { runBlocking { GeminiModel(stub.client, "k", "m").json("i", "p") } }

        assertTrue("SAFETY" in error.message!!)
    }

    @Test
    fun `Groq uses a bearer key and JSON mode`() {
        val stub = Stub(HttpStatus.OK to """{"choices":[{"message":{"content":"{\"results\": []}"}}]}""")

        val answer = runBlocking { GroqModel(stub.client, "groq-key", "llama-test", baseUrl = "https://groq.test").json("Check.", "Q") }

        assertTrue(answer.path("results").isArray)
        val sent = stub.sent.single()
        assertEquals("https://groq.test/v1/chat/completions", sent.url)
        assertEquals("Bearer groq-key", sent.headers.getFirst("Authorization"))
        assertEquals("json_object", sent.body!!.path("response_format").path("type").asText())
        assertEquals("llama-test", sent.body.path("model").asText())
    }

    @Test
    fun `Tavily returns each page's full text, falling back to the snippet`() {
        val stub = Stub(
            HttpStatus.OK to """{"results":[
                {"url":"https://a.test","title":"A","content":"snippet A","raw_content":"full text A"},
                {"url":"https://b.test","title":"B","content":"snippet B","raw_content":null},
                {"url":"","title":"no url","content":"x"}]}"""
        )

        val pages = runBlocking { TavilySearch(stub.client, "tv-key", baseUrl = "https://tavily.test").search("b99 cast", 3) }

        assertEquals(listOf("full text A", "snippet B"), pages.map { it.text })
        val sent = stub.sent.single()
        assertEquals("Bearer tv-key", sent.headers.getFirst("Authorization"))
        assertEquals("b99 cast", sent.body!!.path("query").asText())
        assertEquals(true, sent.body.path("include_raw_content").asBoolean())
    }

    @Test
    fun `Wikipedia finds the best article's plain text`() {
        val stub = Stub(HttpStatus.OK to """{"query":{"pages":[{"title":"Brooklyn Nine-Nine","extract":"An American police sitcom."}]}}""")

        val page = runBlocking { Wikipedia(stub.client, "https://wiki.test").article("Brooklyn Nine-Nine & co") }

        assertEquals("https://wiki.test/wiki/Brooklyn_Nine-Nine", page!!.url)
        assertEquals("An American police sitcom.", page.text)
        assertTrue("gsrsearch=Brooklyn%20Nine-Nine%20%26%20co" in stub.sent.single().url, stub.sent.single().url)
    }
}
