package com.mysound.app.data.youtube

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Met à jour yt-dlp, sans nouvelle version de MySound. C'est ce qui permet à l'appli de survivre
 * aux changements de YouTube :
 *  - deux fois par jour au plus, la dernière version officielle ([update]) ;
 *  - quand YouTube bloque, aussi la version de test, corrigée souvent plusieurs jours avant
 *    ([repair]).
 * Une version n'est installée que si son empreinte est bonne et si elle démarre vraiment.
 */
class YtDlpUpdater(context: Context, private val files: EngineFiles) {

    /** Où prendre yt-dlp. Les adresses « releases » de GitHub, contrairement à son API, ne sont pas limitées. */
    private enum class Source(val repository: String) {
        OFFICIAL("yt-dlp/yt-dlp"),
        TEST("yt-dlp/yt-dlp-nightly-builds")
    }

    /** Ce qu'affiche la carte « Moteur YouTube » des Paramètres. */
    data class Status(
        val version: String?,
        val lastSuccessAt: Long, // dernière vérification réussie (0 = jamais)
        val error: String?,      // raison du dernier échec, ou null
        val isBusy: Boolean = false
    )

    private val prefs = context.getSharedPreferences("mysound_maj_moteur", Context.MODE_PRIVATE)
    private val lock = Mutex()

    private val _status = MutableStateFlow(Status(files.current?.name, prefs.getLong(KEY_SUCCESS, 0L), null))
    val status: StateFlow<Status> = _status.asStateFlow()

    /** À appeler quand la version installée a pu changer autrement que par une mise à jour. */
    fun refreshVersion() = _status.update { it.copy(version = files.current?.name) }

    /** La dernière vérification (réussie ou non) est-elle assez ancienne pour en refaire une ? */
    fun isDue(): Boolean {
        val now = System.currentTimeMillis()
        return !isRecent(prefs.getLong(KEY_SUCCESS, 0L), CHECK_EVERY_MS, now) &&
            !isRecent(prefs.getLong(KEY_ATTEMPT, 0L), RETRY_EVERY_MS, now)
    }

    /** Dernière version officielle. Renvoie vrai si une nouvelle version vient d'être installée. */
    suspend fun update(): Boolean = install(listOf(Source.OFFICIAL))

    /**
     * YouTube bloque la version [failed] : cherche une version plus récente, même de test. Renvoie
     * vrai s'il y en a une nouvelle, et donc que ça vaut la peine de réessayer.
     */
    suspend fun repair(failed: YtDlpVersion?): Boolean {
        if (files.current != failed) return true // déjà mise à jour entre-temps
        val now = System.currentTimeMillis()
        if (isRecent(prefs.getLong(KEY_REPAIR, 0L), REPAIR_EVERY_MS, now)) return false
        prefs.edit().putLong(KEY_REPAIR, now).apply()
        EngineLog.add("YouTube bloque : recherche d'une version plus récente de yt-dlp")
        return install(Source.entries) || files.current != failed
    }

    private suspend fun install(sources: List<Source>): Boolean = lock.withLock {
        withContext(Dispatchers.IO) {
            prefs.edit().putLong(KEY_ATTEMPT, System.currentTimeMillis()).apply()
            _status.update { it.copy(isBusy = true) }
            var error: String? = null
            val installed = try {
                installNewest(sources)
            } catch (e: IOException) {
                error = e.message ?: "GitHub est injoignable"
                EngineLog.add("mise à jour de yt-dlp impossible : $error")
                false
            }
            if (error == null) prefs.edit().putLong(KEY_SUCCESS, System.currentTimeMillis()).apply()
            _status.value = Status(files.current?.name, prefs.getLong(KEY_SUCCESS, 0L), error)
            installed
        }
    }

    private fun installNewest(sources: List<Source>): Boolean {
        val found = sources.associateWith { source -> runCatching { latestVersion(source) } }
        val (source, version) = found.entries
            .mapNotNull { (source, result) -> result.getOrNull()?.let { source to it } }
            .maxByOrNull { it.second }
            ?: throw IOException(found.values.first().exceptionOrNull()?.message)

        val current = files.current
        if (current != null && version <= current) {
            EngineLog.add("yt-dlp ${current.name} est à jour")
            return false
        }
        if (files.isRejected(version)) {
            EngineLog.add("yt-dlp ${version.name} ne marche pas sur ce téléphone : ignorée")
            return false
        }

        val base = "https://github.com/${source.repository}/releases/download/${version.name}"
        val expected = open("$base/SHA2-256SUMS").useText()
            .lineSequence().map { it.trim().split(Regex("\\s+")) }
            .firstOrNull { it.size == 2 && it[1].removePrefix("*") == "yt-dlp" }?.first()
            ?: throw IOException("Empreinte de yt-dlp introuvable")
        val temp = files.newTempFile()
        val digest = MessageDigest.getInstance("SHA-256")
        open("$base/yt-dlp").let { connection ->
            try {
                connection.inputStream.use { input -> copy(input, temp, digest) }
            } finally {
                connection.disconnect()
            }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != expected.lowercase()) {
            temp.delete()
            throw IOException("Fichier yt-dlp abîmé pendant le téléchargement")
        }
        val installed = files.install(temp)
        if (installed == null) {
            files.reject(version)
            throw IOException("yt-dlp ${version.name} ne marche pas sur ce téléphone")
        }
        EngineLog.add("yt-dlp mis à jour : ${current?.name ?: "aucune"} → ${installed.name}")
        return true
    }

    private fun copy(input: java.io.InputStream, target: File, digest: MessageDigest) {
        target.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                digest.update(buffer, 0, read)
            }
        }
    }

    /** « /releases/latest » renvoie vers « /releases/tag/<version> » : la version est dans l'adresse. */
    private fun latestVersion(source: Source): YtDlpVersion {
        val connection = connect("https://github.com/${source.repository}/releases/latest").apply {
            instanceFollowRedirects = false
        }
        try {
            val code = connection.responseCode
            val tag = connection.getHeaderField("Location").orEmpty().substringAfter("/releases/tag/", "")
            if (!tag.matches(Regex("\\d{4}\\.[0-9.]+"))) throw IOException("GitHub est injoignable (code $code)")
            return YtDlpVersion(tag)
        } finally {
            connection.disconnect()
        }
    }

    private fun connect(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 20_000
        setRequestProperty("User-Agent", "MySound")
    }

    private fun open(url: String): HttpURLConnection = connect(url).also {
        if (it.responseCode != 200) throw IOException("GitHub est injoignable (code ${it.responseCode})")
    }

    private fun HttpURLConnection.useText(): String = try {
        inputStream.bufferedReader().use { it.readText() }
    } finally {
        disconnect()
    }

    // Une date dans le futur (horloge du téléphone changée) ne compte pas comme récente
    private fun isRecent(date: Long, duration: Long, now: Long) = now - date in 0 until duration

    private companion object {
        const val HOUR_MS = 60 * 60 * 1000L
        const val CHECK_EVERY_MS = 12 * HOUR_MS
        const val RETRY_EVERY_MS = HOUR_MS / 2
        const val REPAIR_EVERY_MS = 3 * HOUR_MS

        const val KEY_SUCCESS = "derniere_verification"
        const val KEY_ATTEMPT = "dernier_essai"
        const val KEY_REPAIR = "derniere_reparation"
    }
}
