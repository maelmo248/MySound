package com.mysound.app.data.youtube

import java.net.URI

/** Reconnaît un lien YouTube collé dans la recherche. */
object YouTubeLinks {

    private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val VIDEO_FOLDERS = setOf("shorts", "embed", "live", "v")

    fun watchUrl(videoId: String) = "https://www.youtube.com/watch?v=$videoId"

    /**
     * Si [input] est un lien vers une vidéo, renvoie son identifiant (11 caractères), sinon null.
     * Gère youtube.com/watch?v=, m. et music.youtube.com, youtu.be/, /shorts/, /embed/, /live/ et
     * /v/, avec ou sans https://, avec ou sans paramètres (&list=, &t=, ?si=...).
     */
    fun videoIdOf(input: String): String? {
        val text = input.trim()
        if (text.isEmpty() || text.contains(' ')) return null
        val withScheme = if (text.startsWith("http://") || text.startsWith("https://")) text else "https://$text"
        val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }

        val candidate = when {
            host == "youtu.be" -> segments.firstOrNull()
            host != "youtube.com" && !host.endsWith(".youtube.com") && host != "youtube-nocookie.com" -> null
            segments.firstOrNull() == "watch" -> uri.rawQuery.orEmpty().split('&')
                .firstOrNull { it.startsWith("v=") }?.removePrefix("v=")
            segments.size >= 2 && segments[0] in VIDEO_FOLDERS -> segments[1]
            else -> null
        }
        return candidate?.takeIf { VIDEO_ID.matches(it) }
    }
}
