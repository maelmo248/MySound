# Comment marche MySound (version 1.4)

## L'idée

```
 Recherche ─┐
 Tops ──────┤                ┌──────────────┐
 Écoute ────┼──► YouTube.kt ─► yt-dlp allumé ├──► YouTube
 Téléchar- ─┘                └──────▲───────┘
 gement                             │ mises à jour automatiques
                                  GitHub
```

L'appli ne parle **jamais** elle-même à YouTube. Elle demande à yt-dlp, qui reste allumé en arrière-plan. Quand YouTube change, yt-dlp est corrigé par ses développeurs, et l'appli récupère la correction toute seule.

**Règle d'or :** rien de propre au fonctionnement interne de YouTube dans l'appli (nom de client, version, User-Agent, adresse d'API).

## Écouter une musique

1. Déjà dans la bibliothèque, ou écoutée récemment : lecture immédiate du fichier.
2. Sinon, yt-dlp la télécharge dans le cache, et le lecteur lit le fichier **pendant qu'il se remplit**.

Télécharger, c'est la même chose, puis conversion, pochette et rangement dans `Musique/MySound`.

## Quand YouTube refuse

`engine.py` essaie dans l'ordre :

| Méthode | Ce que c'est |
|---|---|
| **rapide** (2 essais si refus) | choix par défaut de yt-dlp sans JavaScript |
| **élargie** | tout ce que yt-dlp connaît, sans JavaScript ; seulement si la méthode complète n'est pas encore préparée |
| **complète** | choix par défaut de yt-dlp avec JavaScript (QuickJS), sans ce qui vient d'être refusé |
| **tous les moyens** | tout ce que yt-dlp connaît, sans ce qui vient d'être refusé |

Ce qui est refusé est mis de côté 6 h (fichier `refus.json` du cache), et tout est oublié si plus rien ne marche. Si tout échoue, l'appli cherche une version plus récente de yt-dlp, **même de test** (au plus une fois toutes les 3 h), et réessaie.

La méthode complète doit étudier le lecteur JavaScript de YouTube : long la première fois (15 s sur un téléphone très rapide, bien plus sur un petit), puis gardé en mémoire. Elle est donc préparée à l'avance, une fois par jour, quand le moteur est au repos.

## Mises à jour de yt-dlp

- Au plus toutes les 12 h, depuis GitHub (adresses « releases », pas l'API, qui est limitée).
- Empreinte SHA-256 vérifiée, puis **démarrage d'essai** : une version qui ne démarre pas n'est jamais installée.
- La version précédente est gardée, et reprise si la nouvelle ne démarre plus.

## Les fichiers

| Fichier | Rôle |
|---|---|
| `app/src/main/assets/engine.py` | le moteur : garde yt-dlp allumé, choisit la méthode |
| `data/youtube/YouTube.kt` | le seul point d'entrée : recherche, playlist, lien, audio |
| `data/youtube/YtDlpEngine.kt` | démarre le moteur et lui parle (une ligne JSON par message) |
| `data/youtube/YtDlpUpdater.kt` | mises à jour de yt-dlp |
| `data/youtube/EngineFiles.kt` | fichiers et versions de yt-dlp, retour en arrière |
| `data/youtube/AudioCache.kt` | sons reçus de YouTube (250 Mo au plus) |
| `data/youtube/EngineLog.kt` | journal affiché dans le mode développeur |
| `player/ListeningDataSource.kt` | lit un son pendant qu'il arrive |
| `data/remote/DownloadRepository.kt` | conversion, pochette, rangement |
| `tests/moteur/` | tests du moteur avec un faux YouTube |
| `tests/android.sh`, `tests/ecrans.py`, `app/src/androidTest/` | tests sur un Android émulé |

## En cas de panne

1. **Attendre quelques heures et réessayer.** Le plus souvent, yt-dlp est corrigé et l'appli se répare seule.
2. Paramètres > **Moteur YouTube** > « Vérifier maintenant ». Si une erreur rouge s'affiche, c'est la mise à jour qui ne passe pas (connexion, GitHub).
3. Paramètres > Mode développeur > **Journal du moteur YouTube** > Copier, et lire les lignes « méthode … : échec » :

| Raison | Signification |
|---|---|
| `refused` | YouTube refuse l'adresse (403) |
| `youtube` | aucun format, ou « not a bot » (YouTube se méfie de la connexion : essayer sans VPN, ou en 4G) |
| `network` | coupure internet |
| `private`, `age`, `live`, `unavailable` | ça vient de la vidéo, pas de l'appli |

4. Si **toutes** les méthodes échouent pendant plusieurs jours, regarder les problèmes signalés sur https://github.com/yt-dlp/yt-dlp/issues.

## Ce qui demandera un jour une nouvelle version de MySound

- **Python trop vieux.** yt-dlp se met à jour, mais Python (3.12) est figé dans l'APK. Le jour où yt-dlp ne l'acceptera plus (Python 3.12 est maintenu jusqu'en octobre 2028), le journal dira « version de yt-dlp refusée » et l'appli restera sur la dernière version qui marche. Il faudra alors mettre à jour `youtubedl-android` dans `app/build.gradle.kts`, puis vérifier les dossiers utilisés dans `EngineFiles.kt`.
- **Adresses des Tops et des radios** (`Topcatalog.kt`, `HomeViewModel.kt`), si elles changent.

## Compiler et publier

- **À chaque envoi sur `dev` ou `master`**, GitHub lance les tests, puis publie l'APK dans la pré-version `build-dev` ou `build-master`. Si un test échoue, rien n'est publié.
- **Version officielle :** augmenter `versionName` et `versionCode` dans `app/build.gradle.kts`, écrire `.github/release-notes/vX.Y.md`, fusionner `dev` dans `master`, puis créer l'étiquette `vX.Y`. L'APK et les notes sont ajoutés tout seuls.
- **Signature :** le secret `DEBUG_KEYSTORE_BASE64` contient la clé de debug d'Android Studio. Sans elle, l'APK ne s'installe pas par-dessus l'appli existante.
- YouTube refuse souvent les serveurs de GitHub : le test « vrai_youtube » est alors ignoré. **L'écoute réelle se vérifie sur un téléphone.**

## Autres parties de l'appli

- **« À suivre » en lecture aléatoire** (`AudioPlayerManager.kt`) : la file est calculée à l'avance ; `upNext` donne les 3 prochaines musiques.
- **Récupération des musiques** (`util/MusicRecovery.kt`) : après une réinstallation, retrouve les fichiers de `Musique/MySound` grâce au `[videoId]` écrit à la fin de leur nom.
- **Mode développeur** (`DeveloperSection.kt`) : installe n'importe quelle version publiée sur GitHub, et affiche le journal du moteur.
- **Mise à jour de MySound** (`Updaterepository.kt`) : compare la dernière version officielle avec celle installée.
