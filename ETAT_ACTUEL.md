# MySound — état actuel de la branche `dev`

_Mise à jour : 13 décembre 2026 · version **1.2.1** (versionCode 3) · branche partie de `master` (v1.2)._

Cette branche contient la version en cours de développement. Elle n'est pas encore publiée en release.

---

## Ce qui change par rapport à `master` (v1.2)

- **Recherche par lien YouTube, vidéo répertoriée ou non.** Coller un lien dans la barre de recherche ouvre directement la vidéo. Ça marche avec `youtube.com/watch?v=`, `youtu.be/`, `m.youtube.com`, `music.youtube.com`, `/shorts/`, `/live/` et `/embed/`, avec ou sans `https://` et avec des paramètres comme `&list=`, `&t=` ou `?si=`.
- **Correction des vidéos sans « format 18 ».** Dans la v1.2, ces vidéos (souvent récentes ou non répertoriées) ne pouvaient être ni écoutées ni téléchargées (erreur « Requested format is not available »). Elles passent maintenant par un client de secours (voir plus bas).
- **Requête directe à YouTube** pour l'écoute et pour l'ouverture d'un lien, sans yt-dlp. yt-dlp reste en secours automatique.
- **Messages :** un message s'affiche quand une recherche échoue ou ne donne aucun résultat. Une erreur de format affiche « aucun format audio pour cette vidéo » au lieu de « vidéo plus disponible ».

## Mesures sur téléphone (13/12/2026)

| Action | Temps |
|---|---|
| Écouter une musique du Top | ~15 s |
| Télécharger une musique du Top | ~10 s |
| Rechercher par lien (vidéo répertoriée ou non) | quasi instantané |
| Télécharger une vidéo ouverte par lien | ~20 s |

## Reste à faire

- **L'écoute des musiques « normales » (Top, recherche) prend encore ~15 s.**
  - La requête directe fonctionne : c'est elle qui rend la recherche par lien instantanée.
  - Pour l'écoute, elle ne fait donc pas encore gagner de temps. Deux hypothèses, pas encore vérifiées :
    1. Le lecteur refuse l'adresse obtenue directement, et le second essai automatique repasse par yt-dlp (~15 s, comme avant).
    2. YouTube refuse la requête directe pour ces vidéos (par exemple des clips de maisons de disques), et l'app passe par yt-dlp.
  - Prochaine étape : un journal de diagnostic consultable **dans l'app**. Logcat n'est pas accessible (Android Studio est utilisé à distance, sans USB).
- Une fois ce point réglé : fusionner dans `master` et publier la release 1.2.1.

---

## Fonctionnement technique

### Pourquoi « format 18 » et « visionOS »
L'app installe la dernière version de yt-dlp à chaque démarrage (`updateYoutubeDL`, canal STABLE). Dans yt-dlp 2026.12, sans « PO Token » (ce que l'app n'a pas), YouTube ne laisse au client **android** que le **format 18** (vidéo 360p avec le son AAC). C'est ce format que l'app a toujours utilisé, et il existe pour la grande majorité des vidéos.

Quand une vidéo n'a pas de format 18, l'app utilise le client **visionOS**. C'est celui que yt-dlp choisit lui-même quand il n'y a pas de moteur JavaScript : il donne l'audio seul (m4a) sans PO Token.

### Écoute (aperçu sans téléchargement) : `YtDlpRepository.getStreamUrl`
1. Adresse déjà en cache (90 min) : lecture immédiate.
2. **Requête directe** (`YouTubeDirect.resolve`) : une requête HTTPS à l'API « player » de YouTube, avec la même identité que yt-dlp. Elle essaie android (format 18), puis visionOS (audio m4a).
3. Si elle échoue : **yt-dlp**, comme avant (client android, puis visionOS si aucun format).
4. Si le lecteur n'arrive pas à lire l'adresse, le second essai automatique passe **forcément par yt-dlp** (`allowDirect = false`).

### Ouverture d'un lien : `YtDlpRepository.getVideoInfo`
1. Requête directe : titre, chaîne, miniature, durée **et** adresse du flux, en ~1 s. L'adresse est mise en cache, donc l'écoute qui suit est immédiate.
2. Sinon, un seul appel yt-dlp (visionOS) qui donne les infos et l'adresse.
3. Sinon, oEmbed (API publique de YouTube), sinon un résultat minimal (miniature standard).

### Téléchargement : `DownloadRepository`
yt-dlp avec le client android (`bestaudio/best`, donc le format 18) comme avant. S'il n'y a aucun format, visionOS prend le relais (`bestaudio[ext=m4a]/bestaudio/best`). La conversion Media3, les tags et l'enregistrement ne changent pas.

### Mémoire des vidéos sans format 18 : `YouTubeClients`
Une vidéo qui a eu besoin de visionOS est retenue pendant que l'app est ouverte. L'écoute et le téléchargement suivants vont directement au bon client, sans le premier essai android qui échoue. Le secours n'est tenté **que** sur une erreur de format : une erreur réseau s'affiche aussi vite qu'avant.

### À surveiller
`YouTubeDirect.kt` contient les identités des clients android et visionOS (version, User-Agent…), copiées de yt-dlp 2026.12.12 (`yt_dlp/extractor/youtube/_base.py`). yt-dlp se met à jour tout seul, mais pas ces valeurs. Si YouTube les rend obsolètes, la requête directe échouera et l'app repassera par yt-dlp : ça restera fonctionnel, juste plus lent. Il suffira alors de recopier les nouvelles valeurs depuis yt-dlp.

### Fichiers modifiés ou ajoutés
| Fichier | Rôle |
|---|---|
| `data/remote/YouTubeDirect.kt` | **nouveau** : requête directe à YouTube |
| `data/remote/YouTubeClients.kt` | **nouveau** : choix du client android / visionOS + mémoire |
| `data/remote/YtDlpRepository.kt` | écoute (direct puis yt-dlp), infos d'un lien, détection des liens |
| `data/remote/DownloadRepository.kt` | téléchargement avec le secours visionOS |
| `data/remote/SearchResult.kt` | ajout de `VideoInfo` (infos + adresse du flux d'un lien) |
| `player/AudioPlayerManager.kt` | `rememberStreamUrl` ; second essai de lecture via yt-dlp |
| `viewmodel/SearchViewModel.kt` | lien → ouverture directe de la vidéo ; messages |
| `util/Appmessages.kt` | message clair pour « aucun format disponible » |
| `app/build.gradle.kts` | version 1.2.1 (versionCode 3) |
