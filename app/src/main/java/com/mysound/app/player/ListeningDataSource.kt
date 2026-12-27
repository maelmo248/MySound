package com.mysound.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.mysound.app.data.youtube.AudioCache
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/**
 * Lit un son de YouTube pendant que yt-dlp remplit son fichier : arrivé au bout de ce qui est reçu,
 * il attend la suite. Le lecteur ne parle donc jamais lui-même à YouTube.
 *
 * Adresses : « mysound://ecoute/<videoId> » (voir [uriOf]).
 */
class ListeningDataSource(private val cache: AudioCache) : BaseDataSource(/* isNetwork = */ true) {

    /** Envoie les adresses « mysound:// » ici, et toutes les autres (radios) à [other]. */
    class Factory(
        private val cache: AudioCache,
        private val other: DataSource.Factory
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = Router(ListeningDataSource(cache), other.createDataSource())
    }

    private class Router(private val listening: DataSource, private val other: DataSource) : DataSource {
        private var current: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            listening.addTransferListener(transferListener)
            other.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val source = if (dataSpec.uri.scheme == SCHEME) listening else other
            current = source
            return source.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            (current ?: throw IOException("source fermée")).read(buffer, offset, length)

        override fun getUri(): Uri? = current?.uri

        override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

        override fun close() {
            val source = current
            current = null
            source?.close()
        }
    }

    private var uri: Uri? = null
    private var input: RandomAccessFile? = null
    private var fetch: AudioCache.Fetch? = null // null : le son est complet, lu dans le cache
    private var generation = 0
    private var remaining = 0L
    private var isOpened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val videoId = dataSpec.uri.lastPathSegment.orEmpty()
        val active = cache.find(videoId)
        fetch = active

        if (active != null) {
            // Attend que le fichier arrive jusqu'à l'endroit demandé (avance rapide)
            while (!active.isComplete && (active.file?.length() ?: 0L) <= dataSpec.position) {
                active.error?.let { throw IOException(it) }
                pause()
            }
            generation = active.generation
        }
        val isComplete = active == null || active.isComplete
        val file = (if (active != null) active.file else cache.cached(videoId))
            ?: throw FileNotFoundException("$videoId n'est plus dans le cache")
        val opened = RandomAccessFile(file, "r")
        input = opened
        opened.seek(dataSpec.position)

        remaining = dataSpec.length
        if (isComplete) {
            val available = opened.length() - dataSpec.position
            if (available < 0) {
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            remaining = if (remaining == C.LENGTH_UNSET.toLong()) available else minOf(remaining, available)
        }
        isOpened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val source = input ?: throw IOException("source fermée")
        val isLimited = remaining != C.LENGTH_UNSET.toLong()
        val wanted = if (isLimited) minOf(length.toLong(), remaining).toInt() else length

        while (true) {
            val active = fetch
            // À regarder AVANT de lire : sinon la toute fin, arrivée entre les deux, serait perdue
            val wasComplete = active == null || active.isComplete
            val read = source.read(buffer, offset, wanted)
            if (read > 0) {
                if (isLimited) remaining -= read
                bytesTransferred(read)
                return read
            }
            if (active == null || wasComplete) return C.RESULT_END_OF_INPUT
            active.error?.let { throw IOException(it) }
            if (!active.isComplete && active.generation != generation) {
                throw IOException("yt-dlp recommence avec une autre méthode")
            }
            pause()
        }
    }

    private fun pause() {
        try {
            Thread.sleep(40)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        fetch = null
        val opened = input
        input = null
        try {
            opened?.close()
        } finally {
            if (isOpened) {
                isOpened = false
                transferEnded()
            }
        }
    }

    companion object {
        const val SCHEME = "mysound"

        fun uriOf(videoId: String) = "$SCHEME://ecoute/$videoId"
    }
}
