package com.mysound.app.data.remote

import android.util.Log
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

/**
 * Choix du "client" YouTube utilisé par yt-dlp pour l'écoute et le téléchargement.
 *
 * - VISIONOS (en premier) : c'est le client que yt-dlp utilise lui-même quand il n'y a pas de
 *   moteur JavaScript rapide (cas d'Android). Il donne l'audio seul (m4a) sans "PO Token".
 *   Depuis mi-décembre 2026, YouTube refuse (403) une partie de ses adresses.
 * - IOS_PRODUCER (1er secours) : ni PO Token ni JavaScript non plus, audio seul en m4a. C'est le
 *   secours de yt-dlp lui-même quand visionOS n'a pas la vidéo (vidéos "pour enfants").
 * - ANDROID (2e secours) : client d'origine de l'appli. Sans PO Token, YouTube ne lui laisse que
 *   le format 18 (vidéo 360p + son), et depuis fin 2026 il ne le donne plus pour la plupart
 *   des clips ("Requested format is not available").
 *
 * On ne passe au client suivant QUE si le précédent n'a trouvé aucun format, bute sur la
 * vérification anti-robot ou voit son adresse refusée : une erreur réseau, une vidéo privée...
 * s'affichent aussi vite qu'avant. Le client qui a marché pour une vidéo est retenu (le temps
 * que l'appli est ouverte).
 */
object YouTubeClients {

    private const val TAG = "YouTubeClients"

    const val VISIONOS = "youtube:player_client=visionos"
    const val IOS_PRODUCER = "youtube:player_client=ios_producer"
    const val ANDROID = "youtube:player_client=android"

    // Après un refus, visionOS passe en 2e position pendant ce temps : inutile de perdre
    // plusieurs secondes à chaque musique si YouTube le refuse à ce téléphone.
    private const val REFUSED_TTL_MS = 60 * 60 * 1000L

    @Volatile
    private var visionOsRefusedAt = 0L

    // videoId -> client qui a marché, quand ce n'était pas le premier essayé
    private val workingClient = ConcurrentHashMap<String, String>()

    /** YouTube vient de refuser une adresse visionOS (403). */
    fun onVisionOsRefused() {
        visionOsRefusedAt = System.currentTimeMillis()
    }

    fun isVisionOsRefused(): Boolean =
        System.currentTimeMillis() - visionOsRefusedAt < REFUSED_TTL_MS

    /** Client à essayer en premier en ce moment. */
    fun preferred(): String = if (isVisionOsRefused()) IOS_PRODUCER else VISIONOS

    /** Exécute [block] avec chaque client, dans l'ordre, jusqu'à ce que l'un d'eux marche. */
    suspend fun <T> withFallback(videoId: String, block: suspend (extractorArgs: String) -> T): T {
        val usual = if (isVisionOsRefused()) listOf(IOS_PRODUCER, VISIONOS, ANDROID)
                    else listOf(VISIONOS, IOS_PRODUCER, ANDROID)
        val order = (listOfNotNull(workingClient[videoId]) + usual).distinct()

        var firstError: Exception? = null
        for (client in order) {
            try {
                val result = block(client)
                if (firstError != null) workingClient[videoId] = client
                return result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val name = client.substringAfter('=')
                Log.w(TAG, "$videoId : échec avec $name : ${e.message}")
                ListeningReport.add("yt-dlp $name : échec (${shortReason(e)})")
                if (client == VISIONOS && "http error 403" in details(e)) onVisionOsRefused()
                // C'est la 1re erreur qui explique le mieux le problème (android échoue
                // presque toujours, avec un message sans rapport)
                if (!shouldTryOtherClient(e)) throw firstError ?: e
                if (firstError == null) firstError = e
            }
        }
        throw firstError ?: IllegalStateException("Aucune adresse de flux trouvée")
    }

    /** Aucun format, vérification anti-robot ou adresse refusée (et non erreur réseau, etc.). */
    private fun shouldTryOtherClient(e: Throwable): Boolean {
        val details = details(e)
        return "requested format is not available" in details ||
            "no video formats" in details ||
            "only images are available" in details ||
            "aucune adresse de flux" in details ||
            "sign in to confirm" in details ||
            "login_required" in details ||
            "http error 403" in details ||
            // Vidéos "pour enfants" : visionOS les dit indisponibles, ios_producer les a
            "video is not available" in details ||
            "content isn't available" in details || "content isn’t available" in details
    }

    private fun details(e: Throwable): String =
        generateSequence(e) { it.cause }.take(6)
            .joinToString(" ") { it.message.orEmpty() }
            .lowercase()

    private fun shortReason(e: Throwable): String =
        e.message.orEmpty().lineSequence().map { it.trim() }
            .firstOrNull { it.startsWith("ERROR") }.orEmpty()
            .ifEmpty { e.message.orEmpty().trim() }
            .take(120)
}
