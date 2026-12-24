package com.mysound.app.data.remote

import com.mysound.app.MySoundApplication
import com.mysound.app.util.SlowListeningNotice
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class YtDlpRepository(private val app: MySoundApplication) {

    suspend fun search(query: String, maxResults: Int = 15): List<SearchResult> =
        withContext(Dispatchers.IO) {
            app.initializationDeferred.await()

            val request = YoutubeDLRequest("ytsearch$maxResults:$query")
            // --flat-playlist : lit juste la page de résultats, sans ouvrir chaque vidéo
            request.addOption("--flat-playlist")
            request.addOption("--dump-single-json")
            request.addOption("--no-warnings")
            request.addOption("--socket-timeout", "15")
            // Astuce perf : le client "android" évite certains ralentissements de résolution
            request.addOption("--extractor-args", "youtube:player_client=android")

            val response = YoutubeDL.getInstance().execute(request)

            val root = runCatching { JSONObject(response.out) }.getOrNull()
                ?: return@withContext emptyList()
            val entries = root.optJSONArray("entries") ?: return@withContext emptyList()

            (0 until entries.length()).mapNotNull { i ->
                runCatching {
                    val json = entries.getJSONObject(i)
                    SearchResult(
                        videoId = json.getString("id"),
                        title = json.optString("title", "Titre inconnu"),
                        uploader = json.optString(
                            "uploader",
                            json.optString("channel", "")
                        ),
                        thumbnailUrl = extractBestThumbnail(json),
                        durationSeconds = json.optDouble("duration", 0.0).toInt()
                    )
                }.getOrNull()
            }
        }

    /**
     * Récupère l'adresse DIRECTE du flux audio d'une vidéo, sans rien télécharger, pour
     * l'écouter en streaming.
     *  1. Requête directe à YouTube (YouTubeDirect) : ~1 s au lieu de ~7-15 s avec yt-dlp.
     *  2. Si elle échoue, ou si [allowDirect] est faux (le lecteur n'a pas pu lire l'adresse
     *     directe) : yt-dlp, avec ses clients de secours (voir YouTubeClients) ; m4a (AAC) en
     *     priorité, lu nativement par ExoPlayer.
     * Pub avant la vidéo : YouTube refuse l'adresse tant que la durée de la pub n'est pas
     * écoulée. On attend juste ce qu'il faut avant de la donner au lecteur (sinon il se fait
     * refuser, et tout est à refaire).
     */
    suspend fun getStreamUrl(videoId: String, allowDirect: Boolean = true): String =
        withContext(Dispatchers.IO) {
            if (allowDirect) {
                val direct = YouTubeDirect.resolve(videoId)
                val directUrl = direct?.streamUrl
                if (directUrl != null) {
                    val availableAtMs = direct?.availableAtMs ?: 0L
                    if (availableAtMs <= System.currentTimeMillis()) return@withContext directUrl
                    // Pub avant la vidéo : l'adresse n'a pas encore pu être vérifiée
                    waitUntilAvailable(availableAtMs)
                    if (YouTubeStream.isReadable(directUrl)) return@withContext directUrl
                }
            }

            val initOk = app.initializationDeferred.await()
            check(initOk) { "yt-dlp non initialisé" }

            val url = YouTubeClients.withFallback(videoId) { clients ->
                val request = YoutubeDLRequest("https://www.youtube.com/watch?v=$videoId")
                request.addOption("-f", "bestaudio[ext=m4a]/bestaudio/best")
                // Une ligne "<disponible à partir de (s, 0 = tout de suite)> <adresse>"
                // (--print n'affiche que ça et ne télécharge rien)
                request.addOption("--print", "%(available_at|0)s %(url)s")
                request.addOption("--no-playlist")
                request.addOption("--no-warnings")
                request.addOption("--socket-timeout", "10")
                request.addOption("--extractor-args", clients)

                val response = YoutubeDL.getInstance().execute(request)
                val line = response.out.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.contains("http") }
                    ?: error("Aucune adresse de flux trouvée")
                val streamUrl = line.substringAfter(' ').trim()
                check(streamUrl.startsWith("http")) { "Aucune adresse de flux trouvée" }
                val availableAt = line.substringBefore(' ').toDoubleOrNull()?.toLong() ?: 0L
                waitUntilAvailable(availableAt * 1000L)
                // Adresse refusée : withFallback passe au client suivant
                check(YouTubeStream.isReadable(streamUrl)) { "HTTP Error 403 : adresse refusée par YouTube" }
                streamUrl
            }
            ListeningReport.add("yt-dlp : OK")
            // On n'arrive ici que si l'écoute rapide n'a pas marché (requête directe sans
            // résultat, ou adresse refusée par le lecteur) alors que yt-dlp, lui, a réussi :
            // YouTube a sans doute changé quelque chose (voir MAINTENANCE_ECOUTE.md).
            SlowListeningNotice.onSlowListen(app)
            url
        }

    /** Attend, si besoin, que YouTube accepte l'adresse (pub avant la vidéo). */
    private suspend fun waitUntilAvailable(availableAtMs: Long) {
        val waitMs = availableAtMs - System.currentTimeMillis()
        if (waitMs > 0) delay(waitMs)
    }

    suspend fun getPlaylistTracks(playlistUrl: String, maxResults: Int = 10): List<SearchResult> =
        withContext(Dispatchers.IO) {
            app.initializationDeferred.await()

            val request = YoutubeDLRequest(playlistUrl)
            request.addOption("--flat-playlist")
            request.addOption("--dump-single-json")
            request.addOption("--playlist-end", maxResults.toString())
            request.addOption("--no-warnings")
            request.addOption("--socket-timeout", "15")
            request.addOption("--extractor-args", "youtube:player_client=android")

            val response = YoutubeDL.getInstance().execute(request)

            val root = runCatching { JSONObject(response.out) }.getOrNull()
                ?: return@withContext emptyList()
            val entries = root.optJSONArray("entries") ?: return@withContext emptyList()

            val limit = minOf(entries.length(), maxResults)
            (0 until limit).mapNotNull { i ->
                runCatching {
                    val json = entries.getJSONObject(i)
                    SearchResult(
                        videoId = json.getString("id"),
                        title = json.optString("title", "Titre inconnu"),
                        uploader = json.optString(
                            "uploader",
                            json.optString("channel", "")
                        ),
                        thumbnailUrl = extractBestThumbnail(json),
                        durationSeconds = json.optDouble("duration", 0.0).toInt()
                    )
                }.getOrNull()
            }
        }

    /**
     * Vidéo ouverte par son lien (répertoriée OU non répertoriée : une vidéo non répertoriée
     * n'apparaît jamais dans une recherche, mais reste accessible par son lien).
     *
     * 1. Requête directe à YouTube (YouTubeDirect) : infos (titre, chaîne, miniature, durée)
     *    ET adresse du flux en ~1 s ; l'écoute qui suit est instantanée (adresse mise en cache
     *    par le lecteur).
     * 2. Sinon UN appel yt-dlp (client visionOS) qui donne les infos et l'adresse.
     * 3. Sinon infos via oEmbed (API publique de YouTube), sinon résultat minimal, pour pouvoir
     *    quand même tenter l'écoute ou le téléchargement.
     */
    suspend fun getVideoInfo(videoId: String): VideoInfo =
        withContext(Dispatchers.IO) {
            YouTubeDirect.resolve(videoId)?.let { direct ->
                // Adresse gardée pour l'écoute seulement si elle est utilisable tout de suite
                // (sinon l'écoute la redemandera et attendra la fin de la pub)
                val usableNow = direct.availableAtMs <= System.currentTimeMillis()
                return@withContext VideoInfo(direct.info, direct.streamUrl?.takeIf { usableNow })
            }
            runCatching { getVideoInfoWithYtDlp(videoId) }
                .onFailure { Log.w(TAG, "yt-dlp n'a pas pu lire la vidéo $videoId", it) }
                .getOrNull()
                ?: runCatching { VideoInfo(getVideoInfoWithOEmbed(videoId), streamUrl = null) }
                    .onFailure { Log.w(TAG, "oEmbed n'a pas pu lire la vidéo $videoId", it) }
                    .getOrNull()
                ?: VideoInfo(
                    SearchResult(
                        videoId = videoId,
                        title = "Vidéo YouTube ($videoId)",
                        uploader = "",
                        thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                        durationSeconds = 0
                    ),
                    streamUrl = null
                )
        }

    private suspend fun getVideoInfoWithYtDlp(videoId: String): VideoInfo {
        val initOk = app.initializationDeferred.await()
        check(initOk) { "yt-dlp non initialisé" }

        val request = YoutubeDLRequest("https://www.youtube.com/watch?v=$videoId")
        request.addOption("--dump-single-json") // infos + format choisi (dont son adresse "url")
        request.addOption("--skip-download")
        request.addOption("-f", "bestaudio[ext=m4a]/bestaudio/best")
        // Sans format disponible, on veut quand même les infos (au lieu d'une erreur)
        request.addOption("--ignore-no-formats-error")
        request.addOption("--no-playlist")
        request.addOption("--no-warnings")
        request.addOption("--socket-timeout", "10")
        request.addOption("--extractor-args", YouTubeClients.preferred())

        val response = YoutubeDL.getInstance().execute(request)
        val json = JSONObject(
            response.out.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") }
                ?: error("Réponse vide de yt-dlp")
        )
        // Adresse gardée seulement si elle est utilisable tout de suite (pas de pub à attendre)
        val availableAtMs = json.optLong("available_at", 0L) * 1000L
        val streamUrl = json.optString("url", "")
            .takeIf { it.startsWith("http") && availableAtMs <= System.currentTimeMillis() }

        return VideoInfo(
            SearchResult(
                videoId = videoId,
                title = json.optString("title", "Titre inconnu"),
                uploader = json.optString("uploader", json.optString("channel", "")),
                thumbnailUrl = extractBestThumbnail(json)
                    ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
                durationSeconds = json.optDouble("duration", 0.0).toInt()
            ),
            streamUrl = streamUrl
        )
    }

    /** API publique "oEmbed" de YouTube (marche aussi pour les vidéos non répertoriées). */
    private fun getVideoInfoWithOEmbed(videoId: String): SearchResult {
        val videoUrl = URLEncoder.encode("https://www.youtube.com/watch?v=$videoId", "UTF-8")
        val connection = (URL("https://www.youtube.com/oembed?url=$videoUrl&format=json")
            .openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
        }
        try {
            check(connection.responseCode == 200) { "oEmbed : code ${connection.responseCode}" }
            val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
            return SearchResult(
                videoId = videoId,
                title = json.optString("title", "Titre inconnu"),
                uploader = json.optString("author_name", ""),
                thumbnailUrl = json.optString("thumbnail_url", "")
                    .ifBlank { "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" },
                durationSeconds = 0 // oEmbed ne donne pas la durée (le lecteur la trouvera)
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun extractBestThumbnail(json: JSONObject): String? {
        json.optString("thumbnail", "").takeIf { it.isNotBlank() }?.let { return it }
        val thumbnails = json.optJSONArray("thumbnails") ?: return null
        if (thumbnails.length() == 0) return null
        return thumbnails.getJSONObject(thumbnails.length() - 1).optString("url", null)
    }

    companion object {
        private const val TAG = "YtDlpRepository"
        private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

        /**
         * Si [input] est un lien YouTube, renvoie le videoId (11 caractères), sinon null.
         * Gère : youtube.com/watch?v=, m.youtube.com, music.youtube.com, youtu.be/,
         * /shorts/, /embed/, /live/, /v/ (avec ou sans https://, avec ou sans &list=, &t=...).
         */
        fun extractVideoId(input: String): String? {
            val text = input.trim()
            if (text.isEmpty() || text.contains(' ')) return null
            val withScheme = if (text.startsWith("http://") || text.startsWith("https://")) text
                             else "https://$text"
            val uri = runCatching { java.net.URI(withScheme) }.getOrNull() ?: return null
            val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
            val segments = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }

            val candidate = when {
                host == "youtu.be" -> segments.firstOrNull()
                host == "youtube.com" || host.endsWith(".youtube.com") ||
                    host == "youtube-nocookie.com" -> when {
                    segments.firstOrNull() == "watch" ->
                        uri.rawQuery.orEmpty().split('&')
                            .map { it.split('=', limit = 2) }
                            .firstOrNull { it.size == 2 && it[0] == "v" }?.get(1)
                    segments.size >= 2 && segments[0] in setOf("shorts", "embed", "live", "v") ->
                        segments[1]
                    else -> null
                }
                else -> null
            }
            return candidate?.takeIf { VIDEO_ID_REGEX.matches(it) }
        }
    }
}
