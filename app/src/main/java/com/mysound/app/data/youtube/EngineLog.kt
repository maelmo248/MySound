package com.mysound.app.data.youtube

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Journal du moteur YouTube : chaque étape, avec l'heure. Visible (et copiable) dans
 * Paramètres > Mode développeur. C'est la première chose à regarder en cas de problème.
 */
object EngineLog {

    private const val MAX_LINES = 80

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun add(line: String) {
        Log.i("MySoundMoteur", line)
        val time = SimpleDateFormat("HH:mm:ss", Locale.FRANCE).format(Date())
        _lines.update { (it + "$time  $line").takeLast(MAX_LINES) }
    }
}
