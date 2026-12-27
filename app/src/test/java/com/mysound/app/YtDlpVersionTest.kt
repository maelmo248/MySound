package com.mysound.app

import com.mysound.app.data.youtube.YtDlpVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YtDlpVersionTest {

    @Test
    fun compare_les_versions() {
        assertTrue(YtDlpVersion("2026.12.12") > YtDlpVersion("2026.8.19"))
        assertTrue(YtDlpVersion("2026.12.12") > YtDlpVersion("2026.08.19"))
        assertTrue(YtDlpVersion("2026.12.22.232701") > YtDlpVersion("2026.12.12")) // version de test
        assertTrue(YtDlpVersion("2027.01.02") > YtDlpVersion("2026.12.22.232701"))
        assertEquals(0, YtDlpVersion("2026.12.6").compareTo(YtDlpVersion("2026.12.06")))
    }

    @Test
    fun age_d_une_version() {
        val day = 24 * 60 * 60 * 1000L
        val now = 1_798_329_600_000L // 27 décembre 2026
        assertEquals(15, YtDlpVersion("2026.12.12").ageInDays(now))
        assertEquals(0, YtDlpVersion("2026.12.27").ageInDays(now + day / 2))
        assertEquals(0, YtDlpVersion("inconnue").ageInDays(now))
    }
}
