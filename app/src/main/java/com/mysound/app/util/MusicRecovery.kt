package com.mysound.app.util

import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import com.mysound.app.MySoundApplication
import com.mysound.app.data.local.SongEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Récupération des musiques déjà téléchargées.
 *
 * Les musiques sont enregistrées dans le dossier PUBLIC Musique/MySound : il n'est pas effacé
 * quand on désinstalle l'appli. Seule la bibliothèque (base de données de l'appli) est perdue.
 * Ici, on retrouve ces fichiers et on les remet dans la bibliothèque.
 *
 * On cherche dans TOUS les dossiers nommés « MySound » (quelle que soit la casse), sur tous les
 * stockages (interne, carte SD) : certains téléphones en affichent plusieurs. Une même musique
 * présente dans deux dossiers est signalée comme doublon.
 */
object MusicRecovery {

    private const val TAG = "MusicRecovery"
    private const val FOLDER = "MySound"
    private val AUDIO_EXTENSIONS = setOf("m4a", "mp3", "aac", "ogg", "opus", "wav", "flac", "mp4", "webm")

    // Identifiant YouTube écrit à la fin du nom des fichiers téléchargés depuis décembre 2026 :
    // « Artiste - Titre [dQw4w9WgXcQ].m4a »
    private val VIDEO_ID_IN_NAME = Regex("""\[([A-Za-z0-9_-]{11})]""")

    /** Une musique trouvée dans un dossier MySound, pas encore dans la bibliothèque. */
    data class RecoverableTrack(
        val location: String,      // Uri content:// (Android 10+) ou chemin du fichier
        val fileName: String,
        val folder: String,        // ex. « Music/MySound (stockage interne) »
        val sizeBytes: Long,
        val title: String,
        val artist: String,
        val durationSeconds: Int,
        val videoId: String?,      // lu dans le nom du fichier, si présent
        val dateAddedMs: Long,
        val isDuplicate: Boolean   // même musique déjà présente (bibliothèque ou autre dossier)
    )

    /** Fichier brut trouvé sur le téléphone, avant lecture de ses infos. */
    private data class FoundFile(
        val location: String,
        val path: String?,
        val fileName: String,
        val folder: String,
        val isPrimaryStorage: Boolean,
        val sizeBytes: Long,
        val dateAddedMs: Long
    )

    // ------------------------------------------------------------------------------------
    // RECHERCHE
    // ------------------------------------------------------------------------------------

    /** Liste les musiques des dossiers MySound qui ne sont pas dans la bibliothèque. */
    suspend fun findRecoverable(context: Context): List<RecoverableTrack> = withContext(Dispatchers.IO) {
        val app = context.applicationContext as MySoundApplication
        val songs = app.database.songDao().getAllSongsOnce()
        val knownPaths = songs.map { it.filePath }.toHashSet()
        val knownMediaIds = songs.mapNotNull { song ->
            song.filePath.takeIf { it.startsWith("content://") }
                ?.let { runCatching { ContentUris.parseId(Uri.parse(it)) }.getOrNull() }
        }.toHashSet()
        val knownVideoIds = songs.map { it.videoId }.toHashSet()
        val knownTitles = songs.map { key(it.title, it.artist) }.toHashSet()

        val found = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            findInMediaStore(context, knownPaths, knownMediaIds)
        } else {
            findInFolders(knownPaths)
        }
        // Stockage interne d'abord, puis le fichier le plus gros (le plus complet) :
        // c'est lui qui sera gardé (coché) en cas de doublon.
        val files = found.sortedWith(
            compareByDescending<FoundFile> { it.isPrimaryStorage }.thenByDescending { it.sizeBytes }
        )

