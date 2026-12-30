package com.music.spotui.data.local

import com.music.spotui.data.local.ListenHistory.Habit
import com.music.spotui.data.local.ListenHistory.Listen
import com.music.spotui.data.local.ListenHistory.Source
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ListenHabitTest {
    private val zone = TimeZone.getTimeZone("Europe/Berlin")
    private fun at(y: Int, m: Int, d: Int, h: Int = 12) = Calendar.getInstance(zone).apply { clear(); set(y, m - 1, d, h, 0) }.timeInMillis
    private fun listen(at: Long, key: String = "local:1", min: Long = 3) = Listen(at, key, "Song", "A", "Album", "", min * 60_000, Source.SPOTIFY)
    private fun habit(now: Long, vararg at: Long) = ListenHistory.habit(at.map { listen(it) }, now, zone)

    @Test fun nothingHeardIsNoRun() = assertEquals(Habit(0, 0), habit(at(2026, 5, 5)))

    @Test fun todayCountsAndADayNotOverYetDoesNotBreakTheRun() {
        assertEquals(Habit(6, 3), habit(at(2026, 5, 5, 20), at(2026, 5, 3), at(2026, 5, 4), at(2026, 5, 5, 1), at(2026, 5, 5, 9)))
        assertEquals(Habit(0, 2), habit(at(2026, 5, 5, 8), at(2026, 5, 3), at(2026, 5, 4)))
        assertEquals(Habit(0, 0), habit(at(2026, 5, 5, 8), at(2026, 5, 2), at(2026, 5, 3)))
    }

    @Test fun theRunGoesOnOverNewYearAndTheClockChange() {
        assertEquals(3, habit(at(2027, 1, 1), at(2026, 12, 30), at(2026, 12, 31), at(2027, 1, 1)).streak)
        // Clocks go forward on 29 March 2026.
        assertEquals(4, habit(at(2026, 3, 30, 0), at(2026, 3, 27), at(2026, 3, 28, 23), at(2026, 3, 29, 3), at(2026, 3, 30, 0)).streak)
    }

    @Test fun aTopSongIsOpenedByItsSpotifyUriWhenAnyListenHasOne() {
        val both = listOf(listen(at(2026, 5, 1)), listen(at(2026, 5, 2), "spotify:track:x"))
        assertEquals("spotify:track:x", ListenHistory.recapOf(both).topTracks.single().uri)
        assertEquals("", ListenHistory.recapOf(both.take(1)).topTracks.single().uri)
    }
}
