package com.timeless.triviaquiz.service.maker

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import kotlinx.coroutines.delay
import kotlinx.coroutines.reactor.awaitSingle
import org.springframework.http.MediaType
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientResponseException
import java.time.Duration

/**
 * A language model that answers with JSON. [instructions] is the system prompt; [schema], where
 * the provider supports one, fixes the answer's shape (an OpenAPI-style schema, as Gemini takes).
 * Throws [ModelException] if no usable answer came back.
 */
interface LanguageModel {
    /** For messages, e.g. "Gemini (gemini-flash-latest)". */
    val label: String

    suspend fun json(instructions: String, prompt: String, schema: Map<String, Any>? = null): JsonNode
}

class ModelException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Free tiers answer 429 when busy: wait and try again a couple of times before giving up. */
internal suspend fun <T> retryingWhenBusy(retryDelay: Duration, attempts: Int = 3, call: suspend () -> T): T {
    var attempt = 1
    while (true) {
        try {
            return call()
        } catch (e: WebClientResponseException.TooManyRequests) {
            if (attempt++ >= attempts) throw ModelException("The service is busy (rate limited). Try again in a minute.", e)
            val wait = e.headers.getFirst("Retry-After")?.toLongOrNull()?.let { Duration.ofSeconds(it.coerceAtMost(60)) } ?: retryDelay
            delay(wait.toMillis())
        }
    }
}

/** Models sometimes wrap JSON in a ```json fence even when asked not to. */
internal fun parseModelJson(mapper: ObjectMapper, text: String): JsonNode {
    val trimmed = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
    return try {
        mapper.readTree(trimmed) ?: throw ModelException("The model's answer was empty.")
    } catch (e: com.fasterxml.jackson.core.JsonProcessingException) {
        throw ModelException("The model's answer wasn't valid JSON.", e)
    }
}

/**
 * Google's Gemini API (the key from Google AI Studio, free tier). `generateContent` with a JSON
 * response schema, so the answer's shape is fixed.
 */
class GeminiModel(
    private val webClient: WebClient,
    private val apiKey: String,
    private val model: String,
    private val baseUrl: String = "https://generativelanguage.googleapis.com",
    private val retryDelay: Duration = Duration.ofSeconds(20),
    private val temperature: Double = 0.7
) : LanguageModel {

    private val mapper = ObjectMapper()

    override val label: String get() = "Gemini ($model)"

    override suspend fun json(instructions: String, prompt: String, schema: Map<String, Any>?): JsonNode {
        val generationConfig = buildMap<String, Any> {
            put("responseMimeType", "application/json")
            put("temperature", temperature)
            if (schema != null) put("responseSchema", schema)
        }
        val body = mapOf(
            "systemInstruction" to mapOf("parts" to listOf(mapOf("text" to instructions))),
            "contents" to listOf(mapOf("role" to "user", "parts" to listOf(mapOf("text" to prompt)))),
            "generationConfig" to generationConfig
        )
        val response = try {
            retryingWhenBusy(retryDelay) {
                webClient.post()
                    .uri("$baseUrl/v1beta/models/{model}:generateContent", model)
                    .header("x-goog-api-key", apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .bodyToMono(JsonNode::class.java)
                    .awaitSingle()
            }
        } catch (e: WebClientResponseException) {
            throw ModelException("$label refused the request (HTTP ${e.statusCode.value()}).", e)
        }
        val candidate = response.path("candidates").path(0)
        val text = candidate.path("content").path("parts").joinToString("") { it.path("text").asText("") }
        if (text.isBlank()) {
            val reason = candidate.path("finishReason").asText("").ifEmpty { response.path("promptFeedback").path("blockReason").asText("no answer") }
            throw ModelException("$label gave no answer ($reason).")
        }
        return parseModelJson(mapper, text)
    }
}

/**
 * Groq's free API: open models (such as Llama) behind an OpenAI-style chat endpoint. Used for the
 * blind fact-check, so it isn't the same model checking its own work. JSON mode only, no schema,
 * so the prompt describes the shape.
 */
class GroqModel(
    private val webClient: WebClient,
    private val apiKey: String,
    private val model: String,
    private val baseUrl: String = "https://api.groq.com/openai",
    private val retryDelay: Duration = Duration.ofSeconds(20)
) : LanguageModel {

    private val mapper = ObjectMapper()

    override val label: String get() = "Groq ($model)"

    override suspend fun json(instructions: String, prompt: String, schema: Map<String, Any>?): JsonNode {
        val body = mapOf(
            "model" to model,
            "temperature" to 0,
            "response_format" to mapOf("type" to "json_object"),
            "messages" to listOf(
                mapOf("role" to "system", "content" to instructions),
                mapOf("role" to "user", "content" to prompt)
            )
        )
        val response = try {
            retryingWhenBusy(retryDelay) {
                webClient.post()
                    .uri("$baseUrl/v1/chat/completions")
                    .header("Authorization", "Bearer $apiKey")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .bodyToMono(JsonNode::class.java)
                    .awaitSingle()
            }
        } catch (e: WebClientResponseException) {
            throw ModelException("$label refused the request (HTTP ${e.statusCode.value()}).", e)
        }
        val text = response.path("choices").path(0).path("message").path("content").asText("")
        if (text.isBlank()) throw ModelException("$label gave no answer.")
        return parseModelJson(mapper, text)
    }
}
