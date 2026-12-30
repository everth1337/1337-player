package com.music.spotui.data.local

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Every listen on this phone, whatever the source (Spotify, downloads, local files), for the
 * in-app recap. Stays on the phone; nothing is reported to Spotify or anyone else.
 * A listen counts after 30 s, like most services.
 */
object ListenHistory {
    enum class Source { SPOTIFY, DOWNLOAD, LOCAL }

    data class Listen(
        val atMs: Long,
        val key: String,
        val title: String,
        val artist: String,
        val album: String,
        val cover: String,
        val playedMs: Long,
        val source: Source,
        /** Each credited artist on its own, for the top artists; just the line's first one for older listens. */
        val artists: List<String> = listOf(ArtistNames.primary(artist)),
    )

    /**
     * The artists of a song credited as [line] ("A, B") with [ids] artist ids: with ids, split only
     * when the names agree with them in number, so a name with a comma in it (one id) stays whole.
     * Without any (a download, a phone file), split as [ArtistNames] does.
     */
    fun artistsOf(line: String, ids: List<String>): List<String> {
        val names = ArtistNames.split(line)
        return if (ids.isEmpty() || names.size == ids.size) names else listOf(line.trim()).filter { it.isNotEmpty() }
    }

    const val MIN_PLAYED_MS = 30_000L
    private var file: File? = null
    private val lock = Any()

    fun init(context: Context) {
        file = File(context.filesDir, "listen_history.jsonl")
        io.execute { recoverUnfinished() }
    }

