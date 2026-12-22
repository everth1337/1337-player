package com.music.spotui.data.local

import java.util.Calendar
import java.util.TimeZone

/** A calendar year of listening on this phone, from [ListenHistory]. */
data class YearRecap(
    val year: Int,
    val minutes: Long,
    val listens: Int,
    val tracks: Int,
    val artists: Int,
    val topTracks: List<ListenHistory.Ranked>,
    val topArtists: List<ListenHistory.Ranked>,
    val topAlbums: List<ListenHistory.Ranked>,
    /** Minutes per month, January first. */
    val months: List<Long>,
    /** The day with the most minutes (its local midnight, epoch ms), null without listens. */
    val bestDay: ListenHistory.Week?,
    val activeDays: Int,
    /** The longest run of days in a row with a listen. */
    val streak: Int,
    val part: DayPart?,
    /** The year's first counted listen: the history starts when the player was installed. */
    val sinceMs: Long?,
) {
    enum class DayPart { MORNING, DAY, EVENING, NIGHT }

    /** The month (0..11) with the most minutes, null when there are none. */
    val bestMonth: Int? get() = months.indices.maxByOrNull { months[it] }?.takeIf { months[it] > 0 }

    companion object {
        /** The years with listens, newest first. */
        fun years(listens: List<ListenHistory.Listen>, zone: TimeZone = TimeZone.getDefault()): List<Int> {
            val cal = Calendar.getInstance(zone)
            return listens.mapTo(HashSet()) { cal.timeInMillis = it.atMs; cal.get(Calendar.YEAR) }.sortedDescending()
        }

        /** The year to show first: this one, but in January the year just over, when it has listens. */
        fun current(nowMs: Long = System.currentTimeMillis(), zone: TimeZone = TimeZone.getDefault()): Int {
            val cal = Calendar.getInstance(zone).apply { timeInMillis = nowMs }
            return cal.get(Calendar.YEAR) - if (cal.get(Calendar.MONTH) == Calendar.JANUARY) 1 else 0
        }

        fun of(all: List<ListenHistory.Listen>, year: Int, zone: TimeZone = TimeZone.getDefault()): YearRecap {
            val cal = Calendar.getInstance(zone)
            val months = LongArray(12)
            val parts = LongArray(DayPart.entries.size)
            // Day of the year → minutes; the day's own midnight is worked out for the best one only.
            val days = java.util.TreeMap<Int, Long>()
            val list = all.filter { l ->
                cal.timeInMillis = l.atMs
                if (cal.get(Calendar.YEAR) != year) return@filter false
                months[cal.get(Calendar.MONTH)] += l.playedMs
                days.merge(cal.get(Calendar.DAY_OF_YEAR), l.playedMs) { a, b -> a + b }
                val part = when (cal.get(Calendar.HOUR_OF_DAY)) {
                    in 5..11 -> DayPart.MORNING
                    in 12..17 -> DayPart.DAY
                    in 18..22 -> DayPart.EVENING
                    else -> DayPart.NIGHT
                }
                parts[part.ordinal] += l.playedMs
                true
            }
            var streak = 0
            var run = 0
            var before = Int.MIN_VALUE
            for (day in days.keys) {
                run = if (day == before + 1) run + 1 else 1
                streak = maxOf(streak, run)
                before = day
            }
            val best = days.maxByOrNull { it.value }?.let { (day, ms) ->
                cal.clear()
                cal.set(Calendar.YEAR, year)
                cal.set(Calendar.DAY_OF_YEAR, day)
                ListenHistory.Week(cal.timeInMillis, ms / 60_000)
            }
            val recap = ListenHistory.recapOf(list)
            return YearRecap(
                year = year, minutes = recap.minutes, listens = recap.listens,
                tracks = list.distinctBy { it.title.lowercase() + "\u0000" + it.artist.lowercase() }.size,
                artists = list.flatMap { it.artists }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }.size,
                topTracks = recap.topTracks.take(5), topArtists = recap.topArtists.take(5), topAlbums = recap.topAlbums.take(5),
                months = months.map { it / 60_000 }, bestDay = best, activeDays = days.size, streak = streak,
                part = if (list.isEmpty()) null else DayPart.entries.maxByOrNull { parts[it.ordinal] },
                sinceMs = list.minOfOrNull { it.atMs },
            )
        }
    }
}
