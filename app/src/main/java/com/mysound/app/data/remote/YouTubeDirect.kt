package com.mysound.app.data.remote

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Demande DIRECTE à YouTube de l'adresse du flux d'une vidéo, sans yt-dlp.
 *
 * yt-dlp fait au fond la même chose, mais il doit d'abord démarrer un programme Python complet
 * puis télécharger et analyser la page de la vidéo (~1 Mo) : c'est l'essentiel des ~15 s.
 * Ici : UNE requête HTTPS à l'API "player" de YouTube (celle qu'utilise yt-dlp), avec
 * exactement la même identité que yt-dlp. Réponse : titre, chaîne, durée, miniature ET
 * adresses des flux.
 *
 * On ne garde que les adresses que yt-dlp accepterait lui aussi sans "PO Token" ni JavaScript :
 *  - android  : seulement le format 18 (vidéo 360p + son AAC), celui que l'appli a toujours lu ;
 *  - visionOS : l'audio seul (m4a de préférence), pour les vidéos sans format 18.
 *
 * Si ça échoue (YouTube refuse, réponse inattendue...), on renvoie null et l'appli passe par
 * yt-dlp comme avant : au pire c'est la vitesse d'avant, jamais pire. Attention : yt-dlp se met
 * à jour tout seul, pas ces valeurs. Si YouTube les rend obsolètes, le secours yt-dlp prendra
 * le relais (plus lent) ; il suffira alors de recopier les nouvelles valeurs depuis yt-dlp.
 */
object YouTubeDirect {

    private const val TAG = "YouTubeDirect"
    private const val PLAYER_API = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"

    /** Identité d'un client YouTube. Valeurs copiées de yt-dlp 2026.12.12 (extractor/youtube/_base.py). */
    private class Client(
        val label: String,
        val headerName: String, // en-tête X-YouTube-Client-Name
        val clientName: String,
        val clientVersion: String,
        val userAgent: String,
        val extra: Map<String, Any>
    )

    private val ANDROID = Client(
        label = "android",
        headerName = "3",
        clientName = "ANDROID",
        clientVersion = "21.26.364",
        userAgent = "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip",
        extra = mapOf("androidSdkVersion" to 30, "osName" to "Android", "osVersion" to "11")
    )

    private val VISIONOS = Client(
        label = "visionos",
        headerName = "101",
        clientName = "VISIONOS",
        clientVersion = "1.02",
        userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 " +
            "(KHTML, like Gecko) Version/26.0 Safari/605.1.15",
        extra = mapOf(
            "deviceMake" to "Apple",
            "deviceModel" to "RealityDevice17,1",
            "osName" to "visionOS",
            "osVersion" to "26.5.23O471"
        )
    )

    /** Infos de la vidéo + adresse du flux (null si aucune adresse utilisable n'a été trouvée). */
    class Video(val info: SearchResult, val streamUrl: String?)

    /**
     * android (format 18) puis visionOS (audio). Si on sait déjà que la vidéo n'a pas de
     * format 18, visionOS directement. Renvoie null seulement si les deux requêtes ont échoué.
     * À appeler hors du thread principal (requêtes réseau bloquantes).
     */
    fun resolve(videoId: String): Video? {
        val order = if (YouTubeClients.isVisionos(videoId)) listOf(VISIONOS) else listOf(ANDROID, VISIONOS)
        var infoOnly: SearchResult? = null
        var androidHasNoFormat = false

        for (client in order) {
            val video = runCatching { fetch(videoId, client) }
                .onFailure { Log.w(TAG, "$videoId (${client.label}) : ${it.message}") }
                .getOrNull()
                ?: continue

            if (video.streamUrl != null) {
                // android a répondu sans format 18 : la vidéo en a vraiment besoin, on retient
                // visionOS (le téléchargement par yt-dlp ira aussi directement au bon client).
                if (client === VISIONOS && androidHasNoFormat) YouTubeClients.rememberVisionos(videoId)
                return video
            }
            if (client === ANDROID) androidHasNoFormat = true
            if (infoOnly == null) infoOnly = video.info
        }
        Log.i(TAG, "$videoId : pas d'adresse directe, passage par yt-dlp")
        return infoOnly?.let { Video(it, null) }
    }

