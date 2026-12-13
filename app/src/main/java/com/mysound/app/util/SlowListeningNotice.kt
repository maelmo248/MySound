package com.mysound.app.util

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * Prévient l'utilisateur quand l'écoute rapide (requête directe à YouTube, voir
 * data/remote/YouTubeDirect.kt) ne marche plus et que l'appli doit passer par yt-dlp, plus lent.
 *
 * C'est le signe que YouTube a changé quelque chose : la marche à suivre est dans
 * MAINTENANCE_ECOUTE.md, à la racine du projet.
 *
 * Signalé seulement quand yt-dlp, lui, a réussi (une coupure réseau ferait échouer les deux,
 * elle ne déclenche donc pas ce message). Message affiché après 2 écoutes concernées pendant
 * la même ouverture de l'appli, et au plus une fois par jour, pour ne pas être pénible.
 */
object SlowListeningNotice {

    private const val PREFS_NAME = "mysound_slow_listening"
    private const val KEY_LAST_SHOWN = "last_shown"
    private const val MIN_SLOW_LISTENS = 2
    private const val MIN_INTERVAL_MS = 24 * 60 * 60 * 1000L

    private val slowListens = AtomicInteger(0)

    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    /** Une écoute a dû passer par yt-dlp parce que l'écoute rapide n'a pas marché. */
    fun onSlowListen(context: Context) {
        if (slowListens.incrementAndGet() < MIN_SLOW_LISTENS) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_SHOWN, 0L) < MIN_INTERVAL_MS) return
        prefs.edit().putLong(KEY_LAST_SHOWN, now).apply()
        slowListens.set(0)
        _visible.value = true
    }

    fun dismiss() {
        _visible.value = false
    }
}
