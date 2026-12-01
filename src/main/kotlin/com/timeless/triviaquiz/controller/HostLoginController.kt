package com.timeless.triviaquiz.controller

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpSession
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.ui.set
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.server.ResponseStatusException
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Signing in with the host password (`trivia.host-password`), so the host pages work over the
 * internet, as when the app is hosted on Render. Without a password set the page doesn't exist.
 *
 * Wrong guesses are limited per client address: after [MAX_FAILURES] in [FAILURE_WINDOW], that
 * address is refused until the window passes, even with the right password.
 */
@Controller
class HostLoginController(
    @Value("\${trivia.host-password:}") private val hostPassword: String
) {
    private val clock: Clock = Clock.systemUTC()

    private val failures = ConcurrentHashMap<String, List<Instant>>()

    @GetMapping(LOGIN_PATH)
    fun page(model: Model, response: HttpServletResponse): String {
        if (hostPassword.isEmpty()) return notFound(response)
        model["title"] = "Host sign in"
        return "host-login"
    }

    @PostMapping(LOGIN_PATH)
    fun signIn(
        @RequestParam(defaultValue = "") password: String,
        model: Model,
        request: HttpServletRequest,
        response: HttpServletResponse
    ): String {
        if (hostPassword.isEmpty()) return notFound(response)
        model["title"] = "Host sign in"

        val client = request.remoteAddr
        if (recentFailures(client).size >= MAX_FAILURES) {
            model["error"] = "Too many wrong tries. Wait a few minutes and try again."
            response.status = HttpStatus.TOO_MANY_REQUESTS.value()
            return "host-login"
        }
        if (!matches(password)) {
            failures.merge(client, listOf(clock.instant())) { old, new -> old + new }
            model["error"] = "That's not the host password."
            response.status = HttpServletResponse.SC_UNAUTHORIZED
            return "host-login"
        }

        failures.remove(client)
        request.getSession(true)
        request.changeSessionId() // A session id seen before signing in can't be used after.
        request.session.setAttribute(RoomSession.HOST_SIGNED_IN, true)
        return "redirect:/party/host"
    }

    @PostMapping("/host/logout")
    fun signOut(session: HttpSession): String {
        session.invalidate()
        return "redirect:/"
    }

    /** Compares digests so the time taken doesn't depend on how much of the password was right. */
    private fun matches(password: String): Boolean =
        MessageDigest.isEqual(digest(password), digest(hostPassword))

    private fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())

    private fun recentFailures(client: String): List<Instant> {
        val since = clock.instant().minus(FAILURE_WINDOW)
        // Also forgets addresses whose failures have all expired, so the map can't grow for ever.
        failures.entries.removeIf { (_, times) -> times.all { it < since } }
        return failures[client].orEmpty().filter { it >= since }
    }

    private fun notFound(response: HttpServletResponse): String =
        throw ResponseStatusException(HttpStatus.NOT_FOUND)

    companion object {
        const val LOGIN_PATH = "/host/login"
        const val MAX_FAILURES = 5
        val FAILURE_WINDOW: Duration = Duration.ofMinutes(5)
    }
}
