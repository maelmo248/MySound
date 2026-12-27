package com.mysound.app

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mysound.app.data.youtube.EngineException
import com.mysound.app.data.youtube.EngineException.Kind
import com.mysound.app.data.youtube.EngineFiles
import com.mysound.app.data.youtube.EngineLog
import com.mysound.app.data.youtube.YtDlpUpdater
import com.mysound.app.data.youtube.YtDlpVersion
import com.mysound.app.player.ListeningDataSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/**
 * Tests du moteur YouTube sur un vrai Android (émulateur lancé par GitHub à chaque compilation).
 * Les réponses exactes de YouTube ne sont pas testées ici : il refuse souvent les serveurs de GitHub.
 */
@RunWith(AndroidJUnit4::class)
class YouTubeEngineTest {

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MySoundApplication

    private fun <T> run(block: suspend () -> T): T = runBlocking { withTimeout(4 * 60_000) { block() } }

    @Test
    fun le_moteur_demarre_et_yt_dlp_est_a_jour() = run {
        app.youTube.prepare()
        val version = app.youTube.updateStatus.value.version
        note("yt-dlp installé : $version")
        assertNotNull(version)
        // L'APK contient une version de 2025 : la voir remplacée prouve que la mise à jour marche
        assertTrue("$version", YtDlpVersion(version!!) > YtDlpVersion("2026.1.1"))

        // Sans JavaScript, la méthode « complète » de yt-dlp ne marcherait pas
        withTimeout(60_000) {
            while (EngineLog.lines.value.none { "JavaScript : quickjs" in it }) delay(100)
        }
    }

    @Test
    fun une_version_cassee_n_est_jamais_installee() = run {
        app.youTube.prepare()
        val files = EngineFiles(app)
        val before = files.current
        val broken = File(app.cacheDir, "casse").apply { writeText("ceci n'est pas yt-dlp") }
        assertNull(files.install(broken))
        assertEquals(before, files.current)
        assertTrue(before != null && files.fileOf(before).exists())
    }

    @Test
    fun cherche_une_version_de_test_quand_youtube_bloque() = run {
        app.youTube.prepare()
        val files = EngineFiles(app)
        val before = files.current!!
        val updater = YtDlpUpdater(app, files)
        val updated = updater.repair(before)
        note("réparation : ${before.name} → ${files.current?.name}")
        assertNull(updater.status.value.error)
        assertEquals(updated, files.current != before)
        assertFalse("une seule recherche toutes les 3 h", updater.repair(files.current))
    }

    /** Le plus important : le son démarre AVANT la fin du téléchargement, et va jusqu'au bout. */
    @Test
    fun ecoute_pendant_le_telechargement() = run {
        app.youTube.prepare()
        SlowServer(wav(seconds = 12), durationMs = 6_000).use { server ->
            val fetch = app.audioCache.open("test_ecoute", urgent = true, url = server.url)
            fetch.awaitPlayable()
            assertFalse("le fichier devrait être encore en cours", fetch.isComplete)

            val ready = CompletableDeferred<Boolean>()
            val ended = CompletableDeferred<Long>()
            val player = withContext(Dispatchers.Main) {
                val sources = ListeningDataSource.Factory(app.audioCache, DefaultHttpDataSource.Factory())
                ExoPlayer.Builder(app).setMediaSourceFactory(DefaultMediaSourceFactory(sources)).build().apply {
                    addListener(object : Player.Listener {
                        override fun onPlaybackStateChanged(state: Int) {
                            if (state == Player.STATE_READY) ready.complete(fetch.isComplete)
                            if (state == Player.STATE_ENDED) ended.complete(currentPosition)
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            ready.completeExceptionally(error)
                            ended.completeExceptionally(error)
                        }
                    })
                    volume = 0f
                    setPlaybackSpeed(2f)
                    setMediaItem(MediaItem.fromUri(ListeningDataSource.uriOf("test_ecoute")))
                    prepare()
                    play()
                }
            }
            try {
                assertFalse("le son a attendu la fin du téléchargement", ready.await())
                val position = ended.await()
                note("lecture finie à $position ms")
                assertTrue("$position", position in 11_500..12_500)

                // Réécoute : déjà dans le cache, et on peut avancer dans le morceau
                app.audioCache.release(fetch)
                assertNotNull(app.audioCache.cached("test_ecoute"))
                withContext(Dispatchers.Main) {
                    player.seekTo(6_000)
                    assertTrue(player.duration == C.TIME_UNSET || player.duration > 11_000)
                }
            } finally {
                withContext(Dispatchers.Main) { player.release() }
            }
        }
    }

