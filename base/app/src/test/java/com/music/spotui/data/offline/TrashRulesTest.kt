package com.music.spotui.data.offline

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class TrashRulesTest {
    private val day = 24 * 3_600_000L
    private val now = 100 * day
    private fun song(id: String, at: Long, mb: Long = 10) =
        TrashedTrack(OfflineTrack.fromJson(JSONObject().put("id", id).put("file", "$id.m4a").put("bytes", mb shl 20)), at)

    @Test fun songsStayAWeek() {
        val items = listOf(song("new", now - day), song("lastDay", now - 7 * day), song("old", now - 7 * day - 1))
        assertEquals(setOf("old"), TrashRules.expired(items, free = 10L shl 30, now = now))
    }

    @Test fun aClockMovedBackDeletesNothing() {
        assertEquals(emptySet<String>(), TrashRules.expired(listOf(song("a", now + 30 * day)), 10L shl 30, now))
    }

    @Test fun theOldestGoWhenTheTrashIsTooBig() {
        val items = listOf(song("a", now - 3 * day, 1000), song("b", now - 2 * day, 1000), song("c", now - day, 1000))
        assertEquals(setOf("a"), TrashRules.expired(items, 10L shl 30, now))
    }

    @Test fun lowSpaceTakesOnlyWhatIsNeededOldestFirst() {
        val items = listOf(song("a", now - 3 * day, 60), song("b", now - 2 * day, 60), song("c", now - day, 60))
        assertEquals(setOf("a", "b"), TrashRules.expired(items, 400L shl 20, now))
        // Not known: not a full storage.
        assertEquals(emptySet<String>(), TrashRules.expired(items, 0, now))
    }

    @Test fun daysLeft() {
        assertEquals(7, TrashRules.daysLeft(now, now))
        assertEquals(6, TrashRules.daysLeft(now - day, now))
        assertEquals(1, TrashRules.daysLeft(now - 7 * day, now))
        assertEquals(7, TrashRules.daysLeft(now + day, now))
    }
}
