package com.music.spotui.data.offline

import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isDownloadsEnabled
import com.music.spotui.di.Graph
import com.music.spotui.video.InterruptibleHttp
import com.music.spotui.video.YouTubeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import com.music.spotui.extensions.MediaHttp
import java.util.concurrent.ConcurrentHashMap

/**
 * Downloads songs for offline listening. Spotify only gives the track (title, artist,
 * duration, ISRC); where the audio file is, and that it is the right recording, is the job
 * of a `download-source` extension (docs/extensions/API.md §3), which answers the files it
 * has, best first. Myspoti then:
 *
 * 1. fetches the first file that works (a FLAC, a DASH manifest of FLAC frames joined
 *    into one FLAC, or an M4A / MP3);
 * 2. checks what any file must pass, whoever sent it: real, decodable audio whose length
 *    is the song's (Spotify's duration), so a preview or another cut is refused;
 * 3. keeps it encrypted ([OfflineCrypto]), with its cover, in the Downloaded list.
 *
 * No extension giving download files: downloads say to install one. Nothing that fails the
 * check is kept: the song is marked unavailable instead.
 */
object OfflineDownloader {
    private const val TAG = "Offline"
    // Each source may fork several JavaScript runtimes. Keep background playlist
    // downloads sequential so these do not multiply while the player is running.
    private const val WORKERS = 1
    /** A file may be this much shorter than the song (seconds): more is a preview or a cut. */
    private const val SHORTER_MAX = 5
    /** And this much longer (trailing silence, a longer intro): more is another version. */
    private const val LONGER_MAX = 15

    data class Request(
        val trackId: String,
        val title: String,
        val artist: String,
        val album: String,
        val albumId: String,
        val durationMs: Long,
        val coverUrl: String,
        /** The quality chosen for this download ([DownloadQuality.name]); empty = the setting. */
        val quality: String = "",
        /** Queued by the app (a downloaded list keeping in step): waits for Wi-Fi, never mobile data. */
        val auto: Boolean = false,
    ) {
        fun toJson(): JSONObject = JSONObject().put("id", trackId).put("title", title).put("artist", artist)
            .put("album", album).put("albumId", albumId).put("duration", durationMs).put("cover", coverUrl)
            .put("quality", quality).put("auto", auto)

        companion object {
            fun of(s: SongsModel) = Request(
                trackId = s.spotifyTrackId, title = s.title, artist = s.singer, album = s.album,
                albumId = s.albumId, durationMs = s.durationMs.toLong(), coverUrl = s.coverUri,
            )
            fun fromJson(o: JSONObject) = Request(
                o.getString("id"), o.optString("title"), o.optString("artist"), o.optString("album"),
                o.optString("albumId"), o.optLong("duration"), o.optString("cover"), o.optString("quality"),
                o.optBoolean("auto"),
            )
        }
    }

    private class Unavailable(message: String) : Exception(message)

    /** The file came short (a cut transfer): another file may do, and the song can be tried again. */
    private class Truncated(message: String) : IOException(message)

    /**
     * The phone's storage is full: no retry, no other file or source (they all need the same room).
     * Music downloads pause ([pauseForStorage]), an episode fails with a message.
     */
    internal class StorageFull(cause: Throwable? = null) : IOException("no space left on the storage", cause)

    /**
     * This file is too big for the room left (checked before a byte is fetched): only this song
     * fails, a smaller one may still fit, so the queue goes on.
     */
    internal class NoRoom(need: Long, free: Long) :
        IOException("needs about ${need shr 20} MB, ${free shr 20} MB free")

    /** One AAC encoder, leaving memory and CPU for playback on the phone. */
    private val encodeSlots = kotlinx.coroutines.sync.Semaphore(1)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Songs queued, downloading, or whose download did not succeed (for the Downloaded list). */
    val requests: SnapshotStateMap<String, Request> = mutableStateMapOf()
    private val queue = Channel<Request>(Channel.UNLIMITED)
    /** Requests not finished yet, in order (persisted: a restart resumes them). */
    private val pending = LinkedHashMap<String, Request>()
    private val running = ConcurrentHashMap<String, Job>()
    /**
     * Songs cancelled or removed by the user (or a list sync) while their download may still be in
     * its non-cancellable last step: the finished file is deleted instead of being indexed, which
     * would leave it on disk owned by no list. A new enqueue of the song clears its mark.
     */
    private val discarded: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var started = false
    @Volatile var backgroundPaused = false
        private set
    private val pauseEpoch = java.util.concurrent.atomic.AtomicLong(0)
    /** The free space when the queue paused for a full storage ([pauseForStorage]); -1 when it did not. */
    @Volatile private var freeAtStoragePause = -1L

    fun pendingCount(): Int = synchronized(pending) { pending.size }

    /** A song is being fetched right now. */
    val busy: Boolean get() = running.isNotEmpty()

    /**
     * Songs no source had (trackId → when), kept on disk: a list sync at the next launch does not search
     * them all again (minutes of network and battery each time) before [UNAVAILABLE_RETRY_MS]. A song
     * the user asks for is tried at once.
     */
    private var unavailable: MutableMap<String, Long>? = null
    private var unavailableFrom: File? = null

    private fun unavailableMap(): MutableMap<String, Long> = synchronized(this) {
        val f = OfflineStore.unavailableFile
        unavailable?.takeIf { unavailableFrom == f } ?: LinkedHashMap<String, Long>().also { m ->
            runCatching {
                val o = org.json.JSONObject(f.readText())
                o.keys().forEach { k -> m[k] = o.optLong(k) }
            }
            unavailable = m; unavailableFrom = f
        }
    }

    private fun markUnavailable(id: String, now: Long?) = synchronized(this) {
        val m = unavailableMap()
        if (now == null) { if (m.remove(id) == null) return@synchronized } else m[id] = now
        val cutoff = System.currentTimeMillis() - UNAVAILABLE_RETRY_MS
        m.entries.removeAll { it.value < cutoff }
        val o = org.json.JSONObject()
        m.forEach { (k, v) -> o.put(k, v) }
        runCatching { com.music.spotui.data.writeTextSafely(OfflineStore.unavailableFile, o.toString()) }
    }

    /** No source had the song lately: a list sync leaves it (see [unavailable]). */
    fun recentlyUnavailable(id: String): Boolean = synchronized(this) {
        unavailableMap()[id]?.let { System.currentTimeMillis() - it < UNAVAILABLE_RETRY_MS } == true
    }

