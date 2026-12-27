package com.mysound.app.data.youtube

import java.io.IOException

/** Échec d'une demande au moteur YouTube, avec sa raison (les mêmes que dans engine.py). */
class EngineException(val kind: Kind, message: String) : IOException(message) {

    enum class Kind(val mayBeFixedByUpdate: Boolean = false) {
        CANCELLED, STORAGE, PRIVATE, AGE, LIVE, NETWORK, UNAVAILABLE,

        /** YouTube refuse : une version plus récente de yt-dlp sait peut-être faire. */
        REFUSED(mayBeFixedByUpdate = true),
        YOUTUBE(mayBeFixedByUpdate = true),

        /** Le moteur lui-même ne démarre pas, ou ne répond plus. */
        ENGINE(mayBeFixedByUpdate = true)
    }

    companion object {
        fun kindOf(name: String): Kind =
            Kind.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: Kind.YOUTUBE
    }
}
