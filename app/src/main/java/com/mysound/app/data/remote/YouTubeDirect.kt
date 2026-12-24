package com.mysound.app.data.remote

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.Reader
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.ceil

/**
 * Demande DIRECTE à YouTube de l'adresse du flux d'une vidéo, sans yt-dlp.
 *
 * yt-dlp doit démarrer un programme Python complet à chaque fois (~7 s sur téléphone). Ici on
 * refait en Kotlin, et en gardant ce qui peut l'être, exactement ce que fait yt-dlp :
 *  1. "session visiteur" : yt-dlp lit la page de la vidéo, ce qui donne un identifiant de
 *     visiteur (VISITOR_DATA) et des cookies. Sans eux, YouTube répond "Sign in to confirm
 *     you're not a bot". On les garde 30 min : les écoutes suivantes n'ont pas à relire de page.
 *  2. requête à l'API "player" de YouTube avec l'identité visionOS (celle que yt-dlp utilise
 *     sans moteur JavaScript rapide) : titre, chaîne, durée, miniature et adresse de l'audio.
 *     Secours : ios_producer (audio seul aussi), puis android (format 18 seulement).
 *     Chaque adresse est vérifiée avant d'être donnée au lecteur (YouTubeStream.isReadable) :
 *     depuis mi-décembre 2026, YouTube en refuse une partie à visionOS.
 *  3. pub avant la vidéo : YouTube refuse l'adresse tant que la durée de la pub n'est pas
 *     écoulée. On calcule cette durée comme yt-dlp ; l'appelant attend juste ce qu'il faut.
 *
 * Si ça échoue, on renvoie null et l'appli passe par yt-dlp. Les valeurs ci-dessous viennent
 * de yt-dlp 2026.12.12 (extractor/youtube/_base.py) : yt-dlp se met à jour tout seul, pas
 * elles. Si YouTube les rend obsolètes, le secours yt-dlp prend le relais (plus lent).
 */
object YouTubeDirect {

    private const val TAG = "YouTubeDirect"
    private const val PLAYER_API = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
    private const val SESSION_TTL_MS = 30 * 60 * 1000L

    // En-têtes de yt-dlp pour la lecture de la page (utils/networking.py : std_headers)
    private const val WEB_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/153.0.0.0 Safari/537.36"

    // Cookies posés d'office par yt-dlp (_initialize_consent / _initialize_pref) : SOCS évite
    // la page de consentement (Europe), PREF fixe la langue et le fuseau.
    private const val BASE_COOKIES = "SOCS=CAI; PREF=hl=en&tz=UTC"

    private val VISITOR_DATA = Regex("\"VISITOR_DATA\"\\s*:\\s*\"([^\"]+)\"")
    private val VISITOR_DATA_ALT = Regex("\"visitorData\"\\s*:\\s*\"([^\"]+)\"")

    /** Identité d'un client YouTube (valeurs de yt-dlp 2026.12.12). */
    private class Client(
        val label: String,
        val headerName: String, // en-tête X-YouTube-Client-Name
        val clientName: String,
        val clientVersion: String,
        val userAgent: String,
        val extra: Map<String, Any>
    )

    private val VISIONOS = Client(
        label = "visionos",
        headerName = "101",
        clientName = "VISIONOS",
        clientVersion = "1.02",
        userAgent = YouTubeStream.UA_VISIONOS,
        extra = mapOf(
            "deviceMake" to "Apple",
            "deviceModel" to "RealityDevice17,1",
            "osName" to "visionOS",
            "osVersion" to "26.5.23O471"
        )
    )

    private val IOS_PRODUCER = Client(
        label = "ios_producer",
        headerName = "92",
        clientName = "IOS_PRODUCER",
        clientVersion = "0.147.945",
        userAgent = YouTubeStream.UA_IOS_PRODUCER,
        extra = mapOf(
            "deviceMake" to "Apple",
            "deviceModel" to "iPhone16,2",
            "osName" to "iPhone",
            "osVersion" to "18.3.2.22D82"
        )
    )

    private val ANDROID = Client(
        label = "android",
        headerName = "3",
        clientName = "ANDROID",
        clientVersion = "21.26.364",
        userAgent = YouTubeStream.UA_ANDROID,
        extra = mapOf("androidSdkVersion" to 30, "osName" to "Android", "osVersion" to "11")
    )

    /** Identifiant de visiteur + cookies obtenus en lisant une page YouTube. */
    private class Session(val visitorData: String, val cookies: String, val createdAt: Long)

    @Volatile
    private var session: Session? = null

    // Dernier échec de création de session : inutile de relire une page dans la foulée
    @Volatile
    private var sessionFailedAt = 0L

