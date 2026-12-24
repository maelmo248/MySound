package com.mysound.app.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.mysound.app.data.remote.YouTubeStream
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Lit les flux YouTube par morceaux de 1 Mo, comme le font yt-dlp et le site de YouTube.
 *
 * Depuis décembre 2026, YouTube refuse (403) les demandes du fichier entier ("sans fin") sur une
 * adresse toute neuve, ce que fait ExoPlayer par défaut ; les petites demandes sont acceptées.
 * L'adresse est aussi lue avec le User-Agent du client qui l'a obtenue.
 *
 * Tout le reste (radios...) passe par [other], sans aucun changement.
 */
class YouTubeChunkedDataSource(
    private val youTube: DataSource,
    private val other: DataSource
) : DataSource {

    class Factory(
        private val youTube: DataSource.Factory,
        private val other: DataSource.Factory
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            YouTubeChunkedDataSource(youTube.createDataSource(), other.createDataSource())
    }

    private var current: DataSource? = null // source ouverte en ce moment
    private var spec: DataSpec? = null      // non nul = lecture par morceaux
    private var position = 0L               // prochain octet à lire
    private var end = 0L                    // fin de la lecture demandée (exclue)
    private var chunkStart = 0L

    override fun addTransferListener(transferListener: TransferListener) {
        youTube.addTransferListener(transferListener)
        other.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        spec = null
        val url = dataSpec.uri.toString()
        if (!YouTubeStream.isYouTube(url)) {
            current = other
            return other.open(dataSpec)
        }

        val withAgent = dataSpec.withAdditionalHeaders(
            mapOf("User-Agent" to YouTubeStream.userAgentFor(url))
        )
        val total = YouTubeStream.lengthOf(url)
        if (total == null || dataSpec.position >= total) {
            // Taille inconnue (format 18 du client android) : demande normale
            current = youTube
            return youTube.open(withAgent)
        }

        spec = withAgent
        position = dataSpec.position
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) total
              else minOf(total, dataSpec.position + dataSpec.length)
        openChunk()
        return end - position
    }

    private fun openChunk() {
        val base = checkNotNull(spec)
        val chunk = base.buildUpon()
            .setPosition(position)
            .setLength(minOf(CHUNK_BYTES, end - position))
            .build()
        chunkStart = position
        var attempt = 0
        while (true) {
            current = youTube
            try {
                youTube.open(chunk)
                return
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                youTube.close()
                // Un refus peut n'être que passager sur une adresse toute neuve
                if (e.responseCode != 403 || attempt >= RETRY_DELAYS_MS.size) throw e
                try {
                    Thread.sleep(RETRY_DELAYS_MS[attempt++])
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException()
                }
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val source = current ?: throw IOException("source fermée")
        if (spec == null) return source.read(buffer, offset, length)
        if (length == 0) return 0
        while (position < end) {
            val read = source.read(buffer, offset, length)
            if (read != C.RESULT_END_OF_INPUT) {
                position += read
                return read
            }
            // Morceau terminé : on ouvre le suivant
            if (position == chunkStart) throw IOException("YouTube a renvoyé un morceau vide")
            youTube.close()
            openChunk()
        }
        return C.RESULT_END_OF_INPUT
    }

    override fun getUri(): Uri? = current?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        current?.responseHeaders ?: emptyMap()

    override fun close() {
        spec = null
        val source = current
        current = null
        source?.close()
    }

    private companion object {
        const val CHUNK_BYTES = 1024L * 1024
        val RETRY_DELAYS_MS = longArrayOf(500L, 1_500L)
    }
}