    /** Songs downloaded and kept since the app started (the notification's "N of M"). */
    val completed = java.util.concurrent.atomic.AtomicInteger(0)

    /** Android's foreground-service limit pauses work without deleting the durable queue. */
    fun pauseForSystem() {
        backgroundPaused = true
        pauseEpoch.incrementAndGet()
        running.values.forEach { it.cancel() }
    }

    fun onPlayerForeground() {
        // Paused for a full storage: back only once some room was made (else it would fill up again).
        if (freeAtStoragePause >= 0 && freeSpace() < freeAtStoragePause + FREED_MIN) return
        freeAtStoragePause = -1L
        backgroundPaused = false
        DownloadForegroundService.ensureStarted(Graph.app)
    }

    /**
     * The storage is full: the queue pauses (kept, as for [pauseForSystem]: the service stops) and
     * the user is told once; it goes on when the player opens with some room made, or at a download
     * the user asks for.
     */
    private fun pauseForStorage() {
        // The trash first: it only holds songs already taken off. The queue then goes on by itself.
        val dropped = OfflineStore.emptyTrash()
        if (dropped > 0) {
            runCatching { app.myspoti.host.android.Logbook.log("offline: storage full, $dropped songs of the trash deleted") }
            return
        }
        val first = freeAtStoragePause < 0
        freeAtStoragePause = freeSpace().coerceAtLeast(0L)
        backgroundPaused = true
        pauseEpoch.incrementAndGet()
        if (!first) return
        runCatching { app.myspoti.host.android.Logbook.log("offline: storage full, downloads paused") }
        scope.launch(Dispatchers.Main) {
            android.widget.Toast.makeText(Graph.app, app.myspoti.engine.R.string.downloads_storage_full, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** Downloads were deleted: a queue paused for a full storage goes on once enough room was made. */
    internal fun roomMade() {
        if (freeAtStoragePause < 0) return
        scope.launch(Dispatchers.Main) { onPlayerForeground() }
    }

    /** A download the user asked for after a full storage: tried at once (they may have made room). */
    private fun liftStoragePause() {
        if (freeAtStoragePause < 0) return
        freeAtStoragePause = -1L
        backgroundPaused = false
    }

    private fun freeSpace(): Long = runCatching { OfflineStore.audioDir.usableSpace }.getOrDefault(0L)

    private fun start() {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            repeat(WORKERS) { scope.launch { for (r in queue) work(r) } }
        }
    }

    /** Re-queues what was waiting when the app last stopped. */
    fun resumePending() {
        // Read off the main thread (the app is already drawing): the queue fills a moment later.
        scope.launch {
            val saved = runCatching {
                val a = JSONArray(OfflineStore.pendingFile.readText())
                (0 until a.length()).map { Request.fromJson(a.getJSONObject(it)) }
            }.getOrDefault(emptyList())
            if (saved.isNotEmpty()) enqueueAll(saved)
        }
    }

    /**
     * Downloads [songs] in [quality] (asked when the setting is "ask each time"), else in
     * the quality chosen in Settings.
     */
    /**
     * Whether a download can start now, said in a toast when not: downloads switched off in
     * Settings (instead of a list of failed songs), or no extension giving download files (where to
     * get one, for a download the user asked for). A list is only marked downloaded when this holds.
     */
    fun ready(auto: Boolean = false): Boolean {
        if (!isDownloadsEnabled(Graph.app)) {
            scope.launch(Dispatchers.Main) {
                android.widget.Toast.makeText(Graph.app, app.myspoti.engine.R.string.downloads_off_toast, android.widget.Toast.LENGTH_LONG).show()
            }
            return false
        }
        if (!com.music.spotui.extensions.Extensions.hasDownloadSource()) {
            if (!auto) scope.launch(Dispatchers.Main) {
                android.widget.Toast.makeText(Graph.app, app.myspoti.engine.R.string.downloads_need_source, android.widget.Toast.LENGTH_LONG).show()
            }
            return false
        }
        return true
    }

    fun enqueue(
        songs: List<SongsModel>,
        quality: com.music.spotui.data.preferences.DownloadQuality? = null,
        /** Started by the app (a downloaded list keeping in step), not by a tap. */
        auto: Boolean = false,
    ) {
        if (!ready(auto)) return
        if (auto) {
            // Automatic downloads wait for Wi-Fi (never the user's mobile data): the next sync takes them.
            if (com.music.spotui.data.DataSaver.metered || !OfflineStore.isOnline(Graph.app)) { OfflineCollections.waitForWifi(); return }
        } else if (com.music.spotui.data.DataSaver.metered) {
            // Asked for by the user on mobile data: it goes ahead, but they are told.
            scope.launch(Dispatchers.Main) {
                android.widget.Toast.makeText(Graph.app, app.myspoti.engine.R.string.download_on_mobile_data, android.widget.Toast.LENGTH_LONG).show()
            }
        }
        if (!auto) liftStoragePause()
        val q = quality?.let { com.music.spotui.data.preferences.DownloadQuality.saved(it.name) }?.name.orEmpty()
        // Episodes go to PodcastDownloader: their id is no track id, so the download-source lookup
        // would 404 (or worse, match an unrelated recording by title).
        enqueueAll(songs.filter { it.spotifyTrackId.isNotBlank() && !isEpisodeKey(it.spotifyTrackId) }.map { Request.of(it).copy(quality = q, auto = auto) })
    }

    private fun enqueueAll(list: List<Request>) {
        // A song still in the trash is put back instead of fetched again (unless a quality was picked for it).
        val inTrash = list.filter { OfflineStore.trash.containsKey(it.trackId) && (it.auto || it.quality.isBlank()) }
        if (inTrash.isEmpty()) { enqueueNew(list); return }
        val ids = inTrash.map { it.trackId }.toSet()
        enqueueNew(list.filterNot { it.trackId in ids })
        scope.launch {
            OfflineStore.restore(ids)
            // Not possible (storage full…): downloaded as usual; the ones that are back are left out there.
            enqueueNew(inTrash)
        }
    }

    private fun enqueueNew(list: List<Request>) {
        val added = synchronized(pending) {
            list.filter { r ->
                // Last guard before the track download path, whatever the caller (resume, retry, list).
                !isEpisodeKey(r.trackId) &&
                    !OfflineStore.isDownloaded(r.trackId) && pending.putIfAbsent(r.trackId, r) == null
            }.also { if (it.isNotEmpty()) savePending() }
        }
        if (added.isEmpty()) return
        added.forEach { discarded.remove(it.trackId) }
        scope.launch(Dispatchers.Main) {
            // A cancel in between (same frame as the tap) already took it out: not shown "Queued" forever.
            val still = synchronized(pending) { added.filter { pending.containsKey(it.trackId) } }
            still.forEach { requests[it.trackId] = it; OfflineStore.status[it.trackId] = OfflineStatus.Queued }
        }
        start()
        DownloadForegroundService.ensureStarted(Graph.app)
        added.forEach { queue.trySend(it) }
    }

    /**
     * The account's downloads are put away (sign-out, another account signing in): the queue is
     * dropped from memory only (its file goes with the account's folder) and the running downloads
     * stop, waited for a moment so none finishes into the next account's folder.
     */
    internal suspend fun forgetSession() {
        synchronized(pending) { pending.clear() }
        val jobs = running.values.toList()
        running.clear()
        jobs.forEach { it.cancel() }
        kotlinx.coroutines.withTimeoutOrNull(5_000) { jobs.forEach { it.join() } }
        withContext(Dispatchers.Main) { requests.clear() }
    }

    /** Stops a queued or running download (and forgets a failed one). */
    fun cancel(trackId: String) {
        synchronized(pending) { if (pending.remove(trackId) != null) savePending() }
        running.remove(trackId)?.let { discarded.add(trackId); it.cancel() }
        OfflineStore.status.remove(trackId)
        requests.remove(trackId)
    }

    /**
     * Stops every running and queued download and empties the queue. Unlike [removeAll], it
     * deletes nothing: finished songs stay in [OfflineStore.tracks] and in the index, and a
     * cancelled download only drops its own partial file in the temp folder.
     */
    fun stopAll() {
        // The queue survives a restart through pending.json: clearing it here is what makes the
        // stop stick, instead of the downloads resuming at the next launch.
        val ids = synchronized(pending) { pending.keys.toList().also { pending.clear(); savePending() } }
        // Running jobs may not all be in `pending` any more; cancel them by their own handle.
        running.values.forEach { it.cancel() }
        running.clear()
        // Snapshot state: the badges and the list are read from the UI, so write them there.
        scope.launch(Dispatchers.Main) {
            ids.forEach { OfflineStore.status.remove(it); requests.remove(it) }
        }
    }

    /** Tries every failed song again (a source that was down, a dropped connection); unavailable ones stay. */
    fun retryFailed() {
        // Asked for by the user: no longer automatic (which would drop it on mobile data).
        liftStoragePause()
        enqueueAll(requests.values.filter { OfflineStore.status[it.trackId] == OfflineStatus.Failed }.map { it.copy(auto = false) })
    }

    /** Tries a failed song again. */
    fun retry(trackId: String) {
        val r = requests[trackId] ?: return
        liftStoragePause()
        enqueueAll(listOf(r.copy(auto = false)))
    }

    /** Removes the song: the file if downloaded, else its download. */
    fun remove(trackId: String) {
        cancel(trackId)
        // File deletion on the IO scope, not the (UI) caller's thread.
        scope.launch { OfflineStore.remove(trackId) }
    }

    /**
     * [remove] for many songs at once (a downloaded list taken off the phone): the queue and the
     * index are each written once. One song at a time, a list of 1,000 rewrote both files 1,000 times.
     * [toTrash]: taken off by a list sync, not by the user; the songs can be put back ([OfflineStore.trashMany]).
     */
    fun removeMany(trackIds: Collection<String>, toTrash: Boolean = false) {
        if (trackIds.isEmpty()) return
        val ids = trackIds.toSet()
        val queued = synchronized(pending) { ids.count { pending.remove(it) != null } > 0 }
        for (id in ids) {
            running.remove(id)?.let { discarded.add(id); it.cancel() }
            OfflineStore.status.remove(id)
            requests.remove(id)
        }
        scope.launch {
            if (queued) synchronized(pending) { savePending() }
            if (toTrash) OfflineStore.trashMany(ids) else OfflineStore.removeMany(ids)
        }
    }

    fun removeAll() {
        val ids = synchronized(pending) { pending.keys.toList().also { pending.clear(); savePending() } }
        // Marked before the cancel: a running song is still in `pending`, so the loop below takes
        // it out of `running`, and one in its last step would otherwise be indexed after the wipe.
        discarded.addAll(running.keys)
        ids.forEach { running.remove(it)?.cancel() }
        running.values.forEach { it.cancel() }
        requests.clear()
        // Deleting a large library can take a while: IO scope, not the caller.
        scope.launch { OfflineCollections.removeAll(); OfflineStore.removeAll() }
    }

    private fun savePending() {
        runCatching {
            val a = JSONArray()
            pending.values.forEach { a.put(it.toJson()) }
            com.music.spotui.data.writeTextSafely(OfflineStore.pendingFile, a.toString())
        }
    }

    /** [by]: the download sources a failure waits for (Extensions.NotAnswering), shown on its row. */
    private suspend fun setStatus(id: String, s: OfflineStatus?, by: List<String> = emptyList()) = withContext(Dispatchers.Main) {
        if (by.isEmpty()) OfflineStore.notAnswering.remove(id) else OfflineStore.notAnswering[id] = by.joinToString(", ")
        if (s == null) OfflineStore.status.remove(id) else OfflineStore.status[id] = s
    }

    private suspend fun work(r: Request) {
        // Cancelled while it waited in the queue.
        if (synchronized(pending) { !pending.containsKey(r.trackId) }) return
        // Data saver on mobile data: downloads wait for Wi-Fi.
        while (backgroundPaused || com.music.spotui.data.DataSaver.active || !OfflineStore.isOnline(Graph.app)) {
            kotlinx.coroutines.delay(5_000)
            if (synchronized(pending) { !pending.containsKey(r.trackId) }) return
        }
        // An automatic download (list sync) queued on Wi-Fi never goes on over mobile data once the
        // phone has left it: it is dropped from the queue and the next sync on Wi-Fi asks for it again.
        if (r.auto && com.music.spotui.data.DataSaver.metered) {
            synchronized(pending) { pending.remove(r.trackId); savePending() }
            withContext(Dispatchers.Main) { OfflineStore.status.remove(r.trackId); requests.remove(r.trackId) }
            OfflineCollections.waitForWifi()
            return
        }
        val epoch = pauseEpoch.get()
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            var by = emptyList<String>()
            val outcome: OfflineStatus? = try {
                if (backgroundPaused || pauseEpoch.get() != epoch) throw CancellationException("Downloads paused by Android")
                setStatus(r.trackId, OfflineStatus.Downloading(-1f))
                val t = download(r)
                if (discarded.remove(r.trackId)) {
                    // Cancelled or removed during the last, non-cancellable step: not kept.
                    File(OfflineStore.audioDir, t.file).delete()
                    if (t.cover.isNotBlank()) File(OfflineStore.coverDir, t.cover).delete()
                    throw CancellationException("Download removed while finishing")
                }
                // Already on the IO scope: the index rewrite stays off the main thread. A failed index
                // write throws, the song not kept (its files deleted).
                OfflineStore.add(t)
                // Removed between the check above and the index write: not left in the downloads.
                if (discarded.remove(r.trackId)) {
                    OfflineStore.remove(r.trackId)
                    throw CancellationException("Download removed while finishing")
                }
                completed.incrementAndGet()
                markUnavailable(r.trackId, null)
                withContext(Dispatchers.Main) { requests.remove(r.trackId) }
                // Its lyrics kept with it, for playing offline (looked up behind, one song at a time).
                if (com.music.spotui.data.preferences.LyricsOfflinePref.on) com.music.spotui.data.api.LyricsApi.keepForOffline(
                    com.music.spotui.data.api.LyricsApi.Track(r.trackId, r.title, r.artist, r.album, r.durationMs, r.coverUrl))
                null
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    // The same request can resume after reopening the player, even if
                    // foregrounding raced with this cancellation. Explicit cancels removed it.
                    if (synchronized(pending) { pending.containsKey(r.trackId) }) {
                        setStatus(r.trackId, OfflineStatus.Queued)
                        queue.trySend(r)
                    }
                }
                throw e
            } catch (e: Unavailable) {
                Log.i(TAG, "${r.title}: ${e.message}")
                markUnavailable(r.trackId, System.currentTimeMillis())
                OfflineStatus.Unavailable
            } catch (e: com.music.spotui.extensions.Extensions.NotAnswering) {
                // Respect a source's cooldown without draining the rest of a large
                // playlist into failures. Queue before waiting so cancellation keeps it.
                if (e.retryAfterMs != null && synchronized(pending) { pending.containsKey(r.trackId) }) {
                    setStatus(r.trackId, OfflineStatus.Queued)
                    queue.trySend(r)
                    kotlinx.coroutines.delay(e.retryAfterMs)
                    return@launch
                }
                // Failed, not unavailable: a source could not answer or was not asked (inactive, still starting),
                // so a tap on the song tries it again.
                Log.i(TAG, "${r.title}: download source not answering: ${e.message}")
                by = e.sources
                OfflineStatus.Failed
            } catch (t: Throwable) {
                if (isStorageFull(t)) {
                    // Every other song needs room too: the queue waits, this one first in it again.
                    Log.w(TAG, "${r.title}: storage full, downloads paused")
                    if (synchronized(pending) { pending.containsKey(r.trackId) }) {
                        setStatus(r.trackId, OfflineStatus.Queued)
                        queue.trySend(r)
                    }
                    pauseForStorage()
                    return@launch
                }
                Log.w(TAG, "${r.title} failed", t)
                OfflineStatus.Failed
            }
            // Connectivity may disappear during a source lookup or transfer. Keep
            // the durable request; the worker's offline gate waits before retrying.
            if (outcome != null && !OfflineStore.isOnline(Graph.app)) {
                if (synchronized(pending) { pending.containsKey(r.trackId) }) {
                    setStatus(r.trackId, OfflineStatus.Queued)
                    queue.trySend(r)
                }
                return@launch
            }
            synchronized(pending) { pending.remove(r.trackId); savePending() }
            if (outcome != null) setStatus(r.trackId, outcome, by)
        }
        running[r.trackId] = job
        job.start()
        job.join()
        running.remove(r.trackId, job)
    }

