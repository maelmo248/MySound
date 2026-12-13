package com.mysound.app.data.remote

import com.mysound.app.MySoundApplication
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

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
     * l'écouter en streaming. Volontairement minimaliste pour être le plus rapide possible :
     *  - -g : yt-dlp n'affiche que l'URL (pas de JSON complet à produire/parser) ;
     *  - m4a (AAC) en priorité : lu nativement par ExoPlayer, avance rapide fiable ;
     *  - client "android" : le même que pour la recherche et le téléchargement.
     */
    suspend fun getStreamUrl(videoId: String): String =
        withContext(Dispatchers.IO) {
            val initOk = app.initializationDeferred.await()
            check(initOk) { "yt-dlp non initialisé" }

            val request = YoutubeDLRequest("https://www.youtube.com/watch?v=$videoId")
            request.addOption("-f", "bestaudio[ext=m4a]/bestaudio/best")
            request.addOption("-g")
            request.addOption("--no-playlist")
            request.addOption("--no-warnings")
            request.addOption("--socket-timeout", "10")
            request.addOption("--extractor-args", "youtube:player_client=android")

            val response = YoutubeDL.getInstance().execute(request)
            response.out.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("http") }
                ?: error("Aucune adresse de flux trouvée")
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
     * Infos d'UNE vidéo à partir de son videoId : marche aussi pour les vidéos NON
     * RÉPERTORIÉES, qui n'apparaissent jamais dans une recherche YouTube mais restent
     * accessibles par leur lien. Rien n'est téléchargé ici (--skip-download).
     */
    suspend fun getVideoInfo(videoId: String): SearchResult =
        withContext(Dispatchers.IO) {
            val initOk = app.initializationDeferred.await()
            check(initOk) { "yt-dlp non initialisé" }

            val request = YoutubeDLRequest("https://www.youtube.com/watch?v=$videoId")
            request.addOption("--dump-single-json")
            request.addOption("--skip-download")
            request.addOption("--no-playlist")
            request.addOption("--no-warnings")
            request.addOption("--socket-timeout", "15")
            request.addOption("--extractor-args", "youtube:player_client=android")

            val response = YoutubeDL.getInstance().execute(request)
            val json = JSONObject(response.out)
            SearchResult(
                videoId = json.optString("id", videoId),
                title = json.optString("title", "Titre inconnu"),
                uploader = json.optString("uploader", json.optString("channel", "")),
                thumbnailUrl = extractBestThumbnail(json),
                durationSeconds = json.optDouble("duration", 0.0).toInt()
            )
        }

    companion object {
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

    private fun extractBestThumbnail(json: JSONObject): String? {
        json.optString("thumbnail", "").takeIf { it.isNotBlank() }?.let { return it }
        val thumbnails = json.optJSONArray("thumbnails") ?: return null
        if (thumbnails.length() == 0) return null
        return thumbnails.getJSONObject(thumbnails.length() - 1).optString("url", null)
    }
}