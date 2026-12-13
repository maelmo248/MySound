package com.mysound.app.data.remote

import android.util.Log
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

/**
 * Choix du "client" YouTube utilisé par yt-dlp pour l'écoute et le téléchargement.
 *
 * - VISIONOS (en premier) : c'est le client que yt-dlp utilise lui-même quand il n'y a pas de
 *   moteur JavaScript rapide (cas d'Android). Il donne l'audio seul (m4a) sans "PO Token".
 * - ANDROID (secours) : client d'origine de l'appli. Sans PO Token, YouTube ne lui laisse que
 *   le format 18 (vidéo 360p + son), et depuis fin 2026 il ne le donne plus pour la plupart
 *   des clips ("Requested format is not available") : il ne sert plus qu'en secours.
 *
 * Le secours n'est tenté QUE si visionOS n'a trouvé aucun format ou bute sur la vérification
 * anti-robot : une erreur réseau, une vidéo privée... s'affichent aussi vite qu'avant. Une
 * vidéo qui a eu besoin du secours est retenue (le temps que l'appli est ouverte) : les fois
 * suivantes on va directement au bon client.
 */
object YouTubeClients {

    private const val TAG = "YouTubeClients"

    const val VISIONOS = "youtube:player_client=visionos"
    const val ANDROID = "youtube:player_client=android"

    // videoId des vidéos pour lesquelles visionOS a échoué mais android a marché
    private val useAndroid: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Exécute [block] avec le bon client : android directement si on sait que c'est lui qu'il
     * faut, sinon visionOS, puis android une seule fois si visionOS n'a rien trouvé.
     */
    fun <T> withFallback(videoId: String, block: (extractorArgs: String) -> T): T {
        if (videoId in useAndroid) return block(ANDROID)
        return try {
            block(VISIONOS)
        } catch (e: Exception) {
            if (e is CancellationException || !shouldTryOtherClient(e)) throw e
            Log.w(TAG, "$videoId : échec avec visionOS, essai avec le client android")
            block(ANDROID).also { useAndroid.add(videoId) }
        }
    }

    /** Aucun format, ou vérification anti-robot (et non erreur réseau, vidéo privée, etc.). */
    private fun shouldTryOtherClient(e: Throwable): Boolean {
        val details = generateSequence(e) { it.cause }.take(6)
            .joinToString(" ") { it.message.orEmpty() }
            .lowercase()
        return "requested format is not available" in details ||
            "no video formats" in details ||
            "only images are available" in details ||
            "aucune adresse de flux" in details ||
            "sign in to confirm" in details ||
            "login_required" in details
    }
}
