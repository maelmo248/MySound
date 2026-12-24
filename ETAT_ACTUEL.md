# MySound — état actuel (version 1.3.1)

_Mise à jour : 24 décembre 2026 · version **1.3.1** (versionCode 5), en test sur `dev`._

## Ce qui change dans la v1.3.1

- **Écoute rapide réparée** après un changement de YouTube (refus 403 des adresses visionOS) : client de secours `ios_producer`, adresse vérifiée avant la lecture (`YouTubeStream.isReadable`), lecture par morceaux de 1 Mo (`player/YouTubeChunkedDataSource.kt`).
- L'ordre des clients est maintenant **visionOS → ios_producer → android** partout (ios_producer d'abord pendant 1 h après un refus de visionOS). Les passages plus bas qui ne citent que visionOS et android datent de la v1.2.1.
- **Rapport de la dernière écoute** dans le mode développeur (`data/remote/ListeningReport.kt`).

## Ce qui change dans la v1.3

- **« À suivre » en lecture aléatoire** : ligne discrète au-dessus des boutons, panneau des 3 prochaines musiques ; option dans Paramètres > Personnalisation.
- **Récupération des musiques** après une réinstallation (proposée au démarrage si la bibliothèque est vide, ou Paramètres > Stockage).
- **Mode développeur** : installer n'importe quelle version publiée sur GitHub.
- **Compilation automatique** de l'APK sur GitHub (branches `dev` / `master` et étiquettes `vX.Y`).

Détails ci-dessous et dans `CHANGELOG.md`.

---

## Rappel : ce qui a changé dans la v1.2.1

- **Écoute (aperçu) quasi instantanée.** Elle prenait 15 à 28 s ; elle démarre maintenant presque tout de suite. Ça vaut pour le Top, la recherche et les liens.
- **Recherche par lien YouTube, vidéo répertoriée ou non.** Coller un lien dans la barre de recherche ouvre directement la vidéo. Ça marche avec `youtube.com/watch?v=`, `youtu.be/`, `m.youtube.com`, `music.youtube.com`, `/shorts/`, `/live/` et `/embed/`, avec ou sans `https://` et avec des paramètres comme `&list=`, `&t=` ou `?si=`.
- **Correction importante.** Fin 2026, YouTube ne donne plus de format au client « android » de yt-dlp pour la plupart des clips (erreur « Requested format is not available »). L'app utilise maintenant d'abord le client **visionOS**, qui donne l'audio seul.
- **Messages :** un message s'affiche quand une recherche échoue ou ne donne aucun résultat. Une erreur de format affiche « aucun format audio pour cette vidéo » au lieu de « vidéo plus disponible ».
- **Message d'information « Écoute un peu plus lente » :** il prévient l'utilisateur si YouTube casse l'écoute rapide. L'app continue alors de marcher via yt-dlp (voir « Durée de vie et maintenance »).

## Mesures sur téléphone (13/12/2026)

| Action | v1.2 | v1.2.1 |
|---|---|---|
| Écouter une musique du Top ou d'une recherche | 15 à 28 s | quasi instantané |
| Rechercher par lien (vidéo répertoriée ou non) | impossible | quasi instantané |
| Télécharger une musique | ~10 s | ~10 s |

---

## Fonctionnement technique

### Les clients YouTube (`YouTubeClients.kt`)
L'app installe la dernière version de yt-dlp à chaque démarrage (`updateYoutubeDL`, canal STABLE). Sur Android, il n'y a pas de moteur JavaScript rapide et pas de « PO Token ». Dans ces conditions :
- **visionOS**, client utilisé **en premier** : c'est celui que yt-dlp choisit lui-même dans ce cas. Il donne l'audio seul (m4a).
- **android**, client **de secours** : il n'a plus droit qu'au format 18 (vidéo 360p avec le son), et la plupart des clips ne l'ont plus.

Le secours n'est tenté que si visionOS ne trouve aucun format ou se heurte à la vérification anti-robot. Une vidéo qui en a eu besoin est retenue pendant que l'app est ouverte.