    /**
     * Infos de la vidéo + adresse du flux (null si aucune adresse utilisable) + moment (horloge
     * System.currentTimeMillis) à partir duquel YouTube accepte cette adresse (pub avant la vidéo).
     */
    class Video(val info: SearchResult, val streamUrl: String?, val availableAtMs: Long)

    /**
     * visionOS, ios_producer, puis android (ios_producer d'abord si YouTube vient de refuser une
     * adresse visionOS). Renvoie la première adresse que YouTube accepte tout de suite ; s'il n'y
     * en a pas, celle dont la pub est la plus courte. Renvoie null seulement si rien n'a marché
     * (l'appli passe alors par yt-dlp). À appeler hors du thread principal (requêtes bloquantes).
     */
    fun resolve(videoId: String): Video? {
        val clients = if (YouTubeClients.isVisionOsRefused()) listOf(IOS_PRODUCER, VISIONOS, ANDROID)
                      else listOf(VISIONOS, IOS_PRODUCER, ANDROID)
        var infoOnly: SearchResult? = null
        var afterAd: Video? = null
        for (client in clients) {
            val video = fetchWithSession(videoId, client) ?: continue
            if (infoOnly == null) infoOnly = video.info
            val url = video.streamUrl
            if (url == null) {
                ListeningReport.add("direct ${client.label} : aucun format")
                continue
            }
            if (video.availableAtMs > System.currentTimeMillis()) {
                // Adresse refusée tant que la pub n'est pas finie : impossible à vérifier maintenant
                ListeningReport.add("direct ${client.label} : pub à attendre")
                if (afterAd == null || video.availableAtMs < afterAd.availableAtMs) afterAd = video
                continue
            }
            if (YouTubeStream.isReadable(url)) {
                ListeningReport.add("direct ${client.label} : OK")
                return video
            }
        }
        if (afterAd != null) return afterAd
        Log.i(TAG, "$videoId : pas d'adresse directe, passage par yt-dlp")
        return infoOnly?.let { Video(it, null, 0L) }
    }

    /** Requête avec la session en cours ; si YouTube la refuse (anti-robot), UNE fois avec une session neuve. */
    private fun fetchWithSession(videoId: String, client: Client): Video? {
        val current = session?.takeIf { System.currentTimeMillis() - it.createdAt < SESSION_TTL_MS }
        val first = current ?: newSession(videoId) ?: return null
        try {
            return fetch(videoId, client, first)
        } catch (e: Exception) {
            report(client, e)
            if (current == null || !isBotCheck(e)) return null
        }
        // La session gardée en mémoire n'est plus acceptée : on en crée une neuve et on réessaie
        val fresh = newSession(videoId) ?: return null
        return try {
            fetch(videoId, client, fresh)
        } catch (e: Exception) {
            report(client, e)
            null
        }
    }

    private fun report(client: Client, e: Exception) {
        Log.w(TAG, "${client.label} : ${e.message}")
        ListeningReport.add("direct ${client.label} : refusé (${e.message.orEmpty().take(120)})")
    }

    private fun isBotCheck(e: Exception): Boolean {
        val message = e.message.orEmpty()
        return "LOGIN_REQUIRED" in message || "not a bot" in message
    }