    private suspend fun download(r: Request): OfflineTrack {
        if (!isDownloadsEnabled(Graph.app)) throw Unavailable("downloads are off")
        val quality = qualityOf(r)
        val tmp = OfflineStore.tmpDir
        val audioTmp = File(tmp, "${r.trackId}.part")
        try {
            val meta = spotifyMeta(r)
            Log.i(TAG, "${meta.title}: isrc=${meta.isrc ?: "-"}")

            // ── The files the download-source extensions give, tried in their order; each one
            // is checked (real audio, the song's length) before it is taken.
            val file = resolveAndFetch(r, meta, audioTmp, quality)
            currentCoroutineContext().ensureActive()

            val out: File
            if (file.lossy != null) {
                // A small file as the source served it (M4A, MP3): kept as it is.
                out = File(OfflineStore.audioDir, "${r.trackId}.${file.lossy}")
                if (!audioTmp.renameTo(out)) throw IOException("could not move the file")
            } else if (quality == com.music.spotui.data.preferences.DownloadQuality.SMALL) {
                // "Smallest": the checked FLAC becomes AAC, encoded on the phone.
                out = File(OfflineStore.audioDir, "${r.trackId}.m4a")
                val aacTmp = File(OfflineStore.tmpDir, "${r.trackId}.m4apart")
                try {
                    // Encoding is long: a few at a time, the other downloads go on meanwhile.
                    encodeSlots.withPermit { runInterruptible(Dispatchers.Default) { AacTranscoder.transcode(audioTmp, aacTmp) } }
                    if (aacTmp.length() < 10_000 || !aacTmp.renameTo(out)) throw IOException("could not encode the small file")
                } finally {
                    aacTmp.delete()
                }
            } else {
                out = File(OfflineStore.audioDir, "${r.trackId}.flac")
                if (!audioTmp.renameTo(out)) throw IOException("could not move the file")
            }
            // The audio is complete on disk from here on: "stop all" must not interrupt this last
            // part, or the file would stay out of the index and be swept as a stray at startup.
            return withContext(NonCancellable) {
                val coverFile = File(OfflineStore.coverDir, "${r.trackId}.jpg")
                try {
                    // Kept encrypted: the file only plays in Myspoti, on this phone.
                    runInterruptible(Dispatchers.IO) { OfflineCrypto.encryptInPlace(Graph.app, out) }
                    val cover = runCatching {
                        httpGet(app.myspoti.host.android.Covers.large(meta.coverUrl), coverFile); coverFile.name
                    }.onFailure { coverFile.delete() }.getOrDefault("")
                    OfflineTrack(
                        trackId = r.trackId, title = meta.title, artist = meta.artist, album = meta.album,
                        albumId = meta.albumId, durationMs = meta.durationMs, coverUrl = meta.coverUrl,
                        file = out.name, cover = cover,
                        source = if (quality == com.music.spotui.data.preferences.DownloadQuality.SMALL && file.lossy == null)
                            "${providerWithoutQuality(file.providerName)} AAC ${AacTranscoder.BITRATE / 1000} kbit/s" else file.provider,
                        verified = file.isrcMatched,
                        bytes = out.length(), addedAt = System.currentTimeMillis(), providerId = file.extensionId,
                        extensionQuality = com.music.spotui.extensions.Extensions.qualityLine(file.extensionId, app.myspoti.extensions.SettingSection.DOWNLOADS),
                    )
                } catch (e: Throwable) {
                    // Not encrypted (storage full…): no plain copy is left in the downloads folder.
                    out.delete(); coverFile.delete()
                    throw e
                }
            }
        } finally {
            audioTmp.delete()
        }
    }