    private fun fetch(videoId: String, client: Client): Video {
        // Corps de la requête : même contenu que celui de yt-dlp (_call_api / _generate_player_context)
        val clientJson = JSONObject()
            .put("clientName", client.clientName)
            .put("clientVersion", client.clientVersion)
            .put("userAgent", client.userAgent)
            .put("hl", "en")
            .put("timeZone", "UTC")
            .put("utcOffsetMinutes", 0)
        client.extra.forEach { (key, value) -> clientJson.put(key, value) }

        val body = JSONObject()
            .put("context", JSONObject().put("client", clientJson))
            .put("videoId", videoId)
            .put(
                "playbackContext",
                JSONObject().put(
                    "contentPlaybackContext",
                    JSONObject().put("html5Preference", "HTML5_PREF_WANTS")
                )
            )
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)

        val connection = (URL(PLAYER_API).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 6_000
            readTimeout = 8_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", client.userAgent)
            setRequestProperty("X-YouTube-Client-Name", client.headerName)
            setRequestProperty("X-YouTube-Client-Version", client.clientVersion)
            setRequestProperty("Origin", "https://www.youtube.com")
        }
        val raw = try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            check(code == 200) { "HTTP $code" }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }

        val json = JSONObject(raw)
        val playability = json.optJSONObject("playabilityStatus")
        val status = playability?.optString("status").orEmpty()
        check(status == "OK") { "YouTube répond $status : ${playability?.optString("reason").orEmpty()}" }

        val details = json.optJSONObject("videoDetails") ?: error("réponse sans videoDetails")
        // Même contrôle que yt-dlp : YouTube renvoie parfois une AUTRE vidéo quand il bloque
        check(details.optString("videoId") == videoId) { "réponse pour une autre vidéo" }

        val info = SearchResult(
            videoId = videoId,
            title = details.optString("title", "Titre inconnu"),
            uploader = details.optString("author", ""),
            thumbnailUrl = bestThumbnail(details) ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
            durationSeconds = details.optString("lengthSeconds", "0").toIntOrNull() ?: 0
        )

        // Pub avant la vidéo : YouTube peut refuser le flux pendant la durée de la pub (yt-dlp
        // attend alors). On ne prend pas ce risque ici : on laisse faire yt-dlp.
        val hasPreroll = raw.contains("AD_PLACEMENT_KIND_START") ||
            raw.contains("SLOT_TRIGGER_EVENT_BEFORE_CONTENT")
        val streamUrl = if (hasPreroll) null else pickStream(json.optJSONObject("streamingData"), client)

        if (streamUrl == null) {
            val reason = if (hasPreroll) "pub avant la vidéo, adresse ignorée" else "aucun format utilisable"
            Log.i(TAG, "$videoId (${client.label}) : $reason")
        }
        return Video(info, streamUrl)
    }

    private fun pickStream(streamingData: JSONObject?, client: Client): String? {
        if (streamingData == null) return null
        val muxed = streamingData.optJSONArray("formats").toObjectList()
        val adaptive = streamingData.optJSONArray("adaptiveFormats").toObjectList()

        val itag18 = muxed.firstOrNull { it.optInt("itag") == 18 }?.let { usableUrl(it) }
        // Sans PO Token, YouTube ne laisse au client android que le format 18 (comme dans yt-dlp)
        if (client === ANDROID) return itag18

        val audio = adaptive
            .filter { it.optString("mimeType").startsWith("audio/") && usableUrl(it) != null }
            // Vidéos avec plusieurs langues audio : la piste d'origine
            .filter { it.optJSONObject("audioTrack")?.optBoolean("audioIsDefault", true) ?: true }
            // Pistes "volume normalisé" (DRC) : à éviter quand il y a mieux
            .filterNot { it.optBoolean("isDrc", false) }
        val best = audio.filter { it.optString("mimeType").startsWith("audio/mp4") }
            .maxByOrNull { it.optLong("bitrate") }
            ?: audio.maxByOrNull { it.optLong("bitrate") }
        return best?.let { usableUrl(it) } ?: itag18
    }

    /** Adresse lisible telle quelle, sans JavaScript (sinon null, comme yt-dlp sans moteur JS). */
    private fun usableUrl(format: JSONObject): String? {
        val url = format.optString("url", "")
        if (!url.startsWith("http")) return null // adresse chiffrée (signatureCipher)
        if (N_PARAM.containsMatchIn(url)) return null // défi "n" à résoudre en JavaScript
        return url
    }

    private val N_PARAM = Regex("[?&]n=")

    private fun bestThumbnail(details: JSONObject): String? {
        val thumbnails = details.optJSONObject("thumbnail")?.optJSONArray("thumbnails") ?: return null
        if (thumbnails.length() == 0) return null
        return thumbnails.optJSONObject(thumbnails.length() - 1)?.optString("url")
            ?.takeIf { it.startsWith("http") }
    }

    private fun JSONArray?.toObjectList(): List<JSONObject> {
        val array = this ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }
}