### Écoute : `YtDlpRepository.getStreamUrl`
1. Adresse déjà en cache (90 min) : lecture immédiate.
2. **Requête directe** (`YouTubeDirect.kt`), qui reproduit en Kotlin ce que fait yt-dlp, sans démarrer Python (~7 s de gagnées) :
   - **Session visiteur :** lecture de la page de la vidéo, avec les cookies `SOCS=CAI` (pas de page de consentement en Europe) et `PREF`. Elle donne l'identifiant de visiteur (`VISITOR_DATA`) et des cookies. Sans eux, YouTube répond « Sign in to confirm you're not a bot ». La session est gardée **30 min** : seule la première écoute relit une page.
   - **Requête à l'API « player »** avec l'identité visionOS (android en secours). Elle donne l'adresse de l'audio, plus le titre, la chaîne, la durée et la miniature.
   - **Pub avant la vidéo :** YouTube refuse l'adresse tant que la durée de la pub n'est pas écoulée. La durée est calculée comme dans yt-dlp (`_get_available_at_timestamp`), et l'app attend juste ce qu'il faut avant de lancer le lecteur.
3. Si la requête directe échoue : **yt-dlp** (visionOS, puis android), avec `--print "%(available_at|0)s %(url)s"`. On obtient l'adresse et le moment où YouTube l'accepte, sans rien télécharger.
4. Si le lecteur refuse quand même l'adresse, le second essai automatique passe **par yt-dlp** (`allowDirect = false`).

### Ouverture d'un lien : `YtDlpRepository.getVideoInfo`
La requête directe donne les infos et l'adresse en ~1 s ; l'adresse est mise en cache, sauf si une pub est à attendre. Sinon : un appel yt-dlp (visionOS), puis oEmbed, puis un résultat minimal.

### Téléchargement : `DownloadRepository`
yt-dlp, avec visionOS (`bestaudio[ext=m4a]/bestaudio/best`), puis android en secours (`bestaudio/best`). S'il y a une pub, yt-dlp attend lui-même. La conversion Media3, les tags et l'enregistrement ne changent pas.

---

### Lecture aléatoire et aperçu « À suivre » (`player/AudioPlayerManager.kt`)
- La file aléatoire est calculée à l'avance : la musique choisie, puis toutes les autres de la liste, mélangées. Quand il reste moins de 3 musiques, un nouveau tour mélangé est ajouté (les musiques restantes de l'ancien tour vont à la fin du nouveau).
- `upNext` (StateFlow) donne les 3 prochaines musiques de la file. Il est mis à jour à chaque changement de musique ou de file, et vide quand l'aléatoire est désactivé.
- `playUpNext(song)` : déplace la musique juste après celle en cours, puis la lance.
- Affichage (`ui/components/PlayerComponents.kt`) : `UpNextChip`, ligne discrète au-dessus des boutons du lecteur plein écran ; un appui ouvre `UpNextSheet`, panneau animé avec les 3 prochaines musiques. Option `DisplaySettings.showUpNext` (Paramètres > Personnalisation, activée par défaut).

