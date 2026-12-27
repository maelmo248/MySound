package com.mysound.app.data.youtube

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Les fichiers du moteur YouTube : Python et QuickJS (livrés dans l'APK par youtubedl-android), le
 * script engine.py, et les versions de yt-dlp.
 *
 * Chaque version de yt-dlp a son propre fichier. L'ancienne n'est donc jamais écrasée : si une
 * nouvelle version ne démarre pas, on revient tout seul à la précédente.
 */
class EngineFiles(private val context: Context) {

    private val folder = File(context.noBackupFilesDir, "moteur")
    private val libraryFolder = File(context.noBackupFilesDir, "youtubedl-android")
    private val nativeFolder = File(context.applicationInfo.nativeLibraryDir)
    private val prefs = context.getSharedPreferences("mysound_moteur", Context.MODE_PRIVATE)
    private val script = File(folder, "engine.py")
    private val cacheFolder = File(context.cacheDir, "moteur")

    val current: YtDlpVersion?
        get() = prefs.getString(KEY_CURRENT, null)?.let(::YtDlpVersion)?.takeIf { fileOf(it).exists() }

    private val previous: YtDlpVersion?
        get() = prefs.getString(KEY_PREVIOUS, null)?.let(::YtDlpVersion)?.takeIf { fileOf(it).exists() }

    fun fileOf(version: YtDlpVersion) = File(folder, "yt-dlp-${version.name}")

    fun newTempFile() = File(folder, "telechargement.tmp").also { it.delete() }

    /**
     * À appeler avant tout le reste (long la toute première fois : Python est décompressé).
     * Renvoie vrai si yt-dlp vient d'être installé depuis l'APK, donc dans une vieille version.
     */
    @Synchronized
    fun prepare(): Boolean {
        try {
            YoutubeDL.getInstance().init(context)
        } catch (e: YoutubeDLException) {
            throw EngineException(EngineException.Kind.ENGINE, "Python ne s'installe pas : ${e.message}")
        }
        folder.mkdirs()
        val source = context.assets.open("engine.py").use { it.readBytes() }
        if (!script.exists() || !script.readBytes().contentEquals(source)) script.writeBytes(source)
        val isFirstTime = current == null
        if (isFirstTime) installFirstVersion()
        folder.listFiles { f -> f.name.startsWith("yt-dlp-") }
            ?.filter { it != current?.let(::fileOf) && it != previous?.let(::fileOf) }
            ?.forEach { it.delete() }
        return isFirstTime
    }

    /** Celle qu'utilisaient les anciennes versions de MySound, sinon celle livrée dans l'APK. */
    private fun installFirstVersion() {
        val temp = newTempFile()
        val alreadyUpdated = File(libraryFolder, "yt-dlp/yt-dlp")
        if (alreadyUpdated.exists()) {
            alreadyUpdated.copyTo(temp, overwrite = true)
            if (install(temp) != null) return
        }
        context.resources.openRawResource(com.yausername.youtubedl_android.R.raw.ytdlp).use { input ->
            temp.outputStream().use { input.copyTo(it) }
        }
        install(temp) ?: throw EngineException(EngineException.Kind.ENGINE, "yt-dlp ne démarre pas sur ce téléphone")
    }

    /**
     * Essaie [file] pour de vrai (démarrage de yt-dlp), et ne l'installe que s'il fonctionne.
     * Renvoie sa version, ou null s'il ne marche pas.
     */
    @Synchronized
    fun install(file: File): YtDlpVersion? {
        val version = check(file)
        if (version == null) {
            file.delete()
            return null
        }
        val target = fileOf(version)
        target.delete()
        if (!file.renameTo(target)) return null
        val old = current
        prefs.edit().apply {
            putString(KEY_CURRENT, version.name)
            if (old != null && old != version) putString(KEY_PREVIOUS, old.name)
        }.commit()
        return version
    }

    private fun check(file: File): YtDlpVersion? {
        val process = python(script.path, "--check", file.path).redirectErrorStream(true).start()
        val output = StringBuilder()
        val reader = Thread {
            runCatching { process.inputStream.bufferedReader().forEachLine { output.append(it).append('\n') } }
        }.apply { start() }
        reader.join(TimeUnit.SECONDS.toMillis(CHECK_TIMEOUT_SECONDS))
        process.destroy()
        reader.join(1_000)
        val text = output.toString()
        val version = text.lineSequence()
            .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
            .firstOrNull { it.optString("event") == "ready" }
            ?.optString("version")
        if (version.isNullOrBlank()) {
            EngineLog.add("version de yt-dlp refusée : elle ne démarre pas (${text.trim().lines().last().take(200)})")
            return null
        }
        return YtDlpVersion(version)
    }

    /** La version installée ne démarre plus : on revient à la précédente. Faux s'il n'y en a pas. */
    @Synchronized
    fun rollback(): Boolean {
        val broken = current
        val old = previous?.takeIf { it != broken } ?: return false
        EngineLog.add("yt-dlp ${broken?.name} ne démarre pas : retour à ${old.name}")
        prefs.edit().putString(KEY_CURRENT, old.name).putString(KEY_REJECTED, broken?.name).commit()
        broken?.let { fileOf(it).delete() }
        return true
    }

    fun isRejected(version: YtDlpVersion) = prefs.getString(KEY_REJECTED, null) == version.name

    fun reject(version: YtDlpVersion) = prefs.edit().putString(KEY_REJECTED, version.name).apply()

    /** Commande qui garde yt-dlp allumé et attend les demandes (voir engine.py). */
    fun engineCommand(version: YtDlpVersion): ProcessBuilder {
        cacheFolder.mkdirs()
        return python(script.path, fileOf(version).path, cacheFolder.path, File(nativeFolder, "libqjs.so").path)
    }

    /** Même environnement que celui de la bibliothèque youtubedl-android (YoutubeDL.execute). */
    private fun python(vararg arguments: String): ProcessBuilder {
        val pythonHome = File(libraryFolder, "packages/python/usr")
        return ProcessBuilder(File(nativeFolder, "libpython.so").path, *arguments).apply {
            environment().apply {
                put("LD_LIBRARY_PATH", "$pythonHome/lib")
                put("SSL_CERT_FILE", "$pythonHome/etc/tls/cert.pem")
                put("PATH", "${System.getenv("PATH")}:$nativeFolder")
                put("PYTHONHOME", pythonHome.path)
                put("HOME", pythonHome.path)
                put("TMPDIR", context.cacheDir.path)
            }
        }
    }

    private companion object {
        const val KEY_CURRENT = "version"
        const val KEY_PREVIOUS = "version_precedente"
        const val KEY_REJECTED = "version_refusee"
        const val CHECK_TIMEOUT_SECONDS = 90L
    }
}