    /** Lit la page de la vidéo comme yt-dlp, pour obtenir identifiant de visiteur + cookies. */
    private fun newSession(videoId: String): Session? {
        if (System.currentTimeMillis() - sessionFailedAt < 30_000L) return null
        val pageUrl = "https://www.youtube.com/watch?v=$videoId&bpctr=9999999999&has_verified=1"
        val connection = (URL(pageUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 6_000
            readTimeout = 8_000
            setRequestProperty("User-Agent", WEB_USER_AGENT)
            setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            setRequestProperty("Accept-Language", "en-us,en;q=0.5")
            setRequestProperty("Sec-Fetch-Mode", "navigate")
            setRequestProperty("Cookie", BASE_COOKIES)
        }
        return try {
            val code = connection.responseCode
            check(code == 200) { "page vidéo : HTTP $code" }
            val pageCookies = connection.headerFields.entries
                .filter { it.key.equals("Set-Cookie", ignoreCase = true) }
                .flatMap { it.value }
                .map { it.substringBefore(';').trim() }
                .filter { it.contains('=') }
            val visitorData = connection.inputStream.bufferedReader().use { findVisitorData(it) }
                ?: error("identifiant de visiteur introuvable dans la page")
            val cookies = (listOf(BASE_COOKIES) + pageCookies).joinToString("; ")
            Session(visitorData, cookies, System.currentTimeMillis()).also { session = it }
        } catch (e: Exception) {
            sessionFailedAt = System.currentTimeMillis()
            Log.w(TAG, "session visiteur impossible : ${e.message}")
            ListeningReport.add("session visiteur impossible (${e.message.orEmpty().take(120)})")
            null
        } finally {
            connection.disconnect()
        }
    }

    /** Lit la page par morceaux et s'arrête dès que l'identifiant de visiteur est trouvé. */
    private fun findVisitorData(reader: Reader): String? {
        val page = StringBuilder()
        val buffer = CharArray(32 * 1024)
        while (page.length < 4_000_000) {
            val read = reader.read(buffer)
            if (read < 0) break
            // On ne recherche que dans la fin (nouveau morceau + un peu avant, si l'identifiant
            // est à cheval sur deux morceaux), pas dans toute la page à chaque fois
            val searchFrom = maxOf(0, page.length - 200)
            page.append(buffer, 0, read)
            VISITOR_DATA.find(page, searchFrom)?.let { return it.groupValues[1] }
        }
        return VISITOR_DATA_ALT.find(page)?.groupValues?.get(1)
    }

    private fun fetch(videoId: String, client: Client, session: Session): Video {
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
            setRequestProperty("X-Goog-Visitor-Id", session.visitorData)
            setRequestProperty("Cookie", session.cookies)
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
        val streamUrl = pickStream(json.optJSONObject("streamingData"), client)
        val adWaitSeconds = prerollWaitSeconds(json)
        val availableAtMs = if (adWaitSeconds > 0) System.currentTimeMillis() + adWaitSeconds * 1000L else 0L

        if (streamUrl == null) Log.i(TAG, "$videoId (${client.label}) : aucun format utilisable")
        return Video(info, streamUrl, availableAtMs)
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

    /** Adresse lisible telle quelle, sans JavaScript (sinon null, comme yt-dlp). */
    private fun usableUrl(format: JSONObject): String? {
        val url = format.optString("url", "")
        if (!url.startsWith("http")) return null // adresse chiffrée (signatureCipher)
        if (N_PARAM.containsMatchIn(url)) return null // défi "n" à résoudre en JavaScript
        return url
    }

    private val N_PARAM = Regex("[?&]n=")

    /**
     * Durée (s) de la pub avant la vidéo, calculée comme yt-dlp (_get_available_at_timestamp) :
     * durée de chaque pub de début (ou délai avant de pouvoir la passer), additionnées.
     */
    private fun prerollWaitSeconds(json: JSONObject): Int {
        var total = 0.0

        fun addAd(renderingContent: JSONObject?) {
            val ad = renderingContent?.optJSONObject("instreamVideoAdRenderer") ?: return
            var duration: Double? = LENGTH_SECONDS.find(ad.optString("playerVars", ""))
                ?.groupValues?.get(1)?.toDoubleOrNull()
            if (ad.has("skipOffsetMilliseconds")) {
                duration = ad.optDouble("skipOffsetMilliseconds", 0.0) / 1000.0
            }
            if (duration != null) total += duration
        }

        json.optJSONArray("adPlacements").toObjectList().forEach { placement ->
            val renderer = placement.optJSONObject("adPlacementRenderer") ?: return@forEach
            val kind = renderer.optJSONObject("config")?.optJSONObject("adPlacementConfig")
                ?.optString("kind")
            if (kind == "AD_PLACEMENT_KIND_START") addAd(renderer.optJSONObject("renderer"))
        }
        json.optJSONArray("adSlots").toObjectList().forEach { slot ->
            val renderer = slot.optJSONObject("adSlotRenderer") ?: return@forEach
            val trigger = renderer.optJSONObject("adSlotMetadata")?.optString("triggerEvent")
            if (trigger != "SLOT_TRIGGER_EVENT_BEFORE_CONTENT") return@forEach
            val content = renderer.optJSONObject("fulfillmentContent")
                ?.optJSONObject("fulfilledLayout")
                ?.optJSONObject("playerBytesAdLayoutRenderer")
                ?.optJSONObject("renderingContent")
                ?: return@forEach
            addAd(content)
            content.optJSONObject("playerBytesSequentialLayoutRenderer")
                ?.optJSONArray("sequentialLayouts").toObjectList()
                .forEach { layout ->
                    addAd(
                        layout.optJSONObject("playerBytesAdLayoutRenderer")
                            ?.optJSONObject("renderingContent")
                    )
                }
        }
        return ceil(total).toInt()
    }

    private val LENGTH_SECONDS = Regex("(?:^|&)length_seconds=(\\d+)")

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