### Compilation automatique (`.github/workflows/build-apk.yml`)
- À chaque push sur `dev` ou `master` (ou à la main dans l'onglet Actions), GitHub compile l'APK debug avec Java 21. Sa version est `<versionName>-<branche>.<n° de compilation>` (ex. `1.2.1-dev.12`), via `-PversionSuffix`.
- L'APK est joint à la compilation (Artifacts) et publié dans la pré-version `build-<branche>`, remplacée à chaque fois. La mise à jour intégrée de l'app lit `/releases/latest`, qui ignore les pré-versions.
- **Signature :** si le secret `DEBUG_KEYSTORE_BASE64` contient le `debug.keystore` d'Android Studio (en base64), l'APK s'installe par-dessus l'app. Sinon, il faut désinstaller l'app avant de l'installer.

### Récupération des musiques (`util/MusicRecovery.kt`)
- Les musiques sont enregistrées dans le dossier **public** Musique/MySound (MediaStore) : il survit à une désinstallation, contrairement à la bibliothèque (base Room) et aux pochettes (`files/covers`).
- `findRecoverable` cherche, sur **tous les stockages**, l'audio dont le chemin contient un dossier `MySound` (casse ignorée), absent de la bibliothèque. Titre, artiste et durée viennent des tags du fichier (sinon du nom « Artiste - Titre [videoId].m4a »). Même musique trouvée deux fois, ou déjà dans la bibliothèque = **doublon** (décoché par défaut ; on garde coché le fichier du stockage interne, puis le plus gros).
- `import` recrée les `SongEntity` : `videoId` lu dans le nom du fichier, sinon `local_<empreinte>` ; la pochette est extraite du fichier.
- Fenêtre : `ui/components/MusicRecoveryDialog.kt` (`MusicRecoveryHost`, placé dans `MainActivity`). Proposée au démarrage si la bibliothèque est vide ; bouton dans Paramètres > Stockage.
- Depuis décembre 2026, le nom des fichiers téléchargés finit par ` [videoId]`.

### Mode développeur (`ui/screens/DeveloperSection.kt`)
- Interrupteur dans les Paramètres (`util/DeveloperSettings.kt`). Activé, il liste toutes les releases GitHub (`UpdateRepository.listReleases`, API `/releases`, pré-versions comprises) : compilations automatiques (`build-<branche>`) puis versions officielles.
- « Installer » passe par la fenêtre de mise à jour existante (`UpdateViewModel.installVersion`) : téléchargement, vérification de la taille, de l'empreinte, de la signature et du **versionCode** (Android refuse une version plus ancienne par-dessus une plus récente).
- La mise à jour automatique au démarrage lit `/releases/latest`, qui ignore les pré-versions : elle ne propose que les versions officielles.

---

## Durée de vie et maintenance

> **Marche à suivre complète : [`MAINTENANCE_ECOUTE.md`](MAINTENANCE_ECOUTE.md).**

- **Prévenir l'utilisateur :** si l'écoute rapide échoue alors que yt-dlp réussit (signe que YouTube a changé quelque chose, et non d'une coupure réseau), une fenêtre « **Écoute un peu plus lente** » prévient l'utilisateur que l'app marche toujours, juste un peu plus lentement. Elle s'affiche après 2 écoutes concernées pendant la même ouverture de l'app, et au plus une fois par jour (`util/SlowListeningNotice.kt`).

- **Si YouTube change ses règles :** la requête directe (`YouTubeDirect.kt`) utilise des valeurs copiées de **yt-dlp 2026.12.12** (`yt_dlp/extractor/youtube/_base.py` : version du client visionOS, User-Agent…) et reproduit sa façon de faire (session visiteur, calcul de l'attente de pub). yt-dlp se met à jour tout seul, mais pas ces valeurs. Si YouTube change quelque chose, la requête directe échouera et l'app repassera **automatiquement par yt-dlp** : ça restera fonctionnel, juste plus lent (~8 s).
- **Pour remettre la requête directe en route :** il suffit de recopier les nouvelles valeurs (client visionOS, et android) depuis la dernière version de yt-dlp, et de vérifier qu'il n'a pas changé sa façon de faire.
- **Si yt-dlp lui-même est bloqué** par YouTube (ça arrive), ses développeurs corrigent en général en quelques jours, et l'app récupère la correction au démarrage suivant.

### Fichiers modifiés ou ajoutés depuis la v1.2
| Fichier | Rôle |
|---|---|
| `data/remote/YouTubeDirect.kt` | **nouveau** : requête directe à YouTube (session visiteur, API player, attente de pub) |
| `data/remote/YouTubeClients.kt` | **nouveau** : visionOS d'abord, android en secours, mémoire des vidéos concernées |
| `data/remote/YtDlpRepository.kt` | écoute (direct puis yt-dlp), infos d'un lien, détection des liens |
| `data/remote/DownloadRepository.kt` | téléchargement avec visionOS puis android |
| `data/remote/SearchResult.kt` | ajout de `VideoInfo` (infos + adresse du flux d'un lien) |
| `player/AudioPlayerManager.kt` | `rememberStreamUrl` ; second essai de lecture via yt-dlp |
| `viewmodel/SearchViewModel.kt` | lien → ouverture directe de la vidéo ; messages |
| `util/Appmessages.kt` | message clair pour « aucun format disponible » |
| `util/SlowListeningNotice.kt`, `ui/components/SlowListeningNoticeDialog.kt` | **nouveaux** : message « Écoute un peu plus lente » |
| `MainActivity.kt` | affiche ce message |
| `app/build.gradle.kts` | version 1.2.1 (versionCode 3) |
| `MAINTENANCE_ECOUTE.md`, `CLAUDE.md` | **nouveaux** : marche à suivre si YouTube casse l'écoute rapide |
