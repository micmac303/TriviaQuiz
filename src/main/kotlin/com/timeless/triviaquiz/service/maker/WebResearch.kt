package com.timeless.triviaquiz.service.maker

import com.fasterxml.jackson.databind.JsonNode
import kotlinx.coroutines.reactor.awaitSingle
import org.springframework.http.MediaType
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientResponseException
import org.springframework.web.util.UriComponentsBuilder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Duration

/** One page of source text the questions are written from. */
data class WebPage(val url: String, val title: String, val text: String)

class SearchException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * A web search that returns the pages' text, not just links. Tavily today; Exa or another could
 * replace it without touching [ThemeMaker].
 */
interface WebSearch {
    val label: String

    suspend fun search(query: String, maxResults: Int): List<WebPage>

    /** The text of pages the host pasted links to. */
    suspend fun extract(urls: List<String>): List<WebPage>
}

/** Tavily's search API (free: 1,000 credits a month). A basic search or extract costs 1 credit. */
class TavilySearch(
    private val webClient: WebClient,
    private val apiKey: String,
    private val baseUrl: String = "https://api.tavily.com",
    private val retryDelay: Duration = Duration.ofSeconds(10)
) : WebSearch {

    override val label: String get() = "Tavily"

    override suspend fun search(query: String, maxResults: Int): List<WebPage> {
        val response = post(
            "/search",
            mapOf("query" to query, "max_results" to maxResults, "search_depth" to "basic", "include_raw_content" to true)
        )
        return response.path("results").mapNotNull { page(it) }
    }

    override suspend fun extract(urls: List<String>): List<WebPage> {
        if (urls.isEmpty()) return emptyList()
        return post("/extract", mapOf("urls" to urls)).path("results").mapNotNull { page(it) }
    }

    private fun page(result: JsonNode): WebPage? {
        val url = result.path("url").asText("")
        val text = result.path("raw_content").asText("").ifBlank { result.path("content").asText("") }
        if (url.isBlank() || text.isBlank()) return null
        return WebPage(url, result.path("title").asText(url), text)
    }

    private suspend fun post(path: String, body: Map<String, Any>): JsonNode =
        try {
            retryingWhenBusy(retryDelay) {
                webClient.post()
                    .uri("$baseUrl$path")
                    .header("Authorization", "Bearer $apiKey")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .bodyToMono(JsonNode::class.java)
                    .awaitSingle()
            }
        } catch (e: WebClientResponseException) {
            throw SearchException("Tavily refused the search (HTTP ${e.statusCode.value()}).", e)
        } catch (e: ModelException) {
            throw SearchException("Tavily is busy. Try again in a minute.", e)
        }
}

/** Wikipedia's free API: the plain text of the best-matching article. No key needed. */
class Wikipedia(
    private val webClient: WebClient,
    private val baseUrl: String = "https://en.wikipedia.org"
) {
    suspend fun article(query: String): WebPage? {
        val uri = UriComponentsBuilder.fromUriString("$baseUrl/w/api.php")
            .queryParam("action", "query")
            .queryParam("format", "json")
            .queryParam("formatversion", "2")
            .queryParam("generator", "search")
            .queryParam("gsrsearch", "{query}")
            .queryParam("gsrlimit", "1")
            .queryParam("prop", "extracts")
            .queryParam("explaintext", "1")
            .queryParam("redirects", "1")
            .buildAndExpand(query)
            .encode()
            .toUri()
        val response = try {
            webClient.get().uri(uri).retrieve().bodyToMono(JsonNode::class.java).awaitSingle()
        } catch (e: WebClientResponseException) {
            throw SearchException("Wikipedia refused the search (HTTP ${e.statusCode.value()}).", e)
        }
        val page = response.path("query").path("pages").path(0)
        val title = page.path("title").asText("")
        val text = page.path("extract").asText("")
        if (title.isBlank() || text.isBlank()) return null
        val path = URLEncoder.encode(title.replace(' ', '_'), StandardCharsets.UTF_8).replace("%2F", "/")
        return WebPage("$baseUrl/wiki/$path", title, text)
    }
}
