package com.mysound.app.data.remote

import com.mysound.app.MySoundApplication
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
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
     *  1. Requête directe à YouTube (YouTubeDirect) : ~1 s au lieu de ~10-15 s avec yt-dlp.
     *  2. Si elle échoue, ou si [allowDirect] est faux (le lecteur n'a pas pu lire l'adresse
     *     directe) : yt-dlp, exactement comme avant :
     *     - -g : yt-dlp n'affiche que l'URL (pas de JSON complet à produire/parser) ;
     *     - m4a (AAC) en priorité : lu nativement par ExoPlayer, avance rapide fiable ;
     *     - client "android", visionOS en secours si YouTube ne donne aucun format à android
     *       (voir YouTubeClients).
     */
    suspend fun getStreamUrl(videoId: String, allowDirect: Boolean = true): String =
        withContext(Dispatchers.IO) {
            if (allowDirect) {
                YouTubeDirect.resolve(videoId)?.streamUrl?.let { return@withContext it }
            }

            val initOk = app.initializationDeferred.await()
            check(initOk) { "yt-dlp non initialisé" }

            YouTubeClients.withFallback(videoId) { clients ->
                val request = YoutubeDLRequest("https://www.youtube.com/watch?v=$videoId")
                request.addOption("-f", "bestaudio[ext=m4a]/bestaudio/best")
                request.addOption("-g")
                request.addOption("--no-playlist")
                request.addOption("--no-warnings")
                request.addOption("--socket-timeout", "10")
                request.addOption("--extractor-args", clients)

                val response = YoutubeDL.getInstance().execute(request)
                response.out.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.startsWith("http") }
                    ?: error("Aucune adresse de flux trouvée")
            }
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
                return@withContext VideoInfo(direct.info, direct.streamUrl)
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
        request.addOption("--extractor-args", YouTubeClients.VISIONOS)

        val response = YoutubeDL.getInstance().execute(request)
        val json = JSONObject(
            response.out.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("{") }
                ?: error("Réponse vide de yt-dlp")
        )
        val streamUrl = json.optString("url", "").takeIf { it.startsWith("http") }
        if (streamUrl != null) YouTubeClients.rememberVisionos(videoId)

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