    private class Fetched(
        val provider: String,
        val isrcMatched: Boolean,
        /** The id of the download-source extension that supplied it. */
        val extensionId: String,
        /** The extension of a lossy file kept as served (m4a, mp3); null for a FLAC. */
        val lossy: String? = null,
        /** Source name before the measured quality is appended (encoding may change it). */
        val providerName: String = provider,
    )

    /** This download's quality: the one chosen when it started, else Settings (CD when Settings says "ask"). */
    private fun qualityOf(r: Request): com.music.spotui.data.preferences.DownloadQuality =
        com.music.spotui.data.preferences.DownloadQuality.saved(r.quality)
            ?: com.music.spotui.data.preferences.DownloadQuality.saved(com.music.spotui.data.preferences.getDownloadQuality(Graph.app).name)
            ?: com.music.spotui.data.preferences.DownloadQuality.CD

    /** The quality as a download-source extension is asked for it. */
    internal fun queryQuality(q: com.music.spotui.data.preferences.DownloadQuality): String = when (q) {
        com.music.spotui.data.preferences.DownloadQuality.HI_RES -> "hi-res"
        com.music.spotui.data.preferences.DownloadQuality.SMALL -> "small"
        else -> "cd"
    }

    /**
     * Asks the download-source extensions for [meta]'s files and saves the first one that works
     * into [out]: all of them are asked at once, and their files are tried best fit to [quality]
     * first ([downloadFit]; ties: the exact recording, then the user's order, then the order the
     * extension gave). When none of a round's files can be used, the extensions that answered
     * meanwhile are tried. Unavailable when no extension has a file, or none of them could be used.
     */
    private suspend fun resolveAndFetch(r: Request, meta: Meta, out: File, quality: com.music.spotui.data.preferences.DownloadQuality): Fetched {
        val track = com.music.spotui.extensions.Extensions.trackInfo(r.trackId, meta.title, meta.artist, meta.album, meta.durationMs, meta.coverUrl)
            .copy(isrc = meta.isrc)
        val seen = mutableListOf<String>()
        var tried = 0
        // The last error of a file that could not be fetched (not refused or failed a check): the song is then
        // a download that failed and can be tried again, not a recording that was not found.
        var fetchError: Exception? = null
        val fetched = com.music.spotui.extensions.Extensions.download(
            track, queryQuality(quality),
            fit = { files -> files.maxOf { downloadFit(quality, it) } },
            bestFit = BEST_FIT,
            graceMs = { best -> if (best >= BEST_FIT) GRACE_BEST_MS else GRACE_MS },
        ) { offers ->
            seen += offers.map { it.name }
            val files = downloadOrder(quality, offers.map { it.files })
            Log.i(TAG, "${meta.title}: trying ${files.size} files from ${offers.joinToString { it.name }}")
            files.firstNotNullOfOrNull { (i, file) ->
                tried++
                fetchOne(r, meta, out, file, offers[i].extensionId, offers[i].name) { fetchError = it }
            }
        }
        if (fetched != null) {
            com.music.spotui.extensions.Extensions.downloaded(fetched.extensionId, meta.title)
            return fetched
        }
        if (seen.isEmpty()) throw Unavailable("no download source has this song")
        fetchError?.let { throw IOException("none of the $tried files from ${seen.joinToString()} could be fetched: ${it.message}", it) }
        throw Unavailable("none of the $tried files from ${seen.joinToString()} could be used")
    }

