package com.mysound.app.data.remote

import android.util.Log
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

/**
 * Choix du "client" YouTube utilisé par yt-dlp pour l'écoute et le téléchargement.
 *
 * - ANDROID (client d'origine de l'appli) : sans "PO Token", YouTube ne lui laisse que le
 *   format 18 (vidéo 360p + son AAC). C'est ce format que l'appli a toujours utilisé, et il
 *   marche pour la grande majorité des vidéos. On le garde en premier : rien ne change pour
 *   elles, ni en vitesse ni en résultat.
 * - VISIONOS (secours) : certaines vidéos (souvent récentes ou non répertoriées) n'ont PAS de
 *   format 18 -> avec ANDROID il ne reste aucun format ("Requested format is not available").
 *   visionOS est le client que yt-dlp utilise lui-même quand aucun moteur JavaScript n'est
 *   installé (cas d'Android) : il donne l'audio seul (m4a) sans PO Token ni JavaScript.
 *
 * Le secours n'est tenté QUE sur une erreur de format : une erreur réseau, une vidéo privée...
 * s'affichent aussi vite qu'avant, sans second essai inutile. Et une vidéo qui a eu besoin du
 * secours est retenue : les fois suivantes (téléchargement après écoute, réécoute...) on va
 * directement à visionOS, sans repasser par l'essai android qui échoue.
 */
object YouTubeClients {

    private const val TAG = "YouTubeClients"

    const val ANDROID = "youtube:player_client=android"
    const val VISIONOS = "youtube:player_client=visionos"

    // videoId des vidéos pour lesquelles on sait que visionOS fonctionne et qu'android ne
    // suffit pas (ou pas utile) : mémoire le temps que l'appli est ouverte.
    private val useVisionos: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Vrai si on sait que cette vidéo a besoin de visionOS (pas de format 18 avec android). */
    fun isVisionos(videoId: String): Boolean = videoId in useVisionos

    /** À appeler quand on sait déjà que visionOS fonctionne pour cette vidéo. */
    fun rememberVisionos(videoId: String) {
        useVisionos.add(videoId)
    }

    /**
     * Exécute [block] avec le bon client : visionOS directement si on sait que c'est lui qu'il
     * faut, sinon android (comme avant), puis visionOS une seule fois si android n'a trouvé
     * aucun format.
     */
    fun <T> withFallback(videoId: String, block: (extractorArgs: String) -> T): T {
        if (videoId in useVisionos) return block(VISIONOS)
        return try {
            block(ANDROID)
        } catch (e: Exception) {
            if (e is CancellationException || !isNoFormatError(e)) throw e
            Log.w(TAG, "$videoId : aucun format avec le client android, essai avec visionOS")
            block(VISIONOS).also { useVisionos.add(videoId) }
        }
    }

    /** Erreur "aucun format disponible" (et non réseau, vidéo privée, etc.). */
    private fun isNoFormatError(e: Throwable): Boolean {
        val details = generateSequence(e) { it.cause }.take(6)
            .joinToString(" ") { it.message.orEmpty() }
            .lowercase()
        return "requested format is not available" in details ||
            "no video formats" in details ||
            "only images are available" in details ||
            "aucune adresse de flux" in details
    }
}
