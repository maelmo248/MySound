# Maintenance : l'écoute est redevenue lente (YouTube a changé quelque chose)

Ce guide est écrit pour un futur Claude, ou pour n'importe qui, appelé pour remettre en route
l'**écoute rapide** de MySound. Il résume tout ce qui a été compris le 13/12/2026 (version
1.2.1). Lis-le en entier avant de toucher au code.

---

## 0. Comment travailler avec le développeur (important)

- Il parle **français** : réponds en français, simplement, sans jargon inutile.
- **Explique ton plan AVANT de coder** et attends son accord.
- Il développe dans Android Studio **à distance (RDP)**, sans accès USB au téléphone : **pas de Logcat**. Pour savoir ce qui se passe sur le téléphone, il faut un diagnostic affiché **dans l'app** (voir § 5).
- Donne-lui des tests **précis**, en tableau : « fais ceci, envoie-moi la capture de cela ».
- Branches : on travaille sur **`dev`**. On ne fusionne dans **`master`** et on ne fait la release qu'**après sa validation** sur le téléphone (voir § 7).

---

## Mise à jour du 24/12/2026 (v1.3.1) — à lire en premier

- **Ce que YouTube a changé (mi-décembre 2026) :** une partie des adresses visionOS répond 403 (test A/B qui exige un PO Token, d'après des signalements sur GitHub : deniscerri/ytdlnis#1571, rc4dave-hub/NewPipe#3), et les demandes sans fin (`Range` absent ou `bytes=0-`) sont refusées sur une adresse neuve (vanflick/vanflick#16).
- **yt-dlp n'avait rien corrigé :** aucune différence côté YouTube entre 2026.12.12 et la version de développement 2026.12.22. Penser à regarder aussi les versions de développement (`pip download --pre`) et les signalements.
- **Réparation :** client `ios_producer` en 1er secours (valeurs de yt-dlp 2026.12.12), `YouTubeStream.isReadable` (vérifie l'adresse avant de la donner au lecteur), `YouTubeChunkedDataSource` (lecture par morceaux de 1 Mo).
- **Diagnostic :** le rapport d'écoute est maintenant **permanent** (`data/remote/ListeningReport.kt`) : Paramètres > Mode développeur > « Rapport de la dernière écoute » > Copier. Plus besoin d'ajouter le code du § 5.
- **Si ios_producer est refusé à son tour :** `web`, `mweb`, `ios`, `android_vr` exigent un PO Token et `tv*` du JavaScript. Attendre yt-dlp, ou regarder comment NewPipe lit le SABR.
- **Release :** GitHub compile et signe maintenant l'APK (`.github/workflows/build-apk.yml`) ; le § 7 sur l'APK construit sur le PC ne sert plus.

---

## 1. Symptômes

- **Dans l'app :** la fenêtre « **Écoute un peu plus lente** » s'affiche (`util/SlowListeningNotice.kt`). Elle apparaît quand, deux fois pendant la même ouverture de l'app, l'écoute rapide a échoué alors que yt-dlp a réussi.
- **Côté utilisateur :** l'écoute d'une musique (Top, recherche) prend **~8 s ou plus** au lieu d'être quasi instantanée.
- **Si même yt-dlp échoue** (écoute ou téléchargement impossibles), c'est un autre problème : voir § 6.

---

## 2. Comment marche l'écoute (v1.2.1)

Fichiers (dans `app/src/main/java/com/mysound/app/`) :

| Fichier | Rôle |
|---|---|
| `data/remote/YouTubeDirect.kt` | **écoute rapide** : imite yt-dlp en Kotlin, sans démarrer Python |
| `data/remote/YouTubeClients.kt` | clients utilisés par yt-dlp : `visionos` d'abord, `android` en secours |
| `data/remote/YtDlpRepository.kt` | `getStreamUrl` (écoute), `getVideoInfo` (lien collé), recherche, Tops |
| `data/remote/DownloadRepository.kt` | téléchargement (toujours par yt-dlp) |
| `player/AudioPlayerManager.kt` | lecteur ; si l'adresse est refusée → **2e essai via yt-dlp** (`allowDirect = false`) |
| `util/SlowListeningNotice.kt` + `ui/components/SlowListeningNoticeDialog.kt` | message « Écoute un peu plus lente » |

Écoute (`YtDlpRepository.getStreamUrl`) :
1. Adresse déjà en cache (90 min) : lecture immédiate.
2. **`YouTubeDirect.resolve`** :
   - **Session visiteur** (`newSession`) : `GET https://www.youtube.com/watch?v=ID&bpctr=9999999999&has_verified=1` avec les en-têtes de yt-dlp et les cookies `SOCS=CAI; PREF=hl=en&tz=UTC`. On en tire `VISITOR_DATA` et les cookies `Set-Cookie`. La session est gardée 30 min.
   - **`POST https://www.youtube.com/youtubei/v1/player?prettyPrint=false`** avec l'identité **visionOS**, puis **android** en secours. En-têtes : `X-YouTube-Client-Name`, `X-YouTube-Client-Version`, `Origin`, `User-Agent`, `X-Goog-Visitor-Id`, `Cookie`.
   - **Choix du format :** visionOS donne l'audio seul (m4a de préférence) ; android ne donne que l'itag 18. On ignore les adresses chiffrées (`signatureCipher`) et celles qui ont un paramètre `n` (il faudrait du JavaScript).
   - **Pub avant la vidéo :** `prerollWaitSeconds`, copie de `_get_available_at_timestamp` de yt-dlp. YouTube refuse l'adresse (HTTP 403) tant que la durée de la pub n'est pas écoulée, donc on attend avant de lancer le lecteur.
3. Sinon : **yt-dlp** (`visionos`, puis `android`), avec `--print "%(available_at|0)s %(url)s"`, puis attente de la pub si besoin. C'est ici que `SlowListeningNotice.onSlowListen` est appelé.

**Le chemin lent (yt-dlp) doit toujours rester en place** : c'est lui qui garde l'app fonctionnelle quand l'écoute rapide casse. yt-dlp est mis à jour automatiquement à chaque démarrage de l'app (`MySoundApplication`, `updateYoutubeDL(STABLE)`).

---

## 3. Ce qu'on sait de YouTube et de yt-dlp (au 13/12/2026, yt-dlp 2026.12.12)

- **Sur Android, yt-dlp n'a pas de moteur JavaScript rapide.** La bibliothèque youtubedl-android passe `--js-runtimes quickjs:…` (QuickJS, très lent) et `--no-cache-dir`.
- **Le client par défaut de yt-dlp sans JavaScript est visionOS** (`_DEFAULT_JSLESS_CLIENTS = ('visionos',)` dans `_video.py`) : pas de PO Token exigé, pas de lecteur JavaScript nécessaire, audio seul disponible.
- **android** : sans PO Token, YouTube ne lui laisse que l'**itag 18**, et depuis fin 2026 il ne le donne plus pour la plupart des clips (« Requested format is not available »).
- **android_vr** : tous les formats sont refusés (403) depuis le 17/08/2026, d'après un commentaire dans yt-dlp.
- **web, mweb, tv…** ont besoin de JavaScript (défis `n`/signature) et/ou d'un PO Token : inutilisables ici.
- **Sans identifiant de visiteur ni cookies**, l'API player répond `LOGIN_REQUIRED : Sign in to confirm you're not a bot`.
- **En Europe**, sans le cookie `SOCS=CAI`, YouTube peut renvoyer vers une page de consentement.
- **Pub avant la vidéo :** l'adresse est refusée (le lecteur affiche `ERROR_CODE_IO_BAD_HTTP_STATUS`) tant que la durée de la pub n'est pas écoulée.

---

## 4. Procédure de réparation

L'écoute rapide copie des valeurs et des comportements de **yt-dlp 2026.12.12**. yt-dlp, lui, est sûrement déjà corrigé (l'app continue de marcher par lui). La réparation consiste donc presque toujours à **reprendre ce que fait la dernière version de yt-dlp**.

1. **Récupérer la dernière version et la version de référence de yt-dlp.** pip fonctionne dans l'environnement de Claude, mais YouTube et Maven y sont bloqués :
   ```bash
   mkdir -p /tmp/ytdlp && cd /tmp/ytdlp
   pip download -q --no-deps yt-dlp -d new && pip download -q --no-deps "yt-dlp==2026.12.12" -d old
   for d in new old; do (cd $d && unzip -qo *.whl 'yt_dlp/*'); done
   ```
2. **Voir ce qui a changé** entre les deux versions :
   ```bash
   diff old/yt_dlp/extractor/youtube/_base.py  new/yt_dlp/extractor/youtube/_base.py
   diff old/yt_dlp/extractor/youtube/_video.py new/yt_dlp/extractor/youtube/_video.py | less
   grep -n "_DEFAULT_JSLESS_CLIENTS\|_DEFAULT_CLIENTS =" new/yt_dlp/extractor/youtube/_video.py
   cd new && python3 -c "from yt_dlp.extractor.youtube._base import INNERTUBE_CLIENTS as C; import pprint; pprint.pprint({k: C[k] for k in ('visionos','android')})"
   ```
   Points à regarder dans yt-dlp :
   - `_base.py` : `INNERTUBE_CLIENTS` (versions, User-Agent, `GVS_PO_TOKEN_POLICY`, `REQUIRE_JS_PLAYER`), `generate_api_headers`, `_call_api`, `_extract_context`, `_initialize_consent`, `_initialize_pref`, `_extract_visitor_data`.
   - `_video.py` : `_DEFAULT_JSLESS_CLIENTS`, `_extract_player_response`, `_generate_player_context`, `_extract_player_responses` (d'où vient `visitor_data`), `_download_initial_webpage`, `gvs_pot_required` et le traitement des formats (exception de l'itag 18, défi `n`), `_get_available_at_timestamp`.
   - `utils/networking.py` : `std_headers` (en-têtes de la lecture de la page).
3. **Mettre à jour le code** selon ce qui a changé :
   - **Nouvelle version ou User-Agent d'un client** → objets `VISIONOS` / `ANDROID` dans `YouTubeDirect.kt`.
   - **yt-dlp a changé de client sans JavaScript** (nouveau `_DEFAULT_JSLESS_CLIENTS`) → ajouter ce client dans `YouTubeDirect.kt` (en premier dans `resolve`) **et** dans `YouTubeClients.kt` (constantes et ordre). Vérifier `DownloadRepository` (choix du format selon le client). Critères : `REQUIRE_JS_PLAYER: False`, pas de PO Token exigé pour les formats https, adresses sans paramètre `n`.
   - **yt-dlp envoie quelque chose de nouveau** (en-tête, champ du corps de la requête, cookie, autre page à lire) → le reproduire dans `newSession` / `fetch`.
   - **Nouvelle façon de calculer l'attente de pub** → `prerollWaitSeconds`.
4. **Ne jamais supprimer le chemin yt-dlp ni le 2e essai** du lecteur.
5. **Faire tester sur le téléphone** avec le diagnostic du § 5, puis release (§ 7).

---

## 5. Diagnostic sur le téléphone (sans Logcat)

L'environnement de Claude ne peut joindre ni YouTube ni Maven : impossible d'y compiler l'app ou d'essayer les requêtes. **Tout se vérifie sur le téléphone du développeur.**

La méthode qui a marché le 13/12/2026 consiste à ajouter un **rapport d'écoute temporaire** affiché dans une fenêtre, puis à le retirer avant la release :
- **`util/TestReport.kt`** : un objet avec `begin(titre)`, `add(ligne)` et `finish(dernière ligne)`, plus un `MutableStateFlow<String?>` qui contient le texte du rapport. Les durées viennent de `SystemClock.elapsedRealtime()`.
- **`ui/components/TestReportDialog.kt`** : un `AlertDialog` qui affiche ce texte. Il est appelé dans `MainActivity`, à côté de `UpdateDialogHost`.
- **Points d'accroche :**
  - `AudioPlayerManager.startStream` : `begin`, ou « 2e essai » si `streamRetried`.
  - « adresse prête après X s ».
  - `onIsPlayingChanged(true)` → `finish("SON après X s")`.
  - `onPlayerError` → « lecteur : adresse refusée (code) ».
  - `YouTubeDirect.fetch` / `newSession` : résultat et durée de chaque essai, raison du refus.
  - `YtDlpRepository.getStreamUrl` : chaque essai yt-dlp avec son client et sa durée.

Tests à demander, une capture de la fenêtre à chaque fois :

| N° | Test |
|---|---|
| 1 | Top : écouter une musique **pas encore téléchargée** |
| 2 | Top : écouter une autre musique |
| 3 | Recherche « soprano » : écouter le 1er résultat |
| 4 | Coller le lien d'une vidéo non téléchargée, puis l'écouter |
| 5 | Télécharger une musique, puis l'écouter depuis la Bibliothèque |

Comment lire les lignes :
- **`direct visionos : refusé (… LOGIN_REQUIRED … not a bot)`** → la session visiteur ne suffit plus : regarder ce que yt-dlp envoie de plus.
- **`direct … : aucun format`** → le client n'a plus de format utilisable sans PO Token ni JavaScript : changer de client.
- **`lecteur : adresse refusée (ERROR_CODE_IO_BAD_HTTP_STATUS)`** → 403 : attente de pub mal calculée, ou PO Token désormais exigé pour ce client.
- **`yt-dlp visionos : échec`** → voir § 6.

---

## 6. Si même yt-dlp échoue

- L'app met yt-dlp à jour à chaque démarrage. Ses développeurs corrigent en général en quelques jours : vérifier les issues de yt-dlp sur GitHub.
- Si `visionos` ne marche plus du tout dans yt-dlp, regarder quel client yt-dlp utilise maintenant par défaut sans JavaScript, et mettre à jour `YouTubeClients.kt`.
- Si une nouvelle version de yt-dlp exige une version de Python plus récente que celle embarquée par youtubedl-android : mettre à jour `io.github.junkfood02.youtubedl-android:library` dans `app/build.gradle.kts`.

---

## 7. Release

1. **Version :** augmenter `versionName` **et** `versionCode` dans `app/build.gradle.kts`. L'updater de l'app (`data/update/Updaterepository.kt`) compare le **tag** de la dernière release GitHub avec la `versionName` installée, chiffre par chiffre : le tag doit donc être plus grand que la dernière release.
2. **Signature :** l'APK doit être construit **par le développeur sur son PC**. Les APK sont signés avec la clé de debug d'Android Studio, et un APK signé avec une autre clé serait refusé par l'updater (« pas signé avec la même clé »).
3. **Git :** pousser sur `dev`, faire valider sur le téléphone, puis avancer `master` jusqu'à `dev`.
4. **Release :** la session Claude **ne peut pas créer de release GitHub** (refusé par GitHub pour ce type de session). Donne au développeur un lien pré-rempli, et il glisse l'APK (`app/build/outputs/apk/debug/app-debug.apk`) avant de cliquer Publish :
   `https://github.com/maelmo248/MySound/releases/new?tag=vX.Y.Z&target=master&title=MySound+X.Y.Z&body=...` (corps encodé pour une URL).

---

## 8. Notes sur l'environnement (pour Claude)

- **Projet local :** `C:\Users\Maelm\AndroidStudioProjects\MySound (7)\MySound` (dossier connecté, accessible par `device_bash` sous `$HOME/mnt/MySound`).
- **Fins de ligne :** beaucoup de fichiers sont en CRLF sur Windows. Utilise `git -c core.autocrlf=true status` dans la VM, sinon ils apparaissent tous comme « modifiés ».
- **Push :** la VM du PC ne peut pas pousser sur GitHub (pas d'identifiants). Pousse depuis un clone dans l'environnement cloud de Claude (dépôt ajouté avec accès « push »), puis resynchronise le dépôt local : `git fetch`, `git reset origin/dev` (ne touche pas au contenu des fichiers).
- **Git dans le dossier connecté :** il faut l'autorisation de suppression, sinon git laisse des fichiers `.lock` derrière lui.