    /**
     * [file] saved into [out] and checked, or null when it could not be fetched or is not the song
     * ([onFetchError] hears of a failure that is not a refusal).
     */
    private suspend fun fetchOne(
        r: Request, meta: Meta, out: File, file: app.myspoti.extensions.DownloadFile, extensionId: String, extension: String,
        onFetchError: (Exception) -> Unit,
    ): Fetched? {
        currentCoroutineContext().ensureActive()
        setStatus(r.trackId, OfflineStatus.Downloading(-1f))
        val provider = file.provider ?: extension
        var label = provider
        val ok = try {
            when {
                file.format == "dash-flac" -> runInterruptible(Dispatchers.IO) {
                    DashFlacRemux.download("data:application/dash+xml;base64,${file.manifest}", out, file.headers)
                }
                else -> fetchWithProgress(r.trackId, file.url!!, out, file.headers)
            } && out.length() >= 10_000 && runInterruptible(Dispatchers.IO) {
                file.transform?.let { spec ->
                    val staged = File.createTempFile("download-transform-", ".partial", out.parentFile)
                    try {
                        out.inputStream().use { input -> staged.outputStream().use { output ->
                            app.myspoti.extensions.PatternedBlowfish.transform(input, output, spec)
                        } }
                        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("transform cancelled")
                        java.nio.file.Files.move(staged.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    } finally { staged.delete() }
                }
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // No other file or source would fit either: the download stops here.
            if (isStorageFull(e)) throw e as? StorageFull ?: StorageFull(e)
            Log.w(TAG, "${meta.title}: $label ${file.format}: ${e.message}")
            if (e !is app.myspoti.extensions.ExtensionMediaHttp.Refused && !app.myspoti.extensions.SafeNet.isRefusal(e)) onFetchError(e)
            false
        }
        if (!ok) return null
        val refused = runCatching {
            if (file.lossless) {
                val actual = checkFlacHeader(out, meta)
                flacTruncated(out.length(), actual)?.let { throw Truncated(it) }
                label = downloadSourceLabel(provider, actual)
                if (file.bitDepth != null && file.bitDepth != actual.bitDepth)
                    Log.i(TAG, "${meta.title}: source labelled ${file.bitDepth}-bit, file is ${actual.bitDepth}-bit")
            } else checkAudio(out, meta)
        }.exceptionOrNull()
        if (refused != null) {
            Log.i(TAG, "${meta.title}: $label: ${refused.message}")
            // A cut transfer is a failed download (tried again later), not a file that is not the song.
            if (refused is Truncated) onFetchError(refused)
            return null
        }
        if (!file.lossless) {
            Log.i(TAG, "${meta.title}: saved $label ${file.format}")
            return Fetched(label, file.isrcMatched, extensionId, lossy = file.format)
        }
        Log.i(TAG, "${meta.title}: saved FLAC from $label")
        return Fetched(label, file.isrcMatched, extensionId, providerName = provider)
    }

    /**
     * A STREAMINFO read on the saved file: anything that is not a FLAC file (an encrypted or
     * AAC stream) is refused, a preview or another cut is caught (the header states the real
     * length). Bit depth and sample rate come from the file, not the extension's label.
     */
    private fun checkFlacHeader(file: File, meta: Meta): FlacStreamInfo {
        val actual = runCatching {
            file.inputStream().use { s ->
                val head = ByteArray(42); var off = 0
                while (off < head.size) { val n = s.read(head, off, head.size - off); if (n < 0) break; off += n }
                flacStreamInfo(head.copyOf(off))
            }
        }.getOrNull() ?: throw Unavailable("the source did not send a FLAC file")
        checkLength(actual.durationSeconds, meta)
        Log.d(TAG, "${meta.title}: FLAC ${actual.durationSeconds}s, ${actual.bitDepth}-bit, ${actual.sampleRate} Hz")
        return actual
    }

    /** An M4A / MP3 as served: the phone's own extractor must find an audio track of the song's length. */
    private fun checkAudio(file: File, meta: Meta) {
        val extractor = android.media.MediaExtractor()
        val seconds = try {
            extractor.setDataSource(file.path)
            val format = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
                .firstOrNull { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw Unavailable("the source did not send an audio file")
            if (format.containsKey(android.media.MediaFormat.KEY_DURATION)) format.getLong(android.media.MediaFormat.KEY_DURATION) / 1_000_000 else -1L
        } catch (e: IOException) {
            throw Unavailable("the file could not be read: ${e.message}")
        } finally {
            extractor.release()
        }
        // No length in the track's header (some MP3 streams): the file's own metadata is asked next.
        val known = seconds.takeIf { it > 0 } ?: runCatching {
            android.media.MediaMetadataRetriever().let { r ->
                try {
                    r.setDataSource(file.path)
                    r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.div(1000)
                } finally { r.release() }
            }
        }.getOrNull()?.takeIf { it > 0 }
        if (known != null) checkLength(known, meta)
        else Log.w(TAG, "${meta.title}: length of the file unknown, not compared with the song's")
    }

    private fun checkLength(seconds: Long, meta: Meta) {
        lengthMismatch(seconds, meta.durationMs)?.let { throw Unavailable("backed out: $it") }
    }

    private data class Meta(
        val title: String, val artist: String, val album: String, val albumId: String,
        val durationMs: Long, val coverUrl: String, val isrc: String?,
    )

    /** The request, completed by Spotify's track (ISRC, and anything the list lacked). */
    private suspend fun spotifyMeta(r: Request): Meta {
        val api = app.myspoti.host.android.MyspotiRuntime.api
        // A download the network's return started in the background: the page that is asked may sleep.
        if (app.myspoti.host.android.MyspotiRuntime.host.asleep) app.myspoti.host.android.MyspotiRuntime.awaitPage(15_000, "a download")
        val uri = "spotify:track:${r.trackId}"
        val t = runCatching { api.catalog.track(uri) }.onFailure { Log.w(TAG, "${r.title}: Spotify track: $it") }.getOrNull()
        val isrc = runCatching { api.catalog.isrc(uri) }.onFailure { Log.w(TAG, "${r.title}: ISRC: $it") }.getOrNull()
        val cover = r.coverUrl.ifBlank { t?.album?.images?.maxByOrNull { it.width ?: 0 }?.url.orEmpty() }
        return Meta(
            title = r.title.ifBlank { t?.name.orEmpty() },
            artist = r.artist.ifBlank { t?.artists?.joinToString(", ") { it.name }.orEmpty() },
            album = r.album.ifBlank { t?.album?.name.orEmpty() },
            albumId = r.albumId.ifBlank { t?.album?.uri?.substringAfterLast(':').orEmpty() },
            durationMs = r.durationMs.takeIf { it > 0 } ?: t?.durationMs ?: 0L,
            coverUrl = cover,
            isrc = isrc?.let(::normalizeIsrc),
        ).also { if (it.title.isBlank() || it.artist.isBlank()) throw Unavailable("no track metadata") }
    }

    private suspend fun httpGet(url: String, out: File) = runInterruptible {
        InterruptibleHttp.read(YouTubeSource.http.newCall(okhttp3.Request.Builder().url(url).build())) { res ->
            if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
            val body = res.body ?: throw IOException("empty body")
            out.outputStream().use { body.byteStream().copyTo(it) }
        }
    }

    /**
     * Downloads the file URL into [out] with HTTP **Range** requests in chunks,
     * reporting progress: a plain streaming GET with a browser User-Agent and the
     * extension's headers, retried per chunk on resets.
     */
    private suspend fun fetchWithProgress(trackId: String, url: String, out: File, headers: Map<String, String> = emptyMap()): Boolean {
        // A quick HEAD for the size: the progress bar needs it (-1 when the server says nothing).
        val total = runInterruptible(Dispatchers.IO) { contentLength(url, headers) }
        val watcher = if (total > 0) scope.launch {
            while (isActive) {
                setStatus(trackId, OfflineStatus.Downloading((out.length().toFloat() / total).coerceIn(0f, 1f)))
                delay(400)
            }
        } else null
        try {
            return runInterruptible(Dispatchers.IO) { rangedDownload(url, out, total, headers) }
        } finally {
            watcher?.cancel()
            setStatus(trackId, OfflineStatus.Downloading(-1f))
        }
    }

    /**
     * The byte range loop, shared with [PodcastDownloader]: a publisher's MP3 is fetched the
     * same way (follows the 302s to podtrac/radiofrance/simplecast, restarts from zero when a
     * server ignores Range, retries each chunk three times).
     */
    internal fun rangedDownload(url: String, out: File, knownTotal: Long, headers: Map<String, String> = emptyMap()): Boolean {
        val chunk = 4L * 1024 * 1024 // 4 MB: the stream gets its turn between two chunks
        var total = knownTotal
        checkSpace(out, total)
        java.io.RandomAccessFile(out, "rw").use { output ->
            output.setLength(0)
            while (true) {
                // A chunk is [start, end]; a retry resumes where the bytes stopped, never re-appends.
                val end = if (total > 0) minOf(output.length() + chunk - 1, total - 1) else output.length() + chunk - 1
                var done = false
                var attempt = 0
                yieldToPlayer()
                while (true) {
                    attempt++
                    val position = output.length()
                    // The safe client (see MediaHttp): redirects followed by hand and re-checked, the headers kept on their own host only.
                    try {
                        MediaHttp.open(url, headers = headers, fixed = mapOf("User-Agent" to DownloadUa, "Range" to "bytes=$position-$end"), timeoutMs = 60_000).use { conn ->
                            val code = conn.response.code
                            // Asked past the end of a file whose size was unknown: it is complete.
                            if (code == 416 && total <= 0 && position > 0) { done = true; return@use }
                            if (code !in 200..299) throw IOException("stream HTTP $code")
                            val full = code != 206 // server ignored Range → the whole body, from byte 0
                            if (full) output.setLength(0)
                            // A part must be the one asked for: bytes from elsewhere in the file would be
                            // written at the wrong place and make a file that plays wrong.
                            if (!full) {
                                val span = contentRangeSpan(conn.response.header("Content-Range"))
                                if (span == null || span.first != position || span.last > end)
                                    throw IOException("stream sent ${conn.response.header("Content-Range") ?: "no Content-Range"} for bytes $position-$end")
                            }
                            if (total <= 0) {
                                total = contentRangeTotal(conn.response.header("Content-Range")) ?: -1L
                                checkSpace(out, total)
                            }
                            output.seek(output.length())
                            val expected = if (full) -1L else end - position + 1
                            var got = 0L
                            conn.response.body.byteStream().use { input ->
                                val buf = ByteArray(256 * 1024)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    // Never more than the part asked for, whatever the server sends after it.
                                    val keep = if (expected >= 0) minOf(n.toLong(), expected - got).toInt() else n
                                    output.write(buf, 0, keep)
                                    got += keep
                                    if (expected in 0..got) break
                                }
                            }
                            if (full) {
                                // The whole file in one answer: all of it, or a cut transfer (tried again). Only
                                // this answer's own length counts: a HEAD may size another file (ads put in).
                                val want = conn.response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 } ?: -1L
                                if (want > 0 && got != want) throw IOException("stream sent $got of $want bytes")
                                if (want > 0) total = want
                                done = true
                            }
                            // A short chunk with the size still unknown is the end of the stream.
                            else if (total <= 0 && got < expected) done = true
                            // An empty part of a file of known size would be asked for again and again.
                            else if (got == 0L) throw IOException("stream sent no bytes for $position-$end")
                        }
                        break
                    } catch (e: IOException) {
                        // A full storage stays full: no retry.
                        if (isStorageFull(e)) throw e as? StorageFull ?: StorageFull(e)
                        if (e is NoRoom) throw e
                        if (attempt >= 3 || e is app.myspoti.extensions.ExtensionMediaHttp.Refused || app.myspoti.extensions.SafeNet.isRefusal(e)) throw e
                        Log.w(TAG, "chunk at ${output.length()} failed (attempt $attempt): ${e.message}")
                    }
                }
                if (done) break
                if (total in 1..output.length()) break
            }
            // Whatever ended the loop, a file of known size is kept only whole.
            if (total > 0 && output.length() != total) throw IOException("stream ended at ${output.length()} of $total bytes")
        }
        return true
    }

    /** A download of [expected] bytes into [out] needs this much room: the file, its encrypted copy, a margin. */
    private const val SPACE_FACTOR = 2.2
    private const val UNAVAILABLE_RETRY_MS = 3L * 24 * 60 * 60 * 1000
    /** How much room must be made before a queue paused for a full storage goes on by itself. */
    private const val FREED_MIN = 50L * 1024 * 1024

    /** [NoRoom] before a byte is fetched when [out]'s storage cannot take [expected] bytes (known). */
    internal fun checkSpace(out: File, expected: Long) {
        if (expected <= 0) return
        val free = out.absoluteFile.parentFile?.usableSpace ?: return
        // 0: the size could not be read, not a full storage.
        val need = (expected * SPACE_FACTOR).toLong()
        if (free in 1 until need) throw NoRoom(need, free)
    }

    /**
     * The song playing here is loading: downloads wait (up to 30 s) so they do not starve
     * it, or the player's stall watchdog would take it for stuck and skip it.
     */
    private fun yieldToPlayer() {
        var waited = 0
        while (waited < 30_000 && playerStarving()) {
            Thread.sleep(500); waited += 500
        }
    }

    private fun playerStarving(): Boolean = runCatching {
        com.music.spotui.di.SongPlayer.isPlaying() && com.music.spotui.di.SongPlayer.isBuffering &&
            com.music.spotui.di.SongPlayer.activeDevice.value == null && !com.music.spotui.di.LocalPlayer.active.value
    }.getOrDefault(false)

    private fun contentLength(url: String, headers: Map<String, String> = emptyMap()): Long =
        runCatching {
            MediaHttp.open(url, "HEAD", headers, mapOf("User-Agent" to DownloadUa)).use { conn ->
                if (conn.response.code !in 200..299) -1L
                else conn.response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 } ?: -1L
            }
        }.getOrDefault(-1L)

