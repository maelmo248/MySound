package com.mysound.app.data.youtube

import android.content.Context
import com.mysound.app.data.remote.SearchResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Tout ce que l'appli demande à YouTube passe par ici, et tout passe par yt-dlp.
 *
 * Il ne doit y avoir NULLE PART dans l'appli quelque chose de propre au fonctionnement interne de
 * YouTube (client, version, adresse d'API, en-tête…) : ça casserait au prochain changement. yt-dlp
 * s'en occupe, et il se met à jour tout seul.
 */
class YouTube(context: Context) {

    private val files = EngineFiles(context)
    private val engine = YtDlpEngine(files)
    private val updater = YtDlpUpdater(context, files)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val updateStatus: StateFlow<YtDlpUpdater.Status> = updater.status

    private val preparation = scope.launch(start = CoroutineStart.LAZY) {
        try {
            val isFirstTime = files.prepare()
            // Une vieille version n'a presque aucune chance de marcher : on la remplace d'abord
            if ((files.current?.ageInDays() ?: 0) > OLD_VERSION_DAYS && (isFirstTime || updater.isDue())) {
                withTimeoutOrNull(FIRST_UPDATE_TIMEOUT_MS) { updater.update() }
            }
        } catch (e: IOException) {
            EngineLog.add("préparation du moteur impossible : ${e.message}")
        }
        warmUpQuietly()
    }

    /** Au démarrage de l'appli : tout préparer (une seule fois) pour que la première demande soit rapide. */
    suspend fun prepare() {
        preparation.join()
        updateIfDue()
    }

    /** Bouton « Vérifier maintenant » des Paramètres. */
    fun updateNow() {
        scope.launch { if (updater.update()) warmUpQuietly() }
    }

    private fun updateIfDue() {
        if (updater.isDue()) updateNow()
    }

    // Démarre (ou redémarre après une mise à jour) le moteur sans attendre la prochaine demande
    private suspend fun warmUpQuietly() {
        try {
            engine.warmUp()
        } catch (e: IOException) {
            EngineLog.add("démarrage du moteur impossible : ${e.message}")
        }
        updater.refreshVersion()
    }

    // ---------------------------------------------------------------------------- demandes

    suspend fun search(query: String, limit: Int = 15): List<SearchResult> =
        list("ytsearch$limit:$query", limit)

    suspend fun playlist(url: String, limit: Int): List<SearchResult> = list(url, limit)

    private suspend fun list(url: String, limit: Int): List<SearchResult> {
        val entries = ask("list", mapOf("url" to url, "limit" to limit), LIST_SILENCE_MS).getJSONArray("entries")
        return (0 until entries.length()).map { entries.getJSONObject(it).toSearchResult() }
    }

    /** Titre, chaîne, image et durée d'une vidéo (répertoriée ou non) ouverte par son lien. */
    suspend fun video(videoId: String): SearchResult =
        ask("info", mapOf("url" to YouTubeLinks.watchUrl(videoId)), VIDEO_SILENCE_MS).toSearchResult()

    /**
     * Télécharge l'audio de [url] dans un fichier dont le chemin commence par [output].
     * [onFile] donne le fichier dès qu'il commence à se remplir (il peut être lu tout de suite), et
     * une nouvelle fois si une autre méthode repart de zéro. [urgent] : passe avant les autres.
     */
    suspend fun fetchAudio(
        url: String,
        output: File,
        urgent: Boolean,
        onFile: (File) -> Unit,
        onProgress: (Float) -> Unit
    ): File {
        val values = mapOf("url" to url, "out" to output.path, "urgent" to urgent)
        val result = ask("fetch", values, VIDEO_SILENCE_MS) { event ->
            when (event.getString("event")) {
                "file" -> onFile(File(event.getString("path")))
                "progress" -> onProgress(event.getDouble("percent").toFloat())
            }
        }
        return File(result.getString("path"))
    }

    private suspend fun ask(
        command: String,
        values: Map<String, Any>,
        maxSilenceMs: Long,
        onEvent: (JSONObject) -> Unit = {}
    ): JSONObject {
        prepare()
        val version = files.current
        return try {
            engine.ask(command, values, maxSilenceMs, onEvent)
        } catch (e: EngineException) {
            // YouTube a changé quelque chose ? On cherche la correction et on réessaie aussitôt
            if (!e.kind.mayBeFixedByUpdate || !updater.repair(version)) throw e
            engine.ask(command, values, maxSilenceMs, onEvent)
        }
    }

    private fun JSONObject.toSearchResult() = SearchResult(
        videoId = getString("videoId"),
        title = getString("title"),
        uploader = getString("uploader"),
        thumbnailUrl = if (isNull("thumbnail")) null else getString("thumbnail"),
        durationSeconds = getInt("duration")
    )

    private companion object {
        const val OLD_VERSION_DAYS = 60L
        const val FIRST_UPDATE_TIMEOUT_MS = 60_000L
        const val LIST_SILENCE_MS = 60_000L

        // Large : la méthode complète étudie parfois le lecteur de YouTube, sans rien dire entre-temps
        const val VIDEO_SILENCE_MS = 180_000L
    }
}
