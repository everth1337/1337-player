package com.music.spotui.data.offline

import com.music.spotui.data.local.LocalItem
import com.music.spotui.data.local.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadGroupsTest {
    private fun track(id: String, kind: String = OfflineTrack.KIND_MUSIC) =
        OfflineTrack(id, id, "A", "B", "", 1, "", "$id.flac", "", "s", true, 1, 1, kind)
    private fun list(uri: String, type: String, vararg ids: String) = OfflineCollection(uri, type, uri, ids.toSet(), 0)

    @Test fun everySongIsInItsListsOrOnItsOwn() {
        val tracks = listOf("1", "2", "3", "4", "5").map { track(it) } + track("episode:9", OfflineTrack.KIND_PODCAST)
        val phone = LocalPlaylist("p", "Mine", listOf(LocalItem("k", "file:///data/offline/audio/4.flac", "4", "A", "B", 1, "")), 0)
        val groups = DownloadGroups.of(tracks, listOf(list("big", "playlist", "1", "2", "3"), list("liked", "liked", "1", "gone"), list("none", "album", "gone")), listOf(phone))
        // "gone" is not downloaded: not counted, and a list with nothing downloaded is not shown.
        assertEquals(listOf("liked" to 1, "big" to 3, "phone:p" to 1, DownloadGroups.PODCASTS to 1, DownloadGroups.SINGLES to 1), groups.map { it.key to it.count })
        assertEquals(setOf("5"), groups.last().trackIds)
    }

    @Test fun oneGroupIsNotWorthTellingApart() {
        assertTrue(DownloadGroups.of(listOf(track("1")), emptyList(), emptyList()).isEmpty())
        assertTrue(DownloadGroups.of(emptyList(), emptyList(), emptyList()).isEmpty())
    }
}