    // ── Pure helpers (unit-tested) ──

    /** File hosts expect a browser-ish User-Agent on downloads. */
    internal const val DownloadUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    internal data class FlacStreamInfo(val sampleRate: Int, val bitDepth: Int, val channels: Int, val totalSamples: Long) {
        val durationSeconds: Long get() = totalSamples / sampleRate
    }

    /** The first metadata block must be the complete, 34-byte FLAC STREAMINFO block. */
    internal fun flacStreamInfo(head: ByteArray): FlacStreamInfo? {
        if (head.size < 42 || String(head, 0, 4, Charsets.US_ASCII) != "fLaC") return null
        if ((head[4].toInt() and 0x7F) != 0 || head[5] != 0.toByte() || head[6] != 0.toByte() || head[7] != 34.toByte()) return null
        // Bytes 18..25: sample rate (20 bits), channels (3), bits/sample (5), total samples (36).
        var bits = 0L
        for (i in 18..25) bits = (bits shl 8) or (head[i].toLong() and 0xFF)
        val sampleRate = (bits ushr 44).toInt()
        val channels = ((bits ushr 41) and 7).toInt() + 1
        val bitDepth = ((bits ushr 36) and 31).toInt() + 1
        val totalSamples = bits and 0xFFFFFFFFFL
        if (sampleRate !in 1..768_000 || bitDepth !in 4..32 || totalSamples <= 0) return null
        return FlacStreamInfo(sampleRate, bitDepth, channels, totalSamples)
    }