    @Test
    fun abandonner_une_ecoute_arrete_le_telechargement() = run {
        app.youTube.prepare()
        SlowServer(wav(seconds = 60), durationMs = 60_000).use { server ->
            val fetch = app.audioCache.open("test_abandon", urgent = true, url = server.url)
            fetch.awaitPlayable()
            app.audioCache.release(fetch)
            withTimeout(10_000) { while (fetch.error == null) delay(50) }
            assertNull(app.audioCache.cached("test_abandon"))
        }
    }

    @Test
    fun un_echec_est_explique() = run {
        app.youTube.prepare()
        val fetch = app.audioCache.open("test_reseau", urgent = true, url = "http://127.0.0.1:9/son.wav")
        val error = runCatching { fetch.await() }.exceptionOrNull()
        assertEquals(Kind.NETWORK, (error as? EngineException)?.kind)
    }

    /** Vrai YouTube. Ignoré (et non en échec) si YouTube refuse le serveur de GitHub. */
    @Test
    fun vrai_youtube() = run {
        app.youTube.prepare()
        try {
            val startedAt = System.currentTimeMillis()
            val results = app.youTube.search("daft punk one more time", limit = 5)
            note("recherche : ${results.size} résultats en ${System.currentTimeMillis() - startedAt} ms, ${results.firstOrNull()}")
            assertTrue(results.isNotEmpty())

            repeat(2) { round ->
                val result = results[round]
                val before = System.currentTimeMillis()
                val fetch = app.audioCache.open(result.videoId, urgent = true)
                fetch.awaitPlayable()
                note("écoute $round : début du son en ${System.currentTimeMillis() - before} ms")
                note("écoute $round : ${fetch.await().length()} octets en ${System.currentTimeMillis() - before} ms")
                app.audioCache.release(fetch)
            }
        } catch (e: EngineException) {
            note("YouTube refuse ce serveur : ${e.kind} ${e.message}")
            Assume.assumeNoException(e)
        }
    }

    private fun note(text: String) = Log.i("MySoundTest", text)

    /** Petit serveur web qui envoie un son lentement, comme une connexion moyenne. */
    private class SlowServer(private val content: ByteArray, private val durationMs: Long) : AutoCloseable {
        private val socket = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}/son.wav"

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { client.use { answer(it) } } }
                }
            }
        }

        private fun answer(client: java.net.Socket) {
            val request = client.getInputStream().bufferedReader()
            val isHead = request.readLine().orEmpty().startsWith("HEAD")
            while (!request.readLine().isNullOrEmpty()) Unit
            val output = client.getOutputStream()
            output.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nContent-Length: ${content.size}\r\n" +
                    "Connection: close\r\n\r\n").toByteArray()
            )
            if (isHead) return
            val step = content.size / 60
            for (start in content.indices step step) {
                output.write(content, start, minOf(step, content.size - start))
                output.flush()
                Thread.sleep(durationMs / 60)
            }
        }

        override fun close() = socket.close()
    }

    /** Une note tenue, en WAV (44,1 kHz, 16 bits, mono). */
    private fun wav(seconds: Int): ByteArray {
        val samples = 44_100 * seconds
        val buffer = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray())
        buffer.putInt(16).putShort(1).putShort(1).putInt(44_100).putInt(88_200).putShort(2).putShort(16)
        buffer.put("data".toByteArray()).putInt(samples * 2)
        for (i in 0 until samples) buffer.putShort((sin(2 * PI * 440 * i / 44_100) * 8_000).toInt().toShort())
        return buffer.array()
    }
}
