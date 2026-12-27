package com.mysound.app.data.youtube

import com.mysound.app.data.youtube.EngineException.Kind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Garde yt-dlp allumé (assets/engine.py) et lui parle. Démarrer yt-dlp prend plusieurs secondes sur
 * un téléphone : en le gardant allumé, on ne les paie qu'une fois, et non à chaque musique.
 *
 * Le moteur s'éteint tout seul après 15 min sans demande, et redémarre à la suivante.
 */
class YtDlpEngine(private val files: EngineFiles) {

    /** Un moteur en marche. */
    private class Session(val process: Process, val version: YtDlpVersion) {
        val ready = CompletableDeferred<Unit>()
        val pending = ConcurrentHashMap<Int, Channel<JSONObject>>()
        private val writer = process.outputStream.bufferedWriter()

        @Volatile
        var isDead = false

        @Volatile
        var lastError = ""

        init {
            thread(name = "moteur-erreurs", isDaemon = true) {
                runCatching {
                    process.errorStream.bufferedReader().forEachLine { if (it.isNotBlank()) lastError = it.trim() }
                }
            }
            thread(name = "moteur-reponses", isDaemon = true) {
                runCatching { process.inputStream.bufferedReader().forEachLine(::receive) }
                isDead = true // avant de fermer : une demande ajoutée ensuite verra que c'est fini
                ready.completeExceptionally(EngineException(Kind.ENGINE, "yt-dlp ne démarre pas. $lastError"))
                pending.values.forEach { it.close() }
            }
        }

        private fun receive(line: String) {
            val message = runCatching { JSONObject(line) }.getOrNull() ?: return
            val waiting = pending[message.optInt("id")]
            when {
                message.optString("event") == "ready" -> ready.complete(Unit)
                message.optString("event") == "log" -> EngineLog.add(message.optString("text"))
                else -> waiting?.trySend(message)
            }
            // Un message, quel qu'il soit, montre que le moteur travaille
            if (message.optString("event") == "log") waiting?.trySend(message)
        }

        fun send(message: JSONObject) = synchronized(writer) {
            writer.write(message.toString())
            writer.newLine()
            writer.flush()
        }

        fun stop() {
            isDead = true
            process.destroy()
        }
    }

    private class EngineStopped : IOException("Le moteur s'est arrêté")

    private val startLock = Mutex()
    private val lastId = AtomicInteger(0)

    @Volatile
    private var session: Session? = null

    /** Démarre le moteur à l'avance, pour que la première demande soit rapide. */
    suspend fun warmUp() {
        running()
    }

    /**
     * Envoie une demande et attend sa réponse. [onEvent] reçoit les étapes intermédiaires. Si le
     * moteur ne donne aucun signe de vie pendant [maxSilenceMs], il est arrêté.
     */
    suspend fun ask(
        command: String,
        values: Map<String, Any>,
        maxSilenceMs: Long,
        onEvent: (JSONObject) -> Unit = {}
    ): JSONObject = withContext(Dispatchers.IO) {
        try {
            askOnce(running(), command, values, maxSilenceMs, onEvent)
        } catch (e: EngineStopped) {
            // Il s'éteignait justement (15 min sans demande), ou Android l'a arrêté : on le relance
            EngineLog.add("moteur arrêté : redémarrage")
            try {
                askOnce(running(), command, values, maxSilenceMs, onEvent)
            } catch (e: EngineStopped) {
                throw EngineException(Kind.ENGINE, "Le moteur YouTube s'arrête tout seul")
            }
        }
    }

    private suspend fun askOnce(
        session: Session,
        command: String,
        values: Map<String, Any>,
        maxSilenceMs: Long,
        onEvent: (JSONObject) -> Unit
    ): JSONObject {
        val id = lastId.incrementAndGet()
        val answers = Channel<JSONObject>(Channel.UNLIMITED)
        session.pending[id] = answers
        try {
            if (session.isDead) throw EngineStopped()
            try {
                session.send(JSONObject(values).put("id", id).put("cmd", command))
            } catch (e: IOException) {
                throw EngineStopped()
            }
            while (true) {
                val received = withTimeoutOrNull(maxSilenceMs) { answers.receiveCatching() }
                if (received == null) {
                    EngineLog.add("aucune réponse depuis ${maxSilenceMs / 1000} s : moteur arrêté")
                    session.stop()
                    throw EngineException(Kind.ENGINE, "YouTube met trop de temps à répondre")
                }
                val message = received.getOrNull() ?: throw EngineStopped()
                when (message.getString("event")) {
                    "result" -> return message
                    "error" -> throw EngineException(
                        EngineException.kindOf(message.optString("kind")),
                        message.optString("message")
                    )
                    "log" -> Unit
                    else -> onEvent(message)
                }
            }
        } catch (e: CancellationException) {
            runCatching { session.send(JSONObject().put("id", id).put("cmd", "cancel")) }
            throw e
        } finally {
            session.pending.remove(id)
        }
    }

    /** Le moteur en marche, démarré si besoin (et redémarré après une mise à jour de yt-dlp). */
    private suspend fun running(): Session = startLock.withLock {
        val active = session
        if (active != null && !active.isDead) {
            val upToDate = active.version == files.current
            if (upToDate || active.pending.isNotEmpty()) return active
            active.stop()
        }
        // Un démarrage commencé va jusqu'au bout, même si l'utilisateur est passé à autre chose
        withContext(NonCancellable + Dispatchers.IO) { start() }.also { session = it }
    }

    private suspend fun start(): Session {
        files.prepare()
        var failures = 0
        while (true) {
            val version = files.current ?: throw EngineException(Kind.ENGINE, "yt-dlp n'est pas installé")
            val startedAt = System.currentTimeMillis()
            val process = try {
                files.engineCommand(version).start()
            } catch (e: IOException) {
                throw EngineException(Kind.ENGINE, "Python ne démarre pas : ${e.message}")
            }
            val new = Session(process, version)
            try {
                withTimeoutOrNull(START_TIMEOUT_MS) { new.ready.await() }
                    ?: throw EngineException(Kind.ENGINE, "yt-dlp met trop de temps à démarrer")
                val seconds = (System.currentTimeMillis() - startedAt) / 1000.0
                EngineLog.add("moteur prêt : yt-dlp ${version.name}, démarré en %.1f s".format(seconds))
                return new
            } catch (e: EngineException) {
                new.stop()
                EngineLog.add(e.message.orEmpty())
                failures++
                // 1er échec : peut-être passager (téléphone surchargé), on réessaie la même version
                if (failures == 1) continue
                if (!files.rollback()) throw e
                failures = 0
            }
        }
    }

    private companion object {
        const val START_TIMEOUT_MS = 90_000L
    }
}
