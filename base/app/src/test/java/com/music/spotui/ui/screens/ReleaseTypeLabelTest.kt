package com.music.spotui.ui.screens

import app.myspoti.engine.R
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseTypeLabelTest {
    @Test fun spotifysTypesHaveTheAppsWords() {
        assertEquals(R.string.album_type_single, releaseTypeLabel("SINGLE"))
        assertEquals(R.string.album_type_ep, releaseTypeLabel("ep"))
        assertEquals(R.string.album_type_compilation, releaseTypeLabel("Compilation"))
        assertEquals(R.string.album_type_album, releaseTypeLabel("ALBUM"))
        assertEquals(R.string.album_type_album, releaseTypeLabel(""))
    }

    @Test fun aFollowedShowIsAPodcast() {
        assertEquals(R.string.album_type_podcast, releaseTypeLabel("ALBUM", "show"))
        assertEquals(R.string.album_type_podcast, releaseTypeLabel("", "episode"))
    }
}
