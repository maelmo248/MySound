package com.mysound.app.util

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Mode développeur (Paramètres). Pour l'instant, il permet d'installer n'importe quelle
 * version publiée sur GitHub : versions officielles et compilations automatiques (branche dev).
 * Sauvegardé pour rester activé après la fermeture de l'appli.
 */
object DeveloperSettings {
    private const val PREFS_NAME = "mysound_developer_prefs"
    private const val KEY_ENABLED = "developer_mode"

    private var prefs: SharedPreferences? = null
    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        _enabled.value = p.getBoolean(KEY_ENABLED, false)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        init(context)
        _enabled.value = enabled
        prefs?.edit()?.putBoolean(KEY_ENABLED, enabled)?.apply()
    }
}
