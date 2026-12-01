package com.timeless.triviaquiz.controller

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Headers a proxy adds. Cloudflare Tunnel always sends the Cf- ones. Tomcat consumes
 * X-Forwarded-For (server.forward-headers-strategy=native), so the address check below is what
 * catches it then; the header is listed too in case that setting is ever removed.
 */
private val PROXY_HEADERS = listOf("Cf-Connecting-Ip", "Cf-Ray", "X-Forwarded-For", "X-Forwarded-Host", "Forwarded")

/**
 * True for a request that came from the internet rather than the LAN or this computer: either it
 * passed through a proxy such as the Cloudflare tunnel, or its address is a public one.
 *
 * The tunnel runs on this computer, so without this check every internet request would look like
 * it came from localhost.
 */
internal fun isFromInternet(request: HttpServletRequest): Boolean {
    if (PROXY_HEADERS.any { request.getHeader(it) != null }) return true
    val address = runCatching { InetAddress.getByName(request.remoteAddr) }.getOrNull() ?: return true
    return !isPrivate(address)
}

private fun isPrivate(address: InetAddress): Boolean =
    address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress ||
        (address is Inet6Address && (address.address[0].toInt() and 0xFE) == 0xFC) // fc00::/7

/** True once this browser has signed in with the host password ([HostLoginController]). */
internal fun isSignedInHost(request: HttpServletRequest): Boolean =
    request.getSession(false)?.getAttribute(RoomSession.HOST_SIGNED_IN) == true

/**
 * The computer running the app. Any phone on the LAN can open a host page of its own, so hosting a
 * room isn't enough to be allowed to change theme files. The second test covers the computer
 * browsing to its own LAN address. The tunnel runs on this computer too, so internet requests are
 * ruled out first: they'd look local.
 */
internal fun isHostComputer(request: HttpServletRequest): Boolean =
    !isFromInternet(request) &&
        (InetAddress.getByName(request.remoteAddr).isLoopbackAddress || request.remoteAddr == request.localAddr)

/**
 * Allowed to change, upload, download and make themes: the computer running the app, or a browser
 * signed in with the host password (the only way when hosted online, where every request is from
 * the internet).
 */
internal fun isThemeAdmin(request: HttpServletRequest): Boolean = isHostComputer(request) || isSignedInHost(request)

/**
 * Over the internet only the player side of the networked game is reachable: joining, playing,
 * the room API and static files. Hosting, theme management, single-player, hotseat, and anything
 * else (such as the H2 console devtools turns on) answer 404.
 *
 * With a host password set (`trivia.host-password`), `/host/login` is reachable too, and a browser
 * signed in with it may reach everything, as on the LAN.
 */
@Component
class OnlineAccessFilter(
    @Value("\${trivia.host-password:}") private val hostPassword: String
) : OncePerRequestFilter() {

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val path = request.requestURI.removePrefix(request.contextPath)
        val hostAllowed = hostPassword.isNotEmpty() && (path == HostLoginController.LOGIN_PATH || isSignedInHost(request))
        if (!isFromInternet(request) || isPlayerPath(path) || hostAllowed) {
            chain.doFilter(request, response)
            return
        }
        response.status = HttpServletResponse.SC_NOT_FOUND
        response.contentType = "text/html;charset=UTF-8"
        response.writer.write(
            "<!doctype html><meta name=viewport content=\"width=device-width\"><title>Trivia</title>" +
                "<p>This page isn't available online. To play, open the join link the host sent you.</p>" +
                (if (hostPassword.isNotEmpty()) "<p>Hosting? <a href=\"${HostLoginController.LOGIN_PATH}\">Sign in</a>.</p>" else "")
        )
    }

    private fun isPlayerPath(path: String): Boolean =
        path.startsWith("/j/") ||
            path == "/play" || path == "/play/leave" ||
            path.startsWith("/api/room/") ||
            path.startsWith("/css/") || path.startsWith("/js/") ||
            path == "/favicon.ico"
}
