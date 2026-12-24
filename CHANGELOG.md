# Historique des versions de MySound

## 1.3.1 (en test sur dev) — 24 décembre 2026

### Réglé
- **Fenêtre « Écoute un peu plus lente ».** Depuis mi-décembre 2026, YouTube refuse (erreur 403) une partie des adresses données au client visionOS, et les demandes du fichier entier sur une adresse toute neuve. yt-dlp n'a pas encore de correction (vérifié jusqu'à sa version de développement du 22/12/2026).
  - **Nouveau client de secours `ios_producer`** (audio seul, sans PO Token ni JavaScript), pour l'écoute rapide, yt-dlp et le téléchargement. Après un refus, il passe devant visionOS pendant 1 h.
  - **Adresse vérifiée avant la lecture** (un seul octet demandé) : si YouTube la refuse, on passe tout de suite au client suivant.
  - **Lecture par morceaux de 1 Mo**, avec le User-Agent du client qui a obtenu l'adresse. Les radios ne changent pas.
- **Téléchargement :** une erreur 403 fait maintenant essayer les autres clients.

### Ajouté
- **Rapport de la dernière écoute** dans Paramètres > Mode développeur (chaque essai et sa durée, avec un bouton Copier).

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
