package com.timeless.triviaquiz.controller

import com.timeless.triviaquiz.service.maker.MakeResult
import com.timeless.triviaquiz.service.maker.ThemeMakerSetup
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpSession
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam

/**
 * "Make a theme" on the Theme Party host page: searches the web and has AI write and fact-check a
 * new theme ([com.timeless.triviaquiz.service.maker.ThemeMaker]). Only for the host computer or a
 * signed-in host. The result says how many questions were kept, never what they are: the host plays too.
 */
@Controller
class ThemeMakerController(private val setup: ThemeMakerSetup) {

    @PostMapping("/party/host/make-theme")
    suspend fun make(
        @RequestParam(defaultValue = "") topic: String,
        @RequestParam(defaultValue = "") links: String,
        session: HttpSession,
        request: HttpServletRequest
    ): String {
        if (!isThemeAdmin(request)) return "redirect:/party/host"
        val maker = setup.maker
        val message = when {
            maker == null -> HostMessage("To make themes, set ${setup.missing.joinToString(" and ")}.", error = true)
            !maker.busy.tryLock() -> HostMessage("Already making a theme. Wait for it to finish, then try again.", error = true)
            else -> try {
                messageFor(maker.make(topic, links.split(Regex("\\s+")).filter { it.isNotBlank() }))
            } finally {
                maker.busy.unlock()
            }
        }
        session.setAttribute(RoomSession.HOST_MESSAGE, message)
        return "redirect:/party/host"
    }

    private fun messageFor(result: MakeResult): HostMessage = when (result) {
        is MakeResult.Made -> HostMessage(
            "Made \"${result.name}\" (${result.file}): " +
                result.kept.entries.joinToString { "${it.value} ${it.key}" } +
                ", from ${result.sources} sources. The fact-check dropped ${result.dropped}."
        )
        is MakeResult.Failed -> HostMessage("Couldn't make that theme. ${result.reason}", error = true)
    }
}
