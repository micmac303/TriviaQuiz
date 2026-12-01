package com.timeless.triviaquiz.service.maker

import com.timeless.triviaquiz.service.ThemeLoader
import io.netty.channel.ChannelOption
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpHeaders
import org.springframework.http.client.reactive.ReactorClientHttpConnector
import org.springframework.web.reactive.function.client.WebClient
import reactor.netty.http.client.HttpClient
import java.time.Duration

/**
 * The theme maker, if its keys are set. [missing] names the environment variables still needed,
 * for the host page to say so.
 */
data class ThemeMakerSetup(val maker: ThemeMaker?, val missing: List<String>)

/**
 * Builds the [ThemeMaker] from `trivia.gemini.*`, `trivia.tavily.*`, `trivia.groq.*` and
 * `trivia.checker.model`. Gemini and Tavily are required. The fact-checker is Groq when its key is
 * set, so a different model checks the writer's work; otherwise a separate Gemini call (still blind).
 */
@Configuration
class ThemeMakerConfig {

    @Bean
    fun themeMakerSetup(
        themeLoader: ThemeLoader,
        @Value("\${trivia.gemini.api-key:}") geminiKey: String,
        @Value("\${trivia.gemini.model:gemini-flash-latest}") geminiModel: String,
        @Value("\${trivia.gemini.base-url:https://generativelanguage.googleapis.com}") geminiUrl: String,
        @Value("\${trivia.tavily.api-key:}") tavilyKey: String,
        @Value("\${trivia.tavily.base-url:https://api.tavily.com}") tavilyUrl: String,
        @Value("\${trivia.groq.api-key:}") groqKey: String,
        @Value("\${trivia.groq.base-url:https://api.groq.com/openai}") groqUrl: String,
        @Value("\${trivia.checker.model:llama-3.3-70b-versatile}") checkerModel: String,
        @Value("\${trivia.wikipedia.base-url:https://en.wikipedia.org}") wikipediaUrl: String
    ): ThemeMakerSetup {
        val missing = listOfNotNull(
            "GEMINI_API_KEY".takeIf { geminiKey.isBlank() },
            "TAVILY_API_KEY".takeIf { tavilyKey.isBlank() }
        )
        if (missing.isNotEmpty()) return ThemeMakerSetup(null, missing)

        val webClient = webClient()
        val writer = GeminiModel(webClient, geminiKey.trim(), geminiModel.trim(), geminiUrl)
        val groq = groqKey.isNotBlank()
        val checker = if (groq) {
            GroqModel(webClient, groqKey.trim(), checkerModel.trim(), groqUrl)
        } else {
            GeminiModel(webClient, geminiKey.trim(), geminiModel.trim(), geminiUrl, temperature = 0.0)
        }
        val maker = ThemeMaker(
            writer = writer,
            checker = checker,
            search = TavilySearch(webClient, tavilyKey.trim(), tavilyUrl),
            wikipedia = Wikipedia(webClient, wikipediaUrl),
            themeLoader = themeLoader,
            // Groq's free tier allows only a few thousand tokens a minute; Gemini takes everything at once.
            checkBudgetChars = if (groq) 24_000 else 1_000_000
        )
        return ThemeMakerSetup(maker, emptyList())
    }

    /** Its own client: answers can be large and slow, unlike opentdb's. A generic User-Agent, nothing personal. */
    private fun webClient(): WebClient {
        val http = HttpClient.create()
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 15_000)
            .responseTimeout(Duration.ofSeconds(150))
        return WebClient.builder()
            .clientConnector(ReactorClientHttpConnector(http))
            .codecs { it.defaultCodecs().maxInMemorySize(16 * 1024 * 1024) }
            .defaultHeader(HttpHeaders.USER_AGENT, "TriviaQuiz/1.0 (pub quiz theme maker)")
            .build()
    }
}