    /**
     * Why a FLAC of [bytes] cannot hold all of [info]'s audio (a cut transfer), or null. FLAC keeps
     * music at about half its PCM size; under a tenth of it (more than even quiet, sparse
     * music compresses), frames are missing.
     */
    internal fun flacTruncated(bytes: Long, info: FlacStreamInfo): String? {
        val pcm = info.totalSamples * info.channels * info.bitDepth / 8
        return if (pcm > 0 && bytes < pcm / 10) "the file is $bytes bytes, too small for ${info.durationSeconds}s of FLAC (a cut transfer)" else null
    }

    /**
     * The storage is full: ENOSPC anywhere in [e]'s causes (the errno, or its text in an
     * [IOException]'s message, as Android words it).
     */
    internal fun isStorageFull(e: Throwable?): Boolean {
        var t = e
        var depth = 0
        while (t != null && depth++ < 16) {
            val cur = t
            if (cur is StorageFull) return true
            if (runCatching { cur is android.system.ErrnoException && cur.errno == android.system.OsConstants.ENOSPC }.getOrDefault(false)) return true
            val m = cur.message.orEmpty()
            if (m.contains("ENOSPC") || m.contains("No space left", ignoreCase = true)) return true
            t = cur.cause
        }
        return false
    }

    /** Length from a checked FLAC STREAMINFO header. */
    internal fun flacDurationSec(head: ByteArray): Int? = flacStreamInfo(head)?.durationSeconds?.toInt()

