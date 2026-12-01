package com.timeless.triviaquiz.controller

import com.timeless.triviaquiz.service.ThemeError
import com.timeless.triviaquiz.service.ThemeLoader
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.multipart.MultipartFile
import java.io.Serializable
import java.time.LocalDate

/**
 * A one-off message for the Theme Party host page, kept in the session across the redirect.
 * [details] lists files that were left out and why.
 */
data class HostMessage(val text: String, val details: List<String> = emptyList(), val error: Boolean = false) : Serializable {
    val hasDetails: Boolean get() = details.isNotEmpty()
}

/**
 * Downloading and uploading theme files from the Theme Party host page. Only for the computer
 * running the app or a signed-in host ([isThemeAdmin]): the files hold the answers.
 */
@Controller
class ThemeAdminController(private val themeLoader: ThemeLoader) {

    /** Every theme in one zip, removed ones in a `removed/` folder, as a backup or to copy elsewhere. */
    @GetMapping("/party/host/themes.zip")
    suspend fun download(request: HttpServletRequest): ResponseEntity<ByteArray> {
        if (!isThemeAdmin(request)) return ResponseEntity.notFound().build()
        val zip = withContext(Dispatchers.IO) { zipThemes(themeLoader.export()) }
        val fileName = "themes-${LocalDate.now()}.zip"
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType("application/zip"))
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(fileName).build().toString())
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .body(zip)
    }

    /**
     * Saves uploaded `.json` theme files, or the ones in a `.zip`, each replacing an active theme of
     * the same file name. Invalid ones are listed and left out.
     */
    @PostMapping("/party/host/upload")
    suspend fun upload(
        @RequestParam("files", required = false) files: List<MultipartFile>?,
        session: HttpSession,
        request: HttpServletRequest
    ): String {
        if (!isThemeAdmin(request)) return "redirect:/party/host"
        val uploads = files.orEmpty().filter { !it.isEmpty }
        if (uploads.isEmpty()) {
            session.setAttribute(RoomSession.HOST_MESSAGE, HostMessage("Choose a .json or .zip file to upload.", error = true))
            return "redirect:/party/host"
        }

        val (saved, skipped) = withContext(Dispatchers.IO) {
            val saved = mutableListOf<String>()
            val skipped = mutableListOf<ThemeError>()
            for (upload in uploads) {
                val found = readUpload(upload.originalFilename ?: "upload", upload.bytes)
                skipped += found.skipped
                for ((name, text) in found.files) {
                    val error = themeLoader.save(name, text)
                    if (error == null) saved += name else skipped += error
                }
            }
            saved to skipped
        }

        val text = when {
            saved.isEmpty() -> "No themes were uploaded."
            saved.size == 1 -> "Uploaded ${saved.single()}."
            else -> "Uploaded ${saved.size} themes."
        }
        session.setAttribute(
            RoomSession.HOST_MESSAGE,
            HostMessage(text, skipped.map { "Left out ${it.file}: ${it.reason}" }, error = saved.isEmpty())
        )
        return "redirect:/party/host"
    }
}
