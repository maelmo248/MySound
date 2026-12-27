package com.mysound.app.data.youtube

import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/** Numéro de version de yt-dlp : une date, ex. « 2026.12.12 », ou « 2026.12.22.232701 » en test. */
data class YtDlpVersion(val name: String) : Comparable<YtDlpVersion> {

    private val parts = name.split('.').map { part -> part.takeWhile(Char::isDigit).toLongOrNull() ?: 0L }

    override fun compareTo(other: YtDlpVersion): Int {
        for (i in 0 until maxOf(parts.size, other.parts.size)) {
            val difference = (parts.getOrElse(i) { 0L }).compareTo(other.parts.getOrElse(i) { 0L })
            if (difference != 0) return difference
        }
        return 0
    }

    /** Âge en jours (0 si la version n'est pas une date). */
    fun ageInDays(now: Long = System.currentTimeMillis()): Long {
        if (parts.size < 3 || parts[0] < 2020) return 0
        val date = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(parts[0].toInt(), parts[1].toInt() - 1, parts[2].toInt())
        }
        return TimeUnit.MILLISECONDS.toDays(now - date.timeInMillis).coerceAtLeast(0)
    }
}