        val seen = HashSet<String>()
        val result = mutableListOf<RecoverableTrack>()
        for (file in files) {
            ensureActive()
            val track = readTrack(context, file)
            // Déjà dans la bibliothèque (même vidéo YouTube) : rien à récupérer.
            if (track.videoId != null && track.videoId in knownVideoIds) continue
            val k = track.videoId ?: key(track.title, track.artist)
            val duplicate = !seen.add(k) || key(track.title, track.artist) in knownTitles
            result += track.copy(isDuplicate = duplicate)
        }
        result.sortedWith(compareBy<RecoverableTrack> { it.isDuplicate }.thenBy { it.title.lowercase() })
    }

    private fun key(title: String, artist: String) =
        title.trim().lowercase() + "\u0000" + artist.trim().lowercase()

    @RequiresApi(Build.VERSION_CODES.Q)
    @Suppress("DEPRECATION")
    private fun findInMediaStore(
        context: Context,
        knownPaths: Set<String>,
        knownMediaIds: Set<Long>
    ): List<FoundFile> {
        val volumes = runCatching { MediaStore.getExternalVolumeNames(context) }
            .getOrNull()?.takeIf { it.isNotEmpty() }
            ?: setOf(MediaStore.VOLUME_EXTERNAL_PRIMARY)

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.RELATIVE_PATH,
            MediaStore.Audio.Media.DATE_ADDED
        )
        // Un dossier « MySound » à n'importe quel niveau (Music/MySound/, MySound/…).
        // LIKE ignore la casse : « mysound » est trouvé aussi.
        val selection = "(${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? OR " +
                "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?)"
        val args = arrayOf("$FOLDER/%", "%/$FOLDER/%")

        val result = mutableListOf<FoundFile>()
        val seenIds = HashSet<Long>()
        for (volume in volumes) {
            val collection = MediaStore.Audio.Media.getContentUri(volume)
            val isPrimary = volume == MediaStore.VOLUME_EXTERNAL_PRIMARY
            val storageLabel = if (isPrimary) "stockage interne" else "carte SD / autre stockage"
            try {
                context.contentResolver.query(collection, projection, selection, args, null)?.use { c ->
                    val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val nameCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                    val sizeCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                    val dataCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                    val relCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.RELATIVE_PATH)
                    val dateCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                    while (c.moveToNext()) {
                        val id = c.getLong(idCol)
                        if (!seenIds.add(id)) continue
                        val data = c.getString(dataCol)
                        if (id in knownMediaIds || (data != null && data in knownPaths)) continue
                        val name = c.getString(nameCol) ?: continue
                        val relative = (c.getString(relCol) ?: "").trimEnd('/')
                        result += FoundFile(
                            location = ContentUris.withAppendedId(collection, id).toString(),
                            path = data,
                            fileName = name,
                            folder = "$relative ($storageLabel)",
                            isPrimaryStorage = isPrimary,
                            sizeBytes = c.getLong(sizeCol),
                            dateAddedMs = c.getLong(dateCol) * 1000L
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Lecture impossible du stockage $volume", e)
            }
        }
        return result
    }

    @Suppress("DEPRECATION")
    private fun findInFolders(knownPaths: Set<String>): List<FoundFile> {
        val root = Environment.getExternalStorageDirectory()
        val folders = listOf(
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), FOLDER),
            File(root, FOLDER)
        ).filter { it.isDirectory }.distinctBy { it.absolutePath }
        return folders.flatMap { dir ->
            dir.listFiles().orEmpty()
                .filter { it.isFile && it.extension.lowercase() in AUDIO_EXTENSIONS }
                .filter { it.absolutePath !in knownPaths }
                .map {
                    FoundFile(
                        location = it.absolutePath,
                        path = it.absolutePath,
                        fileName = it.name,
                        folder = dir.absolutePath.removePrefix(root.absolutePath).trimStart('/'),
                        isPrimaryStorage = true,
                        sizeBytes = it.length(),
                        dateAddedMs = it.lastModified()
                    )
                }
        }
    }

    /** Lit le titre, l'artiste et la durée enregistrés dans le fichier (sinon : son nom). */
    private fun readTrack(context: Context, file: FoundFile): RecoverableTrack {
        var title: String? = null
        var artist: String? = null
        var durationMs = 0L
        val retriever = MediaMetadataRetriever()
        try {
            setSource(context, retriever, file.location)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            Log.w(TAG, "Infos illisibles pour ${file.fileName}", e)
        } finally {
            runCatching { retriever.release() }
        }

        // Nom du fichier : « Artiste - Titre [videoId].m4a » (ou sans [videoId], ou avec « (1) »)
        val videoId = VIDEO_ID_IN_NAME.findAll(file.fileName).lastOrNull()?.groupValues?.get(1)
        val baseName = file.fileName.substringBeforeLast('.')
            .replace(VIDEO_ID_IN_NAME, "")
            .replace(Regex("""\s*\(\d+\)\s*$"""), "")
            .trim()
        val nameArtist = baseName.substringBefore(" - ", "").trim()
        val nameTitle = baseName.substringAfter(" - ", baseName).trim()

        return RecoverableTrack(
            location = file.location,
            fileName = file.fileName,
            folder = file.folder,
            sizeBytes = file.sizeBytes,
            title = title?.takeIf { it.isNotBlank() } ?: nameTitle.ifBlank { file.fileName },
            artist = artist?.takeIf { it.isNotBlank() } ?: nameArtist.ifBlank { "Artiste inconnu" },
            durationSeconds = (durationMs / 1000L).toInt(),
            videoId = videoId,
            dateAddedMs = file.dateAddedMs.takeIf { it > 0 } ?: System.currentTimeMillis(),
            isDuplicate = false
        )
    }

    private fun setSource(context: Context, retriever: MediaMetadataRetriever, location: String) {
        if (location.startsWith("content://")) {
            retriever.setDataSource(context, Uri.parse(location))
        } else {
            retriever.setDataSource(location)
        }
    }

    // ------------------------------------------------------------------------------------
    // IMPORT DANS LA BIBLIOTHÈQUE
    // ------------------------------------------------------------------------------------

    /** Remet les musiques choisies dans la bibliothèque. Renvoie le nombre de musiques ajoutées. */
    suspend fun import(
        context: Context,
        tracks: List<RecoverableTrack>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Int = withContext(Dispatchers.IO) {
        val app = context.applicationContext as MySoundApplication
        val dao = app.database.songDao()
        var added = 0
        tracks.forEachIndexed { index, track ->
            ensureActive()
            try {
                // Identifiant YouTube connu (nom du fichier) ; sinon un identifiant local stable.
                val id = track.videoId?.takeUnless { dao.isAlreadyDownloaded(it) }
                    ?: ("local_" + sha1(track.location).take(16))
                if (!dao.isAlreadyDownloaded(id)) {
                    dao.insert(
                        SongEntity(
                            videoId = id,
                            title = track.title,
                            artist = track.artist,
                            filePath = track.location,
                            thumbnailPath = extractCover(context, track.location, id),
                            durationSeconds = track.durationSeconds,
                            dateAdded = track.dateAddedMs
                        )
                    )
                    added++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Impossible de récupérer ${track.fileName}", e)
            }
            onProgress(index + 1, tracks.size)
        }
        added
    }

    /** Copie la pochette enregistrée dans le fichier vers files/covers (comme au téléchargement). */
    private fun extractCover(context: Context, location: String, id: String): String? {
        val retriever = MediaMetadataRetriever()
        return try {
            setSource(context, retriever, location)
            val picture = retriever.embeddedPicture ?: return null
            val cover = File(context.filesDir, "covers/$id.jpg")
            cover.parentFile?.mkdirs()
            cover.writeBytes(picture)
            cover.absolutePath
        } catch (e: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun sha1(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