    /** Writes of the listen going on, in order and off the main thread. */
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "listen-history").apply { isDaemon = true } }
    private fun unfinished(): File? = file?.let { File(it.parentFile, "listen_history.current") }

    /**
     * The listen going on, kept aside: a listen is recorded when the next song starts, so the last
     * one before the app was closed was never counted. [init] of the next run records it.
     */
    fun keepUnfinished(listen: Listen) {
        if (!counts(listen)) return
        io.execute {
            synchronized(lock) { unfinished()?.let { f -> runCatching { com.music.spotui.data.writeTextSafely(f, toLine(listen)) } } }
        }
    }

    /** The listen kept aside was recorded for good, or is not to be. */
    fun dropUnfinished() = io.execute { synchronized(lock) { unfinished()?.delete() } }

    internal fun recoverUnfinished() = synchronized(lock) {
        val f = unfinished()?.takeIf { it.exists() } ?: return@synchronized
        val listen = runCatching { parse(f.readText()) }.getOrNull()
        f.delete()
        listen?.let(::record)
        Unit
    }

    /** Tests: the history file to use. */
    internal fun open(f: File) = synchronized(lock) { file = f; loaded = null }

    private fun counts(l: Listen) = l.playedMs >= MIN_PLAYED_MS && l.title.isNotBlank()

    internal fun toLine(listen: Listen): String = JSONObject()
        .put("at", listen.atMs).put("key", listen.key).put("title", listen.title).put("artist", listen.artist)
        .put("album", listen.album).put("cover", listen.cover).put("ms", listen.playedMs).put("src", listen.source.name)
        .put("artists", org.json.JSONArray(listen.artists))
        .toString()

    internal fun parse(line: String): Listen? = runCatching {
        val o = JSONObject(line)
        val artist = o.optString("artist")
        val source = Source.valueOf(o.optString("src", "SPOTIFY"))
        val saved = o.optJSONArray("artists")?.let { a -> List(a.length()) { a.getString(it) } }?.filter { it.isNotBlank() }.orEmpty()
        val artists = when {
            saved.isEmpty() -> listOf(ArtistNames.primary(artist))
            // Downloads and phone files (no artist ids) used to be kept as one artist named "A, B".
            source != Source.SPOTIFY && saved.size == 1 -> ArtistNames.split(saved[0])
            else -> saved
        }
        Listen(o.getLong("at"), o.getString("key"), o.getString("title"), artist, o.optString("album"),
            o.optString("cover"), o.getLong("ms"), source, artists)
    }.getOrNull()

    fun record(listen: Listen) {
        if (!counts(listen)) return
        val f = file ?: return
        val line = toLine(listen)
        synchronized(lock) {
            f.appendText(line + "\n")
            loaded?.let { loaded = it + listen }
        }
    }

    /** Adds the listens of a backup that are not here yet, in their place in time; returns how many. */
    fun merge(more: List<Listen>): Int = synchronized(lock) {
        val f = file ?: return 0
        val mine = all()
        val known = mine.mapTo(HashSet()) { it.atMs to it.key }
        val fresh = more.filter { counts(it) && known.add(it.atMs to it.key) }
        if (fresh.isEmpty()) return 0
        val list = (mine + fresh).sortedBy { it.atMs }
        com.music.spotui.data.writeTextSafely(f, list.joinToString("") { toLine(it) + "\n" })
        loaded = list
        fresh.size
    }

    /** The history as last read, kept while the file only grows by [record]: not read again for every screen. */
    private var loaded: List<Listen>? = null

    fun all(): List<Listen> = synchronized(lock) {
        loaded?.let { return it }
        val f = file?.takeIf { it.exists() } ?: return emptyList()
        val list = f.readLines().mapNotNull(::parse)
        loaded = list
        list
    }

    fun clear() = synchronized(lock) { loaded = null; file?.delete(); owner()?.delete(); unfinished()?.delete(); Unit }

    /*
     * The history belongs to the account it was heard on, as the downloads do (OfflineAccounts): on an
     * account switch it is put aside under that account's key (`listen-history/<key>.jsonl`) and the
     * next account's comes back. A history from before has no owner and goes to the first account read.
     */
    private fun owner(): File? = file?.let { File(it.parentFile, "listen_history.owner") }
    private fun parked(key: String): File? = file?.let { File(it.parentFile, "listen-history/$key.jsonl") }
    private fun ownerKey(): String? = owner()?.takeIf { it.isFile }?.let { runCatching { it.readText().trim() }.getOrNull() }?.ifBlank { null }

    /** [from] is put after what [to] already holds (a copy left by an earlier move that went wrong), then removed. */
    private fun moveInto(from: File, to: File) {
        to.parentFile?.mkdirs()
        if (!to.exists() && from.renameTo(to)) return
        to.appendText(from.readText())
        from.delete()
    }

    /** Leaving the account [key] (its stamp wins): its history goes aside, the next account starts with none. */
    fun park(key: String?) = synchronized(lock) {
        val f = file ?: return@synchronized
        val owner = ownerKey() ?: key ?: "unclaimed-${System.currentTimeMillis()}"
        runCatching { if (f.exists()) moveInto(f, parked(owner)!!) }
        owner()?.delete()
        unfinished()?.delete()
        loaded = null
    }

    /** The account [key] is signed in: its own history is the one shown; one with no owner yet becomes its own. */
    fun claim(key: String) = synchronized(lock) {
        val f = file ?: return@synchronized
        val owner = ownerKey()
        if (owner == key) return@synchronized
        runCatching {
            if (owner != null && f.exists()) moveInto(f, parked(owner)!!)
            parked(key)?.takeIf { it.exists() }?.let { moveInto(it, f) }
            owner()?.writeText(key)
        }
        loaded = null
    }

    /** The account [key] is removed from the phone: its history put aside goes with it. */
    fun forget(key: String) = synchronized(lock) { parked(key)?.delete(); Unit }

    /** [uri]: a top song's Spotify uri, blank when it was only heard from the phone's own files. */
    data class Ranked(val name: String, val subtitle: String, val cover: String, val count: Int, val minutes: Long, val uri: String = "")

    /** Today's minutes, and the days in a row with a listen up to now (a day not over yet does not break the run). */
    data class Habit(val todayMinutes: Long, val streak: Int)

    fun habit(listens: List<Listen> = all(), nowMs: Long = System.currentTimeMillis(), zone: java.util.TimeZone = java.util.TimeZone.getDefault()): Habit {
        val cal = java.util.Calendar.getInstance(zone)
        fun day(ms: Long): Int { cal.timeInMillis = ms; return cal.get(java.util.Calendar.YEAR) * 1000 + cal.get(java.util.Calendar.DAY_OF_YEAR) }
        val today = day(nowMs)
        var todayMs = 0L
        val days = HashSet<Int>()
        for (l in listens) { val d = day(l.atMs); days += d; if (d == today) todayMs += l.playedMs }
        // Noon, a day back at a time: daylight-saving changes never skip or repeat one.
        val back = java.util.Calendar.getInstance(zone).apply { timeInMillis = nowMs; set(java.util.Calendar.HOUR_OF_DAY, 12) }
        if (today !in days) back.add(java.util.Calendar.DAY_OF_MONTH, -1)
        var streak = 0
        while (day(back.timeInMillis) in days) { streak++; back.add(java.util.Calendar.DAY_OF_MONTH, -1) }
        return Habit(todayMs / 60_000, streak)
    }

    data class Recap(
        val listens: Int,
        val minutes: Long,
        val bySource: Map<Source, Long>,
        val topTracks: List<Ranked>,
        val topArtists: List<Ranked>,
        val topAlbums: List<Ranked>,
    )

    /** One calendar week of listening: its first day (local midnight, epoch ms) and the minutes played in it. */
    data class Week(val startMs: Long, val minutes: Long)

    /** Minutes per week over the last [weeks] calendar weeks, oldest first, the current week last. */
    fun weekly(weeks: Int = 8, nowMs: Long = System.currentTimeMillis()): List<Week> = weekly(all(), weeks, nowMs)

    /**
     * Groups [listens] by calendar week (weeks start on the locale's first day, in [zone]); the
     * current, unfinished week is last. Weeks without listens count 0.
     */
    fun weekly(
        listens: List<Listen>,
        weeks: Int,
        nowMs: Long,
        zone: java.util.TimeZone = java.util.TimeZone.getDefault(),
        firstDayOfWeek: Int = java.util.Calendar.getInstance().firstDayOfWeek,
    ): List<Week> {
        val cal = java.util.Calendar.getInstance(zone).apply {
            this.firstDayOfWeek = firstDayOfWeek
            timeInMillis = nowMs
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            while (get(java.util.Calendar.DAY_OF_WEEK) != firstDayOfWeek) add(java.util.Calendar.DAY_OF_MONTH, -1)
        }
        // Week starts, newest first; calendar arithmetic keeps daylight-saving weeks right.
        val starts = (0 until weeks).map { i ->
            if (i > 0) cal.add(java.util.Calendar.WEEK_OF_YEAR, -1)
            cal.timeInMillis
        }.reversed()
        val ends = starts.drop(1) + Long.MAX_VALUE
        return starts.indices.map { i ->
            val ms = listens.filter { it.atMs >= starts[i] && it.atMs < ends[i] && it.atMs <= nowMs }.sumOf { it.playedMs }
            Week(starts[i], ms / 60_000)
        }
    }

    /** Every credited artist of a listen counts it, not only the first one on the line. */
    internal fun rankArtists(list: List<Listen>): List<Ranked> = list
        .flatMap { l -> l.artists.filter { it.isNotBlank() }.map { it to l } }
        .groupBy({ it.first }, { it.second })
        .map { (name, l) -> Ranked(name, "", l.first().cover, l.size, l.sumOf { it.playedMs } / 60_000) }
        .sortedWith(compareByDescending<Ranked> { it.count }.thenByDescending { it.minutes })
        .take(10)

    /** Totals and top lists for listens since [sinceMs]. */
    fun recap(sinceMs: Long): Recap = recapOf(all().filter { it.atMs >= sinceMs })

    internal fun recapOf(list: List<Listen>): Recap {
        fun rank(group: (Listen) -> String, subtitle: (Listen) -> String) = list.groupBy(group)
            .filterKeys { it.isNotBlank() }
            .map { (name, l) -> Ranked(name, subtitle(l.first()), l.first().cover, l.size, l.sumOf { it.playedMs } / 60_000,
                l.firstOrNull { it.key.startsWith("spotify:track:") }?.key.orEmpty()) }
            .sortedWith(compareByDescending<Ranked> { it.count }.thenByDescending { it.minutes })
            .take(10)
        return Recap(
            listens = list.size,
            minutes = list.sumOf { it.playedMs } / 60_000,
            bySource = list.groupBy { it.source }.mapValues { (_, l) -> l.sumOf { it.playedMs } / 60_000 },
            topTracks = rank({ it.title + "\u0000" + it.artist }, { it.artist }).map { it.copy(name = it.name.substringBefore('\u0000')) },
            topArtists = rankArtists(list),
            topAlbums = rank({ it.album }, { it.artist }),
        )
    }
}
