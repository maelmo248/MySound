package com.mysound.app

import android.app.Application
import android.util.Log
import com.mysound.app.data.local.AppDatabase
import com.mysound.app.data.remote.DownloadRepository
import com.mysound.app.data.repository.TopRepository
import com.mysound.app.data.youtube.AudioCache
import com.mysound.app.data.youtube.YouTube
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MySoundApplication : Application() {

    val database by lazy { AppDatabase.getInstance(this) }

    // Partagés par toute l'appli : un seul moteur yt-dlp, un seul cache de sons
    val youTube by lazy { YouTube(this) }
    val audioCache by lazy { AudioCache(this, youTube) }

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO +
            CoroutineExceptionHandler { _, e -> Log.e("MySound", "Erreur au démarrage", e) }
    )

    override fun onCreate() {
        super.onCreate()
        // Supprime les fichiers temporaires laissés par un téléchargement interrompu
        scope.launch { DownloadRepository.cleanupTempFiles(this@MySoundApplication) }
        scope.launch {
            youTube.prepare()
            // Peu après le démarrage (laisse l'accueil s'afficher d'abord) : met à jour les Tops
            // si leur dernière vérification date de plus d'un jour.
            delay(5_000)
            TopRepository(this@MySoundApplication).syncAllTops()
        }
    }
}
