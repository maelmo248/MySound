package com.mysound.app

import com.mysound.app.data.youtube.YouTubeLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubeLinksTest {

    @Test
    fun reconnait_les_liens() {
        listOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "youtube.com/watch?list=PL123&v=dQw4w9WgXcQ&t=12",
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            "m.youtube.com/watch?v=dQw4w9WgXcQ",
            " https://youtu.be/dQw4w9WgXcQ?si=abc ",
            "https://www.youtube.com/shorts/dQw4w9WgXcQ",
            "https://www.youtube.com/live/dQw4w9WgXcQ?feature=share"
        ).forEach { assertEquals(it, "dQw4w9WgXcQ", YouTubeLinks.videoIdOf(it)) }
    }

    @Test
    fun laisse_passer_les_recherches() {
        listOf(
            "daft punk", "daftpunk", "", "https://exemple.fr/watch?v=dQw4w9WgXcQ",
            "https://www.youtube.com/watch?v=court", "https://notyoutube.com/watch?v=dQw4w9WgXcQ"
        ).forEach { assertNull(it, YouTubeLinks.videoIdOf(it)) }
    }
}
