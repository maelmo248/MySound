package com.mysound.app.data.youtube

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

/**
 * Les sons venus de YouTube, gardés un moment dans le cache de l'appli.
 *
 * Écouter et télécharger font la même chose : yt-dlp remplit un fichier. Pour une écoute, le lecteur
 * lit ce fichier pendant qu'il se remplit (voir ListeningDataSource). Réécouter une musique est donc
 * instantané, et télécharger une musique déjà écoutée ne redemande rien à YouTube.
 */
class AudioCache(context: Context, private val youTube: YouTube) {

    /** Un son en train d'arriver, partagé par ceux qui en ont besoin (écoute et téléchargement). */
    class Fetch internal constructor(val videoId: String) {
        internal var users = 0
        internal lateinit var job: Job
        internal val result = CompletableDeferred<File>()
        internal val _progress = MutableStateFlow(0f)

        /** Le fichier en train de se remplir (null au tout début). */
        @Volatile
        var file: File? = null
            internal set

        /** Augmente si yt-dlp a dû repartir de zéro dans un autre fichier. */
        @Volatile
        var generation = 0
            internal set

        @Volatile
        var isComplete = false
            internal set

        @Volatile
        var error: Exception? = null
            internal set

        /** Progression, de 0 à 100. */
        val progress: StateFlow<Float> = _progress.asStateFlow()

        /** Attend le fichier complet. */
        suspend fun await(): File = result.await()

        /** Attend qu'il y ait assez de son pour commencer à écouter. */
        suspend fun awaitPlayable() {
            while (!isComplete && (file?.length() ?: 0L) < PLAYABLE_BYTES) {
                error?.let { throw it }
                delay(50)
            }
        }
    }

    private val folder = File(context.cacheDir, "ecoute")
    private val workFolder = File(folder, "en_cours")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fetches = HashMap<String, Fetch>()
    private var lastWork = 0

    init {
        workFolder.deleteRecursively() // restes d'une fermeture brutale
    }

    /** Le son complet, s'il est encore dans le cache. */
    fun cached(videoId: String): File? =
        folder.listFiles { f -> f.isFile && f.name.startsWith("$videoId.") && f.length() > 0 }
            ?.firstOrNull()
            ?.also { it.setLastModified(System.currentTimeMillis()) } // écouté récemment : gardé plus longtemps

    /** Le son en train d'arriver, s'il y en a un. */
    fun find(videoId: String): Fetch? = synchronized(fetches) { fetches[videoId] }

    /** Demande un son (ou rejoint la demande en cours). À libérer avec [release]. */
    fun open(videoId: String, urgent: Boolean, url: String = YouTubeLinks.watchUrl(videoId)): Fetch {
        val fetch = synchronized(fetches) {
            fetches[videoId]?.takeIf { it.error == null }?.let { running ->
                running.users++
                return running
            }
            Fetch(videoId).also { new ->
                new.users = 1
                fetches[videoId] = new
                val work = File(workFolder, "$videoId-${lastWork++}")
                new.job = scope.launch(start = CoroutineStart.LAZY) { run(new, url, work, urgent) }
            }
        }
        fetch.job.start()
        return fetch
    }

    /** N'en a plus besoin. Le dernier à partir arrête le téléchargement s'il n'est pas fini. */
    fun release(fetch: Fetch) = synchronized(fetches) {
        fetch.users--
        if (fetch.users <= 0) {
            if (fetches[fetch.videoId] === fetch) fetches.remove(fetch.videoId)
            fetch.job.cancel()
        }
    }

    private suspend fun run(fetch: Fetch, url: String, work: File, urgent: Boolean) {
        try {
            workFolder.mkdirs()
            val received = youTube.fetchAudio(
                url, work, urgent,
                onFile = {
                    fetch.file = it
                    fetch.generation++
                },
                onProgress = { fetch._progress.value = it }
            )
            val target = File(folder, "${fetch.videoId}.${received.extension}")
            target.delete()
            if (!received.renameTo(target)) throw IOException("Impossible d'enregistrer le son")
            fetch.isComplete = true // avant « file » : le lecteur sait ainsi que ce n'est pas un nouveau départ
            fetch.file = target
            fetch._progress.value = 100f
            fetch.result.complete(target)
            limitSize(keep = target)
        } catch (e: CancellationException) {
            fail(fetch, IOException("Écoute annulée"))
            throw e
        } catch (e: Exception) {
            fail(fetch, e)
        } finally {
            workFolder.listFiles { f -> f.name.startsWith("${work.name}~") }?.forEach { it.delete() }
        }
    }

    private fun fail(fetch: Fetch, error: Exception) {
        fetch.error = error
        fetch.result.completeExceptionally(error)
    }

    /** Supprime les sons les moins récents au-delà de [MAX_BYTES]. */
    private fun limitSize(keep: File) {
        var total = 0L
        folder.listFiles { f -> f.isFile }
            ?.sortedByDescending { it.lastModified() }
            ?.forEach { file ->
                total += file.length()
                val inUse = file == keep || find(file.name.substringBefore('.')) != null
                if (total > MAX_BYTES && !inUse) file.delete()
            }
    }

    private companion object {
        const val PLAYABLE_BYTES = 64 * 1024L
        const val MAX_BYTES = 250L * 1024 * 1024
    }
}
