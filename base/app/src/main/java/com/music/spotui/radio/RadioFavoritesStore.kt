package com.music.spotui.radio

import android.content.Context
import com.music.spotui.data.writeTextSafely
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A saved station, with when it was saved (the order the favorites show in). */
data class RadioFavorite(val station: RadioStation, val addedAt: Long)

/**
 * Stations saved as favorites, kept on this phone only (radio-browser.info has no account to
 * sync them to). Same JSON-file-on-disk pattern as [com.music.spotui.data.local.LocalPlaylists].
 */
object RadioFavoritesStore {
    private const val VERSION = 1
    private const val IO_THREAD = "radio-favorites"
    /** Where changes are saved; null before [load], or when the file there could not be put aside. */
    private var file: File? = null
    /** [load] has run: until then, changes are kept in [early] and applied over what it reads. */
    private var loaded = false
    /** Changes made before [load] (stationUuid → the favorite, or null for a removal), in order. */
    private val early = LinkedHashMap<String, RadioFavorite?>()
    private val lock = Any()
    private var started = false
    /**
     * The disk reads and writes, one at a time and in order, off the caller's (main) thread. Each
     * write saves the favorites as they are when it runs, so the last one always has the last change.
     */
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, IO_THREAD).apply { isDaemon = true }
    }

    /** stationUuid → the station, as it was when favorited (the directory's own copy may change). */
    val favorites: SnapshotStateMap<String, RadioFavorite> = mutableStateMapOf()

    fun init(context: Context) {
        if (started) return
        started = true
        val f = File(context.filesDir, "radio_favorites.json")
        io.execute { load(f) }
    }

    /**
     * The favorites become [f]'s (with the changes made before, kept), and every change is saved to it
     * from then on; [init] does it off the main thread. A file that cannot be read is put aside
     * (`.bad`), never written over: if it cannot be moved, changes are kept in memory only.
     */
    internal fun load(f: File) {
        // Writes still waiting for the file before: done first, so they are not lost or read half-done.
        awaitWrites()
        synchronized(lock) {
            favorites.clear()
            val text = if (f.exists()) runCatching { f.readText() }.getOrNull() else ""
            val readable = text == "" || text != null && runCatching { read(text) }.getOrDefault(false)
            // A newer app's file (a downgrade): left where it is for when that app comes back,
            // changes made here are kept in memory only.
            val newer = !readable && text != null && runCatching { JSONObject(text).optInt("version") > VERSION }.getOrDefault(false)
            file = if (readable) f else if (!newer && putAside(f)) f else null
            val changes = early.toMap()
            early.clear()
            loaded = true
            for ((uuid, fav) in changes) if (fav == null) favorites.remove(uuid) else favorites[uuid] = fav
            if (changes.isNotEmpty()) save()
        }
    }

    /** Moves the unreadable [f] out of the way (to `.bad`, another name when one is there); false when it could not. */
    private fun putAside(f: File): Boolean {
        val bad = File(f.path + ".bad").takeUnless { it.exists() } ?: File(f.path + ".bad-${System.currentTimeMillis()}")
        val moved = f.renameTo(bad)
        runCatching { android.util.Log.w("RadioFavorites", if (moved) "favorites file unreadable, kept as ${bad.name}" else "favorites file unreadable and not moved: changes not saved") }
        return moved
    }

    /** Waits for the reads and writes asked for so far (not from [io] itself, which would wait for itself). */
    internal fun awaitWrites() {
        if (Thread.currentThread().name != IO_THREAD) io.submit {}.get()
    }

    /** Test only: back to before [load]. */
    internal fun unload() {
        awaitWrites()
        synchronized(lock) { favorites.clear(); early.clear(); file = null; loaded = false }
    }

    fun isFavorite(stationUuid: String): Boolean = favorites.containsKey(stationUuid)

    fun toggle(station: RadioStation) {
        if (favorites.containsKey(station.stationUuid)) remove(station.stationUuid) else add(station)
    }

    /** A station this app cannot play (see [RadioBrowserApi.playable]) is not kept. */
    fun add(station: RadioStation, now: Long = System.currentTimeMillis()) {
        if (!RadioBrowserApi.playable(station.streamUrl)) return
        val fav = RadioFavorite(station, now)
        update(station.stationUuid, fav) { favorites[station.stationUuid] = fav }
    }

    fun remove(stationUuid: String) = update(stationUuid, null) { favorites.remove(stationUuid) }

    /** Newest-added first (a SnapshotStateMap keeps no insertion order, so by when each was saved). */
    fun list(): List<RadioStation> = favorites.values.sortedByDescending { it.addedAt }.map { it.station }

    /** [change] made now (the screen shows it), saved off the caller's thread; before [load], kept for it. */
    private fun update(uuid: String, fav: RadioFavorite?, change: () -> Unit) {
        synchronized(lock) {
            change()
            if (!loaded) early[uuid] = fav else save()
        }
    }

    /** Saves the favorites as they are when the write runs (see [io]). */
    private fun save() {
        io.execute {
            synchronized(lock) {
                val f = file ?: return@execute
                // The shared safe write: a plain rename over an existing file fails on some file systems,
                // which silently kept only the first favorite on disk.
                runCatching { writeTextSafely(f, write()) }
            }
        }
    }

    fun export(): String = synchronized(lock) { write() }

    /** Adds the stations of a backup that are not favorites here; saved when this returns. */
    fun merge(text: String) {
        awaitWrites()
        synchronized(lock) {
            val here = favorites.toMap()
            require(read(text)) { "another version" }
            favorites.putAll(here)
            // Written here, not later: a full storage is then said, and the restart after a restore cannot overtake it.
            file?.let { writeTextSafely(it, write()) }
        }
    }

    private fun favoriteJson(fav: RadioFavorite) = fav.station.let { s ->
        JSONObject()
            .put("uuid", s.stationUuid).put("name", s.name).put("url", s.streamUrl).put("homepage", s.homepage)
            .put("favicon", s.favicon).put("tags", JSONArray(s.tags)).put("country", s.country)
            .put("countrycode", s.countryCode).put("language", s.language).put("codec", s.codec)
            .put("bitrate", s.bitrateKbps).put("votes", s.votes).put("clicks", s.clickCount).put("ok", s.lastCheckOk)
            .put("added", fav.addedAt)
    }

    private fun favoriteOf(o: JSONObject): RadioFavorite {
        val tags = o.optJSONArray("tags")
        val station = RadioStation(
            stationUuid = o.getString("uuid"), name = o.optString("name"), streamUrl = o.optString("url"),
            homepage = o.optString("homepage"), favicon = o.optString("favicon"),
            tags = (0 until (tags?.length() ?: 0)).map { tags!!.getString(it) },
            country = o.optString("country"), countryCode = o.optString("countrycode"),
            language = o.optString("language"), codec = o.optString("codec"),
            bitrateKbps = o.optInt("bitrate"), votes = o.optInt("votes"), clickCount = o.optInt("clicks"),
            lastCheckOk = o.optBoolean("ok", true),
        )
        return RadioFavorite(station, o.optLong("added"))
    }

    internal fun write(): String {
        val arr = JSONArray()
        favorites.values.forEach { arr.put(favoriteJson(it)) }
        return JSONObject().put("version", VERSION).put("favorites", arr).toString()
    }

    /**
     * Adds the favorites of [text]; one that is unreadable or no longer playable is left out. False
     * for a file of another version (a newer app's), which is then not written over.
     */
    internal fun read(text: String): Boolean {
        val o = JSONObject(text)
        if (o.optInt("version") != VERSION) return false
        val arr = o.optJSONArray("favorites") ?: JSONArray()
        for (i in 0 until arr.length()) {
            runCatching { favoriteOf(arr.getJSONObject(i)) }.getOrNull()
                ?.takeIf { RadioBrowserApi.playable(it.station.streamUrl) }
                ?.let { favorites[it.station.stationUuid] = it }
        }
        return true
    }
}
