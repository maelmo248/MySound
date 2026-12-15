package com.mysound.app.viewmodel

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mysound.app.MySoundApplication
import com.mysound.app.util.AppMessages
import com.mysound.app.util.MusicRecovery
import com.mysound.app.util.MusicRecovery.RecoverableTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RecoveryUiState(
    val isScanning: Boolean = false,
    /** Non nul = la fenêtre de récupération est affichée avec ces musiques. */
    val tracks: List<RecoverableTrack>? = null,
    /** Musiques cochées (par leur emplacement). */
    val selected: Set<String> = emptySet(),
    /** Fenêtre ouverte automatiquement au démarrage (bibliothèque vide). */
    val fromStartup: Boolean = false,
    /** Import en cours : nombre de musiques traitées / total. */
    val importProgress: Pair<Int, Int>? = null
)

/**
 * Récupération des musiques déjà présentes dans les dossiers MySound (après une
 * réinstallation, par exemple). Un seul ViewModel pour toute l'activité : la fenêtre est
 * affichée par [com.mysound.app.ui.components.MusicRecoveryHost], que la recherche ait été
 * lancée au démarrage ou depuis les Paramètres.
 */
class MusicRecoveryViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MySoundApplication

    private val _state = MutableStateFlow(RecoveryUiState())
    val state: StateFlow<RecoveryUiState> = _state.asStateFlow()

    private var startupCheckDone = false

    /**
     * Au démarrage (une fois l'accès au stockage accordé) : si la bibliothèque est vide et
     * que des musiques sont trouvées dans un dossier MySound, on propose de les récupérer.
     */
    fun checkAtStartup() {
        if (startupCheckDone) return
        startupCheckDone = true
        viewModelScope.launch {
            try {
                if (app.database.songDao().count() > 0) return@launch
                val found = MusicRecovery.findRecoverable(app)
                if (found.isNotEmpty() && _state.value.tracks == null) show(found, fromStartup = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("MusicRecovery", "Recherche au démarrage impossible", e)
            }
        }
    }

    /** Bouton « Récupérer mes musiques » des Paramètres. */
    fun scanFromSettings() {
        if (_state.value.isScanning || _state.value.importProgress != null) return
        _state.update { it.copy(isScanning = true) }
        viewModelScope.launch {
            try {
                val found = MusicRecovery.findRecoverable(app)
                if (found.isEmpty()) {
                    _state.value = RecoveryUiState()
                    AppMessages.show(app, "Aucune musique à récupérer : tout est déjà dans ta bibliothèque.")
                } else {
                    show(found, fromStartup = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("MusicRecovery", "Recherche impossible", e)
                _state.value = RecoveryUiState()
                AppMessages.show(app, "Impossible de lire le dossier MySound.")
            }
        }
    }

    // Tout est coché par défaut, sauf les doublons (même musique trouvée deux fois).
    private fun show(found: List<RecoverableTrack>, fromStartup: Boolean) {
        _state.value = RecoveryUiState(
            tracks = found,
            selected = found.filterNot { it.isDuplicate }.map { it.location }.toSet(),
            fromStartup = fromStartup
        )
    }

    fun toggle(track: RecoverableTrack) {
        _state.update {
            val selected = if (track.location in it.selected) it.selected - track.location
            else it.selected + track.location
            it.copy(selected = selected)
        }
    }

    fun selectAll(all: Boolean) {
        _state.update { s ->
            s.copy(selected = if (all) s.tracks.orEmpty().map { it.location }.toSet() else emptySet())
        }
    }

    fun dismiss() {
        if (_state.value.importProgress != null) return
        _state.value = RecoveryUiState()
    }

    fun importSelected() {
        val s = _state.value
        val chosen = s.tracks.orEmpty().filter { it.location in s.selected }
        if (chosen.isEmpty() || s.importProgress != null) return
        _state.update { it.copy(importProgress = 0 to chosen.size) }
        viewModelScope.launch {
            val added = try {
                MusicRecovery.import(app, chosen) { done, total ->
                    _state.update { it.copy(importProgress = done to total) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("MusicRecovery", "Import impossible", e)
                -1
            }
            _state.value = RecoveryUiState()
            AppMessages.show(
                app,
                when {
                    added < 0 -> "La récupération a échoué. Réessaie depuis les Paramètres."
                    added == 1 -> "1 musique remise dans ta bibliothèque."
                    else -> "$added musiques remises dans ta bibliothèque."
                }
            )
        }
    }
}
