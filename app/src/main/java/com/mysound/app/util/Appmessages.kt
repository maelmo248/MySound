package com.mysound.app.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.mysound.app.data.youtube.EngineException
import com.mysound.app.data.youtube.EngineException.Kind

/**
 * Affichage de messages à l'utilisateur depuis n'importe quel thread / n'importe quelle
 * couche (ViewModel, Repository...) + traduction des erreurs techniques en phrases claires.
 */
object AppMessages {

    private val mainHandler = Handler(Looper.getMainLooper())

    /** Affiche un message (Toast). Peut être appelé depuis un thread quelconque. */
    fun show(context: Context, message: String) {
        val appContext = context.applicationContext
        mainHandler.post {
            Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
        }
    }

    fun downloadErrorMessage(title: String, error: Throwable): String {
        val shortTitle = if (title.length > 40) title.take(37) + "…" else title
        return "Échec du téléchargement de « $shortTitle ».\n${reason(error)}"
    }

    /** Explique une erreur (écoute, téléchargement, recherche) avec une phrase claire. */
    fun reason(error: Throwable): String {
        val chain = generateSequence(error) { it.cause }.take(6).toList()
        chain.filterIsInstance<EngineException>().firstOrNull()?.let { return reason(it) }

        // Les autres erreurs viennent du téléphone (stockage, conversion…) : on les reconnaît au
        // type ET au texte de toute la chaîne
        val details = chain.joinToString(" ") { "${it.javaClass.simpleName} ${it.message.orEmpty()}" }.lowercase()
        return when {
            "no space left" in details || "enospc" in details -> NO_SPACE
            "exportexception" in details -> "La conversion audio a échoué."
            "securityexception" in details || "mediastore" in details ->
                "Impossible d'enregistrer le fichier dans le dossier Musique."
            else -> {
                val raw = error.message?.lineSequence()?.firstOrNull()?.take(80)
                if (raw.isNullOrBlank()) "Erreur inattendue." else "Erreur inattendue : $raw"
            }
        }
    }

    private fun reason(error: EngineException): String = when (error.kind) {
        Kind.CANCELLED -> "Demande annulée."
        Kind.STORAGE -> NO_SPACE
        Kind.PRIVATE -> "Cette vidéo est privée ou réservée à des membres."
        Kind.AGE -> "Cette vidéo est soumise à une restriction d'âge."
        Kind.LIVE -> "Cette vidéo est en direct : réessaie quand elle sera terminée."
        Kind.NETWORK -> "Connexion impossible. Vérifie ton accès à internet."
        Kind.UNAVAILABLE -> "Cette vidéo n'est pas disponible."
        Kind.REFUSED, Kind.YOUTUBE ->
            "YouTube bloque MySound en ce moment. L'appli cherche la correction toute seule : réessaie plus tard."
        Kind.ENGINE -> "Le moteur YouTube ne répond pas. Réessaie dans un instant."
    }

    private const val NO_SPACE = "Plus assez d'espace de stockage sur le téléphone."
}
