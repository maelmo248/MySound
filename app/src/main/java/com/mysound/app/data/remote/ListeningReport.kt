package com.mysound.app.data.remote

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Déroulé de la dernière écoute en streaming (chaque essai, avec sa durée), visible dans
 * Paramètres > Mode développeur. Remplace Logcat, inaccessible sur le téléphone du développeur :
 * c'est la première chose à regarder si l'écoute redevient lente (MAINTENANCE_ECOUTE.md, § 5).
 */
object ListeningReport {

    private const val MAX_LINES = 40

    @Volatile
    private var startedAt = SystemClock.elapsedRealtime()

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun begin(title: String) {
        startedAt = SystemClock.elapsedRealtime()
        _lines.value = listOf("Écoute : $title")
    }

    fun add(line: String) {
        val tenths = (SystemClock.elapsedRealtime() - startedAt) / 100
        _lines.update { (it + "${tenths / 10},${tenths % 10} s  $line").takeLast(MAX_LINES) }
    }
}
