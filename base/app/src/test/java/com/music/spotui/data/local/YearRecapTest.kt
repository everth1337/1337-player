package com.music.spotui.data.local

import com.music.spotui.data.local.ListenHistory.Listen
import com.music.spotui.data.local.ListenHistory.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.util.Calendar
import java.util.TimeZone

class YearRecapTest {
    private val zone = TimeZone.getTimeZone("Europe/Moscow")
    private fun at(y: Int, m: Int, d: Int, h: Int = 12) = Calendar.getInstance(zone).apply { clear(); set(y, m - 1, d, h, 0) }.timeInMillis
    private fun listen(at: Long, title: String = "Song", artist: String = "A", min: Long = 3, source: Source = Source.SPOTIFY) =
        Listen(at, "k:$title", title, artist, "Album", "", min * 60_000, source, listOf(artist))

    @Test fun onlyTheYearsOwnListensCountInTheLocalTimeZone() {
        // 23:00 UTC on 31 December is already January in Moscow.
        val edge = at(2027, 1, 1, 2)
        val all = listOf(listen(at(2026, 3, 5)), listen(at(2026, 3, 6), "Other", "B", 10), listen(edge))
        val r = YearRecap.of(all, 2026, zone)
        assertEquals(2, r.listens)
        assertEquals(13L, r.minutes)
        assertEquals(2, r.bestMonth)
        assertEquals(at(2026, 3, 6, 0), r.bestDay!!.startMs)
        assertEquals(10L, r.bestDay!!.minutes)
        assertEquals(listOf(2027, 2026), YearRecap.years(all, zone))
        assertEquals(1, YearRecap.of(all, 2027, zone).listens)
    }

    @Test fun theLongestRunOfDaysIsTheStreak() {
        val all = listOf(1, 2, 3, 10, 11, 20).map { listen(at(2026, 5, it)) } + listen(at(2026, 5, 2), "Again")
        val r = YearRecap.of(all, 2026, zone)
        assertEquals(3, r.streak)
        assertEquals(6, r.activeDays)
        assertEquals(2, r.tracks)
    }

    @Test fun theDayPartIsTheOneWithTheMostMinutes() {
        val all = listOf(listen(at(2026, 5, 1, 9)), listen(at(2026, 5, 1, 9), "B"), listen(at(2026, 5, 2, 1), min = 30))
        assertEquals(YearRecap.DayPart.NIGHT, YearRecap.of(all, 2026, zone).part)
    }

    @Test fun anEmptyYearHasNothingToShow() {
        val r = YearRecap.of(emptyList(), 2026, zone)
        assertEquals(0, r.listens)
        assertNull(r.bestMonth); assertNull(r.bestDay); assertNull(r.part); assertNull(r.sinceMs)
    }

    @Test fun januaryShowsTheYearJustOver() {
        assertEquals(2026, YearRecap.current(at(2027, 1, 15), zone))
        assertEquals(2027, YearRecap.current(at(2027, 2, 1), zone))
        assertEquals(2026, YearRecap.current(at(2026, 12, 22), zone))
    }

    @Test fun downloadsKeptAsOneArtistLineAreSplit() {
        fun read(l: Listen) = ListenHistory.parse(ListenHistory.toLine(l))!!.artists
        assertEquals(listOf("A", "B"), read(listen(1, artist = "A, B", source = Source.DOWNLOAD)))
        assertEquals(listOf("Tyler, The Creator", "Kali Uchis"), read(listen(1, artist = "Tyler, The Creator, Kali Uchis", source = Source.DOWNLOAD)))
        // Spotify gave one artist id for this line: one artist.
        assertEquals(listOf("A, B"), read(listen(1, artist = "A, B")))
    }

    @Test fun theLastListenBeforeTheAppClosedIsRecordedOnce() {
        val dir = File.createTempFile("history", "").apply { delete(); mkdirs() }
        try {
            ListenHistory.open(File(dir, "listen_history.jsonl"))
            File(dir, "listen_history.current").writeText(ListenHistory.toLine(listen(5)))
            ListenHistory.recoverUnfinished()
            ListenHistory.recoverUnfinished()
            assertEquals(listOf(5L), ListenHistory.all().map { it.atMs })
        } finally { dir.deleteRecursively() }
    }
}
