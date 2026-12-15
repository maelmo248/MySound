# Historique des versions de MySound

## En cours (branche dev) — 15 décembre 2026

### Ajouté
- **Aperçu « À suivre » en lecture aléatoire.** Dans le lecteur plein écran, les 3 prochaines musiques s'affichent sous les boutons (pochette + titre). Un appui lance la musique tout de suite ; celles qu'on saute restent à venir dans la file.
- **Le nouveau tour aléatoire est préparé un peu plus tôt** (quand il reste moins de 3 musiques), pour que l'aperçu soit toujours plein. Les musiques restantes de l'ancien tour passent à la fin du nouveau : aucune ne repasse juste après.
- **Compilation automatique sur GitHub** (`.github/workflows/build-apk.yml`) : à chaque push sur `dev` ou `master`, GitHub compile l'APK debug. Il est dans l'onglet Actions (Artifacts) et dans la pré-version `build-<branche>`. Les pré-versions ne déclenchent pas la mise à jour intégrée de l'app.
- **Fichiers modifiés :** `AudioPlayerManager.kt`, `PlayerViewModel.kt`, `PlayerComponents.kt`.

## 1.2.1 — 13 décembre 2026

### Réglé
- **L'écoute ne marchait plus pour la plupart des clips** (« Requested format is not available »). Fin 2026, YouTube ne donne plus de format au client « android » que l'app utilisait. L'app passe maintenant d'abord par le client **visionOS** (audio seul), et garde « android » en secours.
- **L'écoute (aperçu) prenait 15 à 28 s** : elle est maintenant **quasi instantanée**. Elle passe par une requête directe à YouTube, qui imite yt-dlp sans démarrer Python, avec une session visiteur gardée 30 min.
- **« Lecteur : adresse refusée » avant certains clips.** Quand YouTube met une pub avant la vidéo, il refuse l'adresse pendant la durée de la pub. L'app calcule cette durée comme yt-dlp et attend juste ce qu'il faut, au lieu de se faire refuser puis de tout recommencer.
- **Les vidéos par lien (répertoriées ou non) ne pouvaient être ni écoutées ni téléchargées** : c'est corrigé.
- **Message trompeur « Cette vidéo n'est plus disponible »** affiché pour une simple erreur de format : il est remplacé par un message clair.
- **Une recherche qui échouait n'affichait rien** : un message s'affiche maintenant (échec ou aucun résultat).

### Modifié / ajouté
- **Recherche par lien YouTube :** coller un lien (`youtube.com/watch`, `youtu.be`, `music.youtube.com`, `/shorts/`, `/live/`, `/embed/`…) ouvre directement la vidéo, même non répertoriée. Infos et écoute en ~1 s.
- **Téléchargement :** visionOS d'abord (audio m4a), android en secours. Durée inchangée (~10 s).
- **Écoute de secours par yt-dlp**, si l'écoute rapide échoue : visionOS puis android, avec prise en compte de la pub (`--print available_at`). Si le lecteur refuse une adresse, le 2e essai passe toujours par yt-dlp.
- **Nouveau message « Écoute un peu plus lente »** : il prévient si YouTube casse l'écoute rapide. L'app marche toujours, juste un peu plus lentement. Il s'affiche au plus une fois par jour.
- **Documentation :** `ETAT_ACTUEL.md` (état et fonctionnement), `MAINTENANCE_ECOUTE.md` (que faire si YouTube casse l'écoute rapide) et `CLAUDE.md` (notes pour Claude).
- **Fichiers de code :** nouveaux `YouTubeDirect.kt`, `YouTubeClients.kt`, `SlowListeningNotice.kt` et `SlowListeningNoticeDialog.kt` ; modifiés `YtDlpRepository.kt`, `DownloadRepository.kt`, `AudioPlayerManager.kt`, `SearchViewModel.kt`, `SearchResult.kt`, `Appmessages.kt`, `MainActivity.kt` et `build.gradle.kts` (version 1.2.1, versionCode 3).

## 1.2 — 13 décembre 2026
- Première version de la recherche par lien YouTube : elle ne marchait pas pour les vidéos sans format 18, ce qui est corrigé en 1.2.1.
