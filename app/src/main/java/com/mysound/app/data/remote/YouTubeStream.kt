package com.mysound.app.data.remote

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL

/**
 * Tout ce qu'il faut savoir sur une adresse de flux YouTube (googlevideo.com) : quel client l'a
 * obtenue, avec quel User-Agent la lire, sa taille, et si YouTube accepte vraiment de la donner.
 *
 * Depuis mi-décembre 2026, YouTube répond « 403 » à une partie des adresses visionOS (test en
 * cours chez eux), parfois seulement après le premier Mo. L'adresse a l'air bonne, mais le lecteur
 * se fait refuser : on la vérifie donc AVANT de la lui donner (isReadable).
 */
object YouTubeStream {

    private const val TAG = "YouTubeStream"

    const val UA_VISIONOS = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 " +
        "(KHTML, like Gecko) Version/26.0 Safari/605.1.15"
    const val UA_IOS_PRODUCER = "com.google.ios.youtubeproducer/0.147.945 " +
        "(iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    const val UA_ANDROID = "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip"

    // Endroit vérifié dans le fichier : assez loin pour repérer un flux coupé après le premier Mo,
    // assez près pour ne pas tomber sur la limite (~6,7 Mo) des adresses toutes neuves.
    private const val CHECK_POSITION = 3L * 1024 * 1024

    private val HOST = Regex("^https?://[^/]*\\.googlevideo\\.com/", RegexOption.IGNORE_CASE)
    private val CLIENT = Regex("[?&]c=([^&]+)")
    private val LENGTH = Regex("[?&]clen=(\\d+)")

    fun isYouTube(url: String): Boolean = HOST.containsMatchIn(url)

    fun isVisionOs(url: String): Boolean = clientOf(url) == "VISIONOS"

    /** Taille du fichier (octets), si elle est écrite dans l'adresse. */
    fun lengthOf(url: String): Long? = LENGTH.find(url)?.groupValues?.get(1)?.toLongOrNull()

    /** L'adresse doit être lue avec l'identité du client qui l'a obtenue. */
    fun userAgentFor(url: String): String = when (clientOf(url)) {
        "IOS_PRODUCER" -> UA_IOS_PRODUCER
        "ANDROID" -> UA_ANDROID
        else -> UA_VISIONOS
    }

    private fun clientOf(url: String): String? = CLIENT.find(url)?.groupValues?.get(1)?.uppercase()

    /**
     * Demande un seul octet du flux : faux si YouTube le refuse. En cas de coupure réseau on
     * répond vrai (on n'en sait rien : au lecteur d'essayer). À appeler hors du thread principal.
     */
    fun isReadable(url: String): Boolean {
        if (!isYouTube(url)) return true
        val position = lengthOf(url)?.let { minOf(it - 1, CHECK_POSITION) }?.coerceAtLeast(0L) ?: 0L
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 5_000
                setRequestProperty("User-Agent", userAgentFor(url))
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("Range", "bytes=$position-$position")
            }
            val code = connection.responseCode
            ListeningReport.add("vérification ${clientOf(url)} : HTTP $code")
            val accepted = code in 200..299
            if (!accepted && isVisionOs(url)) YouTubeClients.onVisionOsRefused()
            accepted
        } catch (e: Exception) {
            Log.w(TAG, "vérification impossible : ${e.message}")
            true
        } finally {
            connection?.disconnect()
        }
    }
}