    /** Strip descriptive quality suffixes before appending what the file actually contains. */
    internal fun providerWithoutQuality(provider: String): String = provider.trim()
        .replace(Regex("(?i)(?:\\s+(?:\\d{1,2}\\s*-?\\s*bit|hi[- ]?res))+$"), "").trim()

    internal fun downloadSourceLabel(provider: String, actual: FlacStreamInfo): String {
        val rate = if (actual.sampleRate % 1000 == 0) (actual.sampleRate / 1000).toString()
            else "%.1f".format(java.util.Locale.ROOT, actual.sampleRate / 1000.0)
        return "${providerWithoutQuality(provider)} ${actual.bitDepth}-bit · $rate kHz"
    }

    /** The best [downloadFit]. */
    internal const val BEST_FIT = 3
    /** How long the best fit waits for the extensions above it, once it is in. */
    private const val GRACE_BEST_MS = 2_000L
    /** How long a lesser fit waits for a better one from a slower extension. */
    private const val GRACE_MS = 8_000L

    /**
     * How well [file] fits [quality], up to [BEST_FIT]: hi-res wants more than 16-bit or 48 kHz,
     * CD a 16-bit FLAC (a bigger one next), small a file kept as served (a FLAC is encoded to AAC
     * on the phone). A lossy file for CD or hi-res comes last, but is still kept as served.
     */
    internal fun downloadFit(quality: com.music.spotui.data.preferences.DownloadQuality, file: app.myspoti.extensions.DownloadFile): Int = when (quality) {
        com.music.spotui.data.preferences.DownloadQuality.SMALL -> if (file.lossless) 2 else 3
        com.music.spotui.data.preferences.DownloadQuality.HI_RES -> when {
            !file.lossless -> 1
            (file.bitDepth ?: 0) > 16 || (file.sampleRate ?: 0) > 48_000 -> 3
            else -> 2
        }
        else -> when {
            !file.lossless -> 1
            (file.bitDepth ?: 16) > 16 -> 2
            else -> 3
        }
    }

    /**
     * The files of a round's [offers] (best first, as [Extensions.download] gave them) in the
     * order they are tried, each with its offer's index: best fit, then the exact recording
     * (found by ISRC), then the offers' order, then each extension's own order.
     */
    internal fun downloadOrder(quality: com.music.spotui.data.preferences.DownloadQuality, offers: List<List<app.myspoti.extensions.DownloadFile>>): List<Pair<Int, app.myspoti.extensions.DownloadFile>> =
        offers.flatMapIndexed { i, files -> files.map { i to it } }
            .sortedWith(compareByDescending<Pair<Int, app.myspoti.extensions.DownloadFile>> { downloadFit(quality, it.second) }.thenByDescending { it.second.isrcMatched })

    /** Why a file of [seconds] is not the song of [durationMs], or null when it is (or the song's length is unknown). */
    internal fun lengthMismatch(seconds: Long, durationMs: Long): String? {
        val expected = durationMs / 1000
        return when {
            expected <= 0 -> null
            seconds < expected - SHORTER_MAX -> "the file is ${seconds}s, the song ${expected}s (a preview)"
            seconds > expected + LONGER_MAX -> "the file is ${seconds}s, the song ${expected}s (another version)"
            else -> null
        }
    }

    /** "bytes 0-99/1234" → 1234; null when absent or "*". */
    /** "bytes 100-199/1234" → 100..199; null when absent or not that shape. */
    fun contentRangeSpan(header: String?): LongRange? {
        val m = Regex("""^\s*bytes\s+(\d+)-(\d+)/(\d+|\*)\s*$""", RegexOption.IGNORE_CASE).find(header ?: return null) ?: return null
        val first = m.groupValues[1].toLongOrNull() ?: return null
        val last = m.groupValues[2].toLongOrNull() ?: return null
        return if (last >= first) first..last else null
    }

    fun contentRangeTotal(header: String?): Long? =
        header?.substringAfterLast('/', "")?.trim()?.toLongOrNull()?.takeIf { it > 0 }

    /** "US-UM7-17-03861" / "usum71703861" → "USUM71703861"; null when not an ISRC. */
    fun normalizeIsrc(raw: String): String? =
        raw.uppercase().filter { it.isLetterOrDigit() }.takeIf { Regex("[A-Z]{2}[A-Z0-9]{3}\\d{7}").matches(it) }
}
