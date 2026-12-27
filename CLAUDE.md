# MySound — notes pour Claude

App Android de musique (Kotlin, Jetpack Compose, Media3). Tout ce qui vient de YouTube passe par yt-dlp.

- Le développeur parle **français** : réponds en français, simplement, avec des schémas quand ça aide.
- **Explique ton plan avant de coder** et attends son accord. Il teste sur son téléphone, sans Logcat : le journal est dans l'appli (Paramètres > Mode développeur > « Journal du moteur YouTube » > Copier).
- Travaille sur la branche **`dev`**. On ne passe sur **`master`** et on ne fait de release qu'après sa validation.
- Lis **`FONCTIONNEMENT.md`** avant de toucher à l'écoute, à la recherche ou au téléchargement.

## Règle d'or

**Ne jamais écrire dans l'appli quoi que ce soit de propre au fonctionnement interne de YouTube** : nom de « client » (`visionos`, `android`…), version, User-Agent, adresse d'API, forme des adresses de flux. C'est ce qui a cassé l'appli en décembre 2026, plusieurs fois. yt-dlp s'en occupe et se met à jour tout seul. Si YouTube casse quelque chose, la solution n'est PAS d'ajouter un client : suis « En cas de panne » dans `FONCTIONNEMENT.md`.
