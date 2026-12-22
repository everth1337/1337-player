package com.music.spotui.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalCoversTest {
    private val file = "content://media/external/audio/media/42"

    @Test fun `a saved album cover becomes the file's own`() =
        assertEquals("$file/albumart", LocalCovers.current(file, "content://media/external/audio/albumart/7"))

    @Test fun `other covers stay`() {
        assertEquals("$file/albumart", LocalCovers.current(file, "$file/albumart"))
        assertEquals("https://x/y.jpg", LocalCovers.current(file, "https://x/y.jpg"))
        assertEquals("", LocalCovers.current("file:///a.mp3", ""))
        assertEquals("content://media/external/audio/albumart/7", LocalCovers.current("file:///a.mp3", "content://media/external/audio/albumart/7"))
    }
}
