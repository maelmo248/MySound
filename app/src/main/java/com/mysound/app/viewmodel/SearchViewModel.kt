package com.mysound.app.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mysound.app.MySoundApplication
import com.mysound.app.data.local.SearchHistoryEntity
import com.mysound.app.data.remote.DownloadRepository
import com.mysound.app.data.remote.SearchResult
import com.mysound.app.data.youtube.YouTubeLinks
import com.mysound.app.player.AudioPlayerManager
import com.mysound.app.util.AppMessages
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SearchViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MySoundApplication

    private val downloadRepository = DownloadRepository(application)

    // Même lecteur partagé que le reste de l'appli (mini-lecteur, notification...)
    private val playerManager by lazy { PlayerViewModel.getPlayerManager(application) }

    // videoId de la musique dont l'écoute est en cours de préparation (roue sur sa ligne)
    val streamLoadingVideoId: StateFlow<String?> = AudioPlayerManager.streamLoadingVideoId

    // Écoute d'un résultat sans le télécharger
    fun playPreview(result: SearchResult) = playerManager.playStream(result)

    val recentSearches: StateFlow<List<SearchHistoryEntity>> =
        app.database.searchHistoryDao().getRecent()
            .stateIn(
                viewModelScope,
                kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000),
                emptyList()
            )

    // videoId de toutes les musiques déjà dans la bibliothèque. Comparaison par videoId (et non
    // par titre) : c'est l'identifiant YouTube, unique et exact. Se met à jour tout seul après
    // un téléchargement ou une suppression.
    val downloadedVideoIds: StateFlow<Set<String>> =
        app.database.songDao().getAllVideoIds()
            .map { it.toSet() }
            .stateIn(
                viewModelScope,
                kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000),
                emptySet()
            )

    private val _results = MutableStateFlow<List<SearchResult>>(emptyList())
    val results: StateFlow<List<SearchResult>> = _results.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    // videoId -> progression du téléchargement (0..100), partagée avec l'Accueil
    val downloadProgress: StateFlow<Map<String, Float>> = DownloadRepository.downloadProgress

    fun search(query: String) {
        if (_isLoading.value || query.isBlank()) return

        _isLoading.value = true

        viewModelScope.launch {
            // Lien YouTube collé (vidéo répertoriée OU non répertoriée) : on ouvre directement
            // la vidéo, car une vidéo non répertoriée n'apparaît jamais dans une recherche.
            val linkVideoId = YouTubeLinks.videoIdOf(query)
            runCatching {
                if (linkVideoId != null) listOf(app.youTube.video(linkVideoId)) else app.youTube.search(query)
            }
                .onSuccess {
                    _results.value = it
                    if (it.isEmpty()) AppMessages.show(app, "Aucun résultat pour « $query »")
                }
                .onFailure {
                    _results.value = emptyList()
                    AppMessages.show(app, "La recherche a échoué.\n${AppMessages.reason(it)}")
                }

            // On insère l'historique
            app.database.searchHistoryDao().insert(
                SearchHistoryEntity(query = query, timestamp = System.currentTimeMillis())
            )

            _isLoading.value = false // Désactive le chargement
        }
    }

    fun clearHistory() {
        viewModelScope.launch { app.database.searchHistoryDao().clearAll() }
    }

    fun removeHistoryEntry(query: String) {
        viewModelScope.launch { app.database.searchHistoryDao().deleteByQuery(query) }
    }

    fun download(result: SearchResult) {
        // Toute la logique (vérifications, erreurs, nettoyage) est dans DownloadRepository
        viewModelScope.launch { downloadRepository.downloadToLibrary(result) }
    }
}