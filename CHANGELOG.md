# Historique des versions de MySound

## 1.4 (en test sur dev) — 27 décembre 2026

### Réglé
- **L'appli cassait à chaque changement de YouTube.** Elle imposait à yt-dlp une « identité » écrite dans le code (`android`, puis `visionos`, puis `ios_producer`), et passait souvent par une copie de YouTube écrite à la main. yt-dlp se mettait à jour, mais l'appli l'empêchait d'en profiter. Maintenant, **yt-dlp décide de tout**, et plus rien dans l'appli ne dépend du fonctionnement interne de YouTube.
- **Mise à jour de yt-dlp invisible quand elle échouait** : l'état est affiché dans Paramètres > Moteur YouTube, avec un bouton « Vérifier maintenant ».
- **README :** le bouton de téléchargement donnait encore la version 1.0. Il mène maintenant à la dernière version.

### Modifié
- **yt-dlp reste allumé** en arrière-plan au lieu d'être relancé à chaque demande (il s'éteint après 15 min sans rien faire). Recherche, Tops, écoute et téléchargement utilisent ce même moteur.
- **Écouter = lire le fichier que yt-dlp est en train de télécharger.** Le lecteur ne parle plus jamais à YouTube. Réécouter une musique est instantané, et télécharger une musique qu'on vient d'écouter ne redemande rien à YouTube.
- **Quand YouTube refuse**, l'appli essaie d'autres méthodes de yt-dlp, retient quelques heures celles qui sont refusées, puis cherche une version plus récente de yt-dlp (même de test) et réessaie toute seule.
- **Une nouvelle version de yt-dlp est essayée avant d'être installée**, et l'ancienne est gardée : si la nouvelle ne démarre pas, l'appli revient à la précédente.
- **Tests automatiques** à chaque envoi sur GitHub (moteur, puis appli sur un Android émulé). S'ils échouent, aucun APK n'est publié.

### Supprimé
- `YouTubeDirect`, `YouTubeClients`, `YouTubeStream`, `YouTubeChunkedDataSource`, `YtDlpRepository`, `ListeningReport`, et la fenêtre « Écoute un peu plus lente ».
- Code et fichiers jamais utilisés (exemples de tests, couleurs, règles de sauvegarde, bibliothèque de permissions).
- `ETAT_ACTUEL.md` et `MAINTENANCE_ECOUTE.md`, remplacés par `FONCTIONNEMENT.md`.

## 1.3.1 — 24 décembre 2026 (jamais publiée, remplacée par la 1.4)
- Client de secours `ios_producer` après des refus (erreur 403) de YouTube, lecture par morceaux de 1 Mo.

## 1.3 — 15 décembre 2026

### Ajouté
- **« À suivre » en lecture aléatoire.** Dans le lecteur plein écran, une ligne discrète au-dessus des boutons montre la prochaine musique (icône file d'attente, mini-pochette, titre). Un appui ouvre un panneau qui glisse depuis le bas avec les 3 prochaines musiques ; un appui sur l'une d'elles la lance tout de suite (celles qu'on saute restent à venir). Le panneau se ferme avec la flèche, un appui à côté, un glissement vers le bas ou le bouton retour. Option pour l'afficher ou non dans Paramètres > Personnalisation (activée par défaut).
- **Le nouveau tour aléatoire est préparé un peu plus tôt** (quand il reste moins de 3 musiques), pour que l'aperçu soit toujours plein. Les musiques restantes de l'ancien tour passent à la fin du nouveau : aucune ne repasse juste après.
- **Compilation automatique sur GitHub** (`.github/workflows/build-apk.yml`) : à chaque push sur `dev` ou `master`, GitHub compile l'APK debug. Il est dans l'onglet Actions (Artifacts) et dans la pré-version `build-<branche>`. Les pré-versions ne déclenchent pas la mise à jour intégrée de l'app.
- **Récupérer ses musiques après une réinstallation.** Les fichiers restent dans le dossier MySound du téléphone ; seule la bibliothèque était perdue. Au démarrage, si la bibliothèque est vide, l'app propose de les remettre (liste à cocher, tout coché sauf les doublons). Aussi disponible dans Paramètres > Stockage > « Récupérer mes musiques ». Tous les dossiers nommés MySound sont parcourus (stockage interne et carte SD) ; une musique présente deux fois est signalée comme doublon. Les playlists, elles, ne sont pas récupérables.
- **Identifiant YouTube dans le nom des fichiers** téléchargés (« Artiste - Titre [videoId].m4a ») : une future récupération retrouvera la vidéo exacte.
- **Mode développeur** (Paramètres) : liste toutes les versions publiées sur GitHub (versions officielles et compilations automatiques des branches) et permet de les installer. Une version plus ancienne que celle installée est refusée par Android (il faut désinstaller d'abord).
- **Numéro de compilation :** les APK compilés par GitHub depuis une branche portent une version du type `1.3-dev.12`, affichée dans les Paramètres.
- **Version officielle :** créer la release `vX.Y` sur GitHub (étiquette sur `master`) fait compiler l'APK signé et le joint à la release, avec les notes de `.github/release-notes/vX.Y.md` si sa description est vide.
- **Version 1.3** (versionCode 4).
- **Fichiers :** modifiés `AudioPlayerManager.kt`, `PlayerViewModel.kt`, `PlayerComponents.kt`, `DownloadRepository.kt`, `SongDao.kt`, `Updaterepository.kt`, `Updateviewmodel.kt`, `Updatedialog.kt`, `Settingsscreen.kt`, `MainActivity.kt`, `app/build.gradle.kts` ; nouveaux `util/MusicRecovery.kt`, `viewmodel/MusicRecoveryViewModel.kt`, `ui/components/MusicRecoveryDialog.kt`, `util/DeveloperSettings.kt`, `ui/screens/DeveloperSection.kt`.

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
