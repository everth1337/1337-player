package com.music.spotui.data.offline

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A song kept for offline listening, in the app's private storage. */
data class OfflineTrack(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: String,
    val durationMs: Long,
    val coverUrl: String,
    /** Audio file name in [OfflineStore]'s audio folder. */
    val file: String,
    /** Cover file name in the covers folder, empty when it could not be fetched. */
    val cover: String,
    /** Where the audio came from (the download-source extension's provider, or "podcast"). */
    val source: String,
    /** The extension found the file by the song's ISRC (older downloads: checked against a preview). */
    val verified: Boolean,
    val bytes: Long,
    val addedAt: Long,
    /**
     * Music or podcast episode. Entries written before this field existed are music, so an
     * older index stays valid (and its files are not swept as strays).
     */
    val kind: String = KIND_MUSIC,
    /**
     * The id of the download-source extension that supplied the file. Null when unknown: a
     * podcast episode, or a download made before this field existed.
     */
    val providerId: String? = null,
    /**
     * The download-source extension's own quality setting when the file was fetched
     * ("Quality: FLAC", manifest `role: quality`), for Stats for nerds; null without one.
     */
    val extensionQuality: String? = null,
) {
    val isEpisode: Boolean get() = kind == KIND_PODCAST

    fun toJson(): JSONObject = JSONObject()
        .put("id", trackId).put("title", title).put("artist", artist).put("album", album)
        .put("albumId", albumId).put("duration", durationMs).put("coverUrl", coverUrl)
        .put("file", file).put("cover", cover).put("source", source).put("verified", verified)
        .put("bytes", bytes).put("added", addedAt).put("kind", kind)
        .apply { providerId?.let { put("providerId", it) } }
        .apply { extensionQuality?.let { put("extQuality", it) } }

    companion object {
        const val KIND_MUSIC = "MUSIC"
        const val KIND_PODCAST = "PODCAST"

        fun fromJson(o: JSONObject) = OfflineTrack(
            trackId = o.getString("id"), title = o.optString("title"), artist = o.optString("artist"),
            album = o.optString("album"), albumId = o.optString("albumId"), durationMs = o.optLong("duration"),
            coverUrl = o.optString("coverUrl"), file = o.getString("file"), cover = o.optString("cover"),
            source = o.optString("source"), verified = o.optBoolean("verified"), bytes = o.optLong("bytes"),
            addedAt = o.optLong("added"),
            // Absent in an index written before podcasts: those entries are all music.
            kind = o.optString("kind").ifBlank { KIND_MUSIC },
            // Absent in an index written before it was kept: unknown.
            providerId = o.optString("providerId").ifBlank { null },
            extensionQuality = o.optString("extQuality").ifBlank { null },
        )
    }
}

/** Where a download stands, for the badges and buttons. */
sealed interface OfflineStatus {
    data object Queued : OfflineStatus
    /** [progress] 0..1, or -1 while the source is looked up / checked. */
    data class Downloading(val progress: Float) : OfflineStatus
    data object Done : OfflineStatus
    /** No recording that matches the Spotify track was found. */
    data object Unavailable : OfflineStatus
    /** Network or storage error: can be tried again. */
    data object Failed : OfflineStatus
}

/**
 * Downloaded songs. Files live in the app's private storage (filesDir/offline), so
 * only Myspoti plays them: they are not in the phone's Music folder or MediaStore.
 */
object OfflineStore {
    private lateinit var root: File
    private val lock = Any()

    /** Downloaded songs by Spotify track id; every screen reads this. */
    val tracks: SnapshotStateMap<String, OfflineTrack> = mutableStateMapOf()
    /** Songs in the download queue, or whose last attempt did not succeed. */
    val status: SnapshotStateMap<String, OfflineStatus> = mutableStateMapOf()
    /**
     * Songs a list sync took off the phone (never the ones the user removed), by track id: their files
     * wait in the trash folder for [TrashRules.KEEP_DAYS] days and can be put back ([restore]).
     */
    val trash: SnapshotStateMap<String, TrashedTrack> = mutableStateMapOf()
    /** The download sources a [OfflineStatus.Failed] song waits for (not answering, inactive, still starting), by track id. */
    val notAnswering: SnapshotStateMap<String, String> = mutableStateMapOf()

    fun init(context: Context) {
        if (::root.isInitialized) return
        val plain = load(File(context.filesDir, "offline"))
        // Songs downloaded before encryption existed: encrypted once, in the background. One file at a
        // time under [folderLock], and not after the folder was moved (another account's in its place,
        // where a file of the same name would be read as this one's): what is left goes at the next launch.
        val start = moves
        if (plain.isNotEmpty()) Thread {
            for (f in plain) {
                val done = synchronized(folderLock) {
                    if (moves != start) return@synchronized false
                    runCatching { OfflineCrypto.encryptInPlace(context.applicationContext, f) }
                        .onFailure { android.util.Log.w("Offline", "could not encrypt ${f.name}: ${it.message}") }
                    true
                }
                if (!done) break
            }
        }.apply { name = "offline-encrypt"; priority = Thread.MIN_PRIORITY }.start()
    }

    /** Held while a downloaded file is encrypted in place, and while the downloads folder is moved. */
    private val folderLock = Any()
    /** How many times the downloads folder was moved (see [moving]). */
    @Volatile private var moves = 0

    /** Runs [block], which moves the downloads folder (OfflineAccounts), never during a file's encryption. */
    internal fun <T> moving(block: () -> T): T = synchronized(folderLock) { moves++; block() }

    /**
     * Reads the downloads folder again (off the main thread: it reads the index and sweeps the
     * folders): another account's downloads were put in its place.
     */
    fun reopen(context: Context) {
        synchronized(lock) {
            status.clear()
            load(File(context.filesDir, "offline"))
        }
    }

    /** Reads the downloads in [dir] into [tracks]; returns the audio files of the songs found. */
    internal fun load(dir: File): List<File> = synchronized(lock) {
        root = dir
        tracks.clear()
        localIds.clear()
        indexComplete = false
        audioDir.mkdirs(); coverDir.mkdirs()
        // Partial files of a download the process did not survive (killed, force-stopped): their
        // `finally` never ran, and temp names are random, so nothing would ever reuse or delete them.
        // Only old ones: a download running right now (an account switch reloads) keeps its file.
        val staleBefore = System.currentTimeMillis() - 60 * 60 * 1000L
        File(root, "tmp").listFiles()?.forEach { if (it.isFile && it.lastModified() < staleBefore) it.delete() }
        // The index lists only finished files; anything else in the folders is a leftover.
        // An index that cannot be read fully is never trusted to delete anything: the last
        // good copy is used instead, and if that fails too the files are all kept. Only the
        // index itself, read in full, sweeps leftovers: the last good copy is older and lacks
        // the songs added since, so with it (or with no index) the files it does not list are
        // moved to the recovered folder, which nothing deletes, rather than swept by a later load.
        val read = readIndex(indexFile) ?: run {
            if (indexFile.exists()) {
                // Kept for a look later; a full storage must not stop the downloads from being read.
                runCatching { indexFile.copyTo(File(root, "index.corrupt-${System.currentTimeMillis()}.json"), overwrite = true) }
                runCatching { android.util.Log.w("Offline", "download index unreadable; using the backup, no file deleted") }
            }
            readIndex(backupFile)
        }
        val list = read?.tracks.orEmpty()
        val kept = list.filter { File(audioDir, it.file).isFile }
        kept.forEach { tracks[it.trackId] = it; localIds[localIdOf(it.trackId)] = it.trackId }
        val names = kept.map { it.file }.toSet()
        val covers = kept.map { it.cover }.toSet()
        if (read != null && read.complete && read.file == indexFile) {
            // Read in full from the index itself: the next write may keep it as the backup.
            indexComplete = true
            if (kept.size != list.size) saveIndex()
            audioDir.listFiles()?.forEach { if (it.name !in names) it.delete() }
            coverDir.listFiles()?.forEach { if (it.name !in covers) it.delete() }
            val lyrics = kept.map { lyricsName(it.trackId) }.toSet()
            lyricsDir.listFiles()?.forEach { if (it.name !in lyrics) it.delete() }
        } else {
            val aside = keepAside(audioDir, names, File(recoveredDir, "audio")) + keepAside(coverDir, covers, File(recoveredDir, "covers"))
            if (aside > 0) runCatching { app.myspoti.host.android.Logbook.log("offline: download index not read in full; $aside files the index does not list kept in ${recoveredDir.name}/") }
            if (read != null && read.complete) saveIndex()
        }
        loadTrash()
        kept.map { File(audioDir, it.file) }
    }

    // ── Trash ──

    private val trashDir: File get() = File(root, "trash")
    private val trashIndexFile: File get() = File(trashDir, "index.json")
    private fun trashFile(sub: File, name: String) = File(File(trashDir, sub.name), name)

    /**
     * Reads the trash. An entry without its file (a move the process did not survive, the song still
     * in the downloads) is dropped, and a file no entry lists is deleted, only when the list was read.
     */
    private fun loadTrash() {
        trash.clear()
        if (!trashDir.isDirectory) return
        val list = runCatching {
            if (!trashIndexFile.exists()) emptyList() else JSONArray(trashIndexFile.readText()).let { a ->
                (0 until a.length()).mapNotNull { i ->
                    runCatching { a.getJSONObject(i).let { TrashedTrack(OfflineTrack.fromJson(it), it.optLong("trashed")) } }.getOrNull()
                }
            }
        }.getOrNull() ?: return
        list.filter { it.track.trackId !in tracks && trashFile(audioDir, it.track.file).isFile }.forEach { trash[it.track.trackId] = it }
        val kept = trash.values.map { it.track }
        sweep(audioDir, kept.map { it.file }); sweep(coverDir, kept.map { it.cover }); sweep(lyricsDir, kept.map { lyricsName(it.trackId) })
        if (kept.size != list.size) saveTrash()
        purgeTrash()
    }

    private fun sweep(sub: File, listed: List<String>) {
        val names = listed.toSet()
        File(trashDir, sub.name).listFiles()?.forEach { if (it.name !in names) it.delete() }
    }

    /** False when the list could not be saved (storage full…): the one before is kept. */
    private fun saveTrash(): Boolean = runCatching {
        val a = JSONArray()
        trash.values.forEach { a.put(it.track.toJson().put("trashed", it.trashedAt)) }
        com.music.spotui.data.writeTextSafely(trashIndexFile, a.toString())
    }.onFailure { app.myspoti.host.android.Logbook.log("offline: trash list not saved: ${it.message}") }.isSuccess

    /** Moves [from] to [to], over what is there; false when it is still where it was. */
    private fun move(from: File, to: File): Boolean {
        if (!from.isFile) return false
        to.parentFile?.mkdirs()
        to.delete()
        return from.renameTo(to)
    }

    /**
     * Takes [trackIds] off the downloads into the trash. In this order, so that a process killed at
     * any point loses no song: the trash's list, the files, the downloads' index; at the next [load]
     * a song is in the list whose folder has its file. A song that cannot be moved stays downloaded.
     */
    fun trashMany(trackIds: Collection<String>, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val going = trackIds.toSet().mapNotNull { tracks[it] }.filterNot { it.isEpisode }
            if (going.isEmpty()) return
            going.forEach { t -> trash.put(t.trackId, TrashedTrack(t, now))?.let { old -> if (old.track.file != t.file) trashFile(audioDir, old.track.file).delete() } }
            if (!saveTrash()) {
                going.forEach { trash.remove(it.trackId) }
                return
            }
            val moved = going.filter { t ->
                val source = File(audioDir, t.file)
                move(source, trashFile(audioDir, t.file)).also { ok ->
                    if (ok) {
                        if (t.cover.isNotBlank()) move(File(coverDir, t.cover), trashFile(coverDir, t.cover))
                        lyricsFile(t.trackId)?.let { move(it, trashFile(lyricsDir, it.name)) }
                    } else trash.remove(t.trackId)
                } || !source.exists()
            }
            if (moved.size != going.size || moved.any { it.trackId !in trash }) {
                app.myspoti.host.android.Logbook.log("offline: ${going.size - moved.size} songs could not go to the trash, kept")
                saveTrash()
            }
            if (moved.isEmpty()) return
            moved.forEach { tracks.remove(it.trackId); localIds.remove(localIdOf(it.trackId), it.trackId) }
            saveIndex()
            deleted(moved)
        }
        purgeTrash()
        OfflineDownloader.roomMade()
    }

    /**
     * Puts [trackIds] back from the trash into the downloads; returns the ones that are. The index
     * lists them before their files move (see [trashMany]): one without its file is dropped by [load].
     */
    fun restore(trackIds: Collection<String>): Set<String> = synchronized(lock) {
        val back = trackIds.toSet().mapNotNull { trash[it]?.track }.filter { it.trackId !in tracks && trashFile(audioDir, it.file).isFile }
        if (back.isEmpty()) return emptySet()
        if (runCatching { writeIndex(back) }.isFailure) return emptySet()
        val done = back.filter { move(trashFile(audioDir, it.file), File(audioDir, it.file)) }
        done.forEach { t ->
            if (t.cover.isNotBlank()) move(trashFile(coverDir, t.cover), File(coverDir, t.cover))
            lyricsFile(t.trackId)?.let { move(trashFile(lyricsDir, it.name), it) }
            tracks[t.trackId] = t
            localIds[localIdOf(t.trackId)] = t.trackId
            status.remove(t.trackId)
            trash.remove(t.trackId)
        }
        if (done.size != back.size) saveIndex()
        saveTrash()
        done.map { it.trackId }.toSet()
    }

    /** Deletes the songs of the trash whose time is over, or whose room is needed ([TrashRules]). */
    fun purgeTrash(now: Long = System.currentTimeMillis()) {
        if (trash.isEmpty()) return
        synchronized(lock) { dropTrash(TrashRules.expired(trash.values.toList(), root.usableSpace, now)) }
    }

    /** Deletes every song of the trash; returns how many there were. */
    fun emptyTrash(): Int = synchronized(lock) { trash.size.also { dropTrash(trash.keys.toSet()) } }

    private fun dropTrash(ids: Set<String>) {
        if (ids.isEmpty()) return
        ids.forEach { id ->
            val t = trash.remove(id)?.track ?: return@forEach
            trashFile(audioDir, t.file).delete()
            if (t.cover.isNotBlank()) trashFile(coverDir, t.cover).delete()
            trashFile(lyricsDir, lyricsName(id)).delete()
        }
        saveTrash()
    }

    fun trashBytes(): Long = trash.values.sumOf { it.track.bytes }

    /** The cover of a song in the trash: its file there, else its address. */
    fun trashCover(t: OfflineTrack): Any =
        t.cover.takeIf { it.isNotBlank() }?.let { trashFile(coverDir, it) }?.takeIf { it.isFile } ?: t.coverUrl

    /**
     * Moves the files of [from] not in [listed] to [to], under another name when one is in the way;
     * returns how many. A file that cannot be moved stays where it is.
     */
    private fun keepAside(from: File, listed: Set<String>, to: File): Int =
        from.listFiles()?.filter { it.name !in listed }?.count { f ->
            to.mkdirs()
            val target = File(to, f.name).takeUnless { it.exists() } ?: File(to, "${System.currentTimeMillis()}-${f.name}")
            f.renameTo(target)
        } ?: 0

    val audioDir: File get() = File(root, "audio")
    val coverDir: File get() = File(root, "covers")
    /** The lyrics kept with the downloaded songs (see LyricsApi.keepForOffline), one file each. */
    private val lyricsDir: File get() = File(root, "lyrics")
    private fun lyricsName(trackId: String) = "$trackId.json"

    /** Where [trackId]'s lyrics are kept with its download; null for no id, one unfit for a file name, or before [init]. */
    fun lyricsFile(trackId: String): File? =
        if (!::root.isInitialized || !trackId.matches(SAFE_ID)) null else File(lyricsDir, lyricsName(trackId))

    private val SAFE_ID = Regex("[A-Za-z0-9]{1,64}")
    private val indexFile: File get() = File(root, "index.json")
    /** The index before the last write, the fallback when [indexFile] is damaged. */
    private val backupFile: File get() = File(root, "index.json.bak")
    /** Files an index read only in part (or its older copy) did not list: kept, never swept. */
    internal val recoveredDir: File get() = File(root, "recovered")
    internal val pendingFile: File get() = File(root, "pending.json")
    internal val unavailableFile: File get() = File(root, "unavailable.json")
    /** The podcast queue: kept apart so a restart resumes episodes without touching music. */
    internal val podcastPendingFile: File get() = File(root, "podcasts-pending.json")
    val tmpDir: File get() = File(root, "tmp").apply { mkdirs() }

    fun isDownloaded(trackId: String) = trackId.isNotBlank() && tracks.containsKey(trackId)

    /** What the UI shows for a track: downloaded, in the queue, failed… or nothing. */
    fun statusOf(trackId: String): OfflineStatus? =
        if (isDownloaded(trackId)) OfflineStatus.Done else status[trackId]

    /**
     * Keeps [t], downloaded. Throws when the index could not be saved (storage full…): [t] is then
     * not listed, and its files are deleted, so nothing is left on disk that the index does not know.
     */
    fun add(t: OfflineTrack) {
        synchronized(lock) {
            val before = tracks.put(t.trackId, t)
            try {
                writeIndex()
            } catch (e: Exception) {
                if (before != null) tracks[t.trackId] = before else tracks.remove(t.trackId)
                // The files of the entry it would have replaced stay with that entry.
                if (before?.file != t.file) File(audioDir, t.file).delete()
                if (t.cover.isNotBlank() && before?.cover != t.cover) File(coverDir, t.cover).delete()
                throw e
            }
            localIds[localIdOf(t.trackId)] = t.trackId
            status.remove(t.trackId)
            // Downloaded anew: its copy in the trash has no use left.
            if (trash.containsKey(t.trackId)) dropTrash(setOf(t.trackId))
        }
        purgeTrash()
    }

    /**
     * Deletes [trackId]'s download. The files go first (on a full storage that is what frees the
     * space): an index that cannot be saved then still lists a song whose file is gone, which the
     * next [load] drops from the index.
     */
    fun remove(trackId: String) = removeMany(listOf(trackId))

    /** [remove] for many songs, the index saved once after the last. */
    fun removeMany(trackIds: Collection<String>) {
        synchronized(lock) {
            val gone = trackIds.mapNotNull { id ->
                val t = tracks.remove(id) ?: return@mapNotNull null
                localIds.remove(localIdOf(id), id)
                File(audioDir, t.file).delete()
                if (t.cover.isNotBlank()) File(coverDir, t.cover).delete()
                lyricsFile(id)?.delete()
                t
            }
            if (gone.isEmpty()) return
            saveIndex()
            deleted(gone)
        }
        OfflineDownloader.roomMade()
    }

    fun removeAll() {
        synchronized(lock) {
            val all = tracks.values.toList()
            tracks.clear()
            localIds.clear()
            status.clear()
            audioDir.listFiles()?.forEach { it.delete() }
            coverDir.listFiles()?.forEach { it.delete() }
            lyricsDir.listFiles()?.forEach { it.delete() }
            emptyTrash()
            saveIndex()
            deleted(all)
        }
        OfflineDownloader.roomMade()
    }

    /**
     * Downloads [gone] were deleted: the local player's queue stops pointing at their files (see
     * LocalPlayer.downloadsDeleted), on the main thread. Their file, and the song each one is.
     */
    private fun deleted(gone: List<OfflineTrack>) {
        if (gone.isEmpty()) return
        val songs = gone.associate { Uri.fromFile(audioFile(it)).toString() to toSong(it) }
        android.os.Handler(android.os.Looper.getMainLooper()).post { com.music.spotui.di.LocalPlayer.downloadsDeleted(songs) }
    }

    fun totalBytes(): Long = tracks.values.sumOf { it.bytes }

    /** A working internet connection (else downloaded songs play from the phone). */
    fun isOnline(context: Context): Boolean {
        // The data saver on mobile data: the app behaves as offline.
        if (com.music.spotui.data.DataSaver.active) return false
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
        // Not "validated" is not offline: some VPNs, private DNS and Wi-Fi networks never pass
        // Android's check, and treating them as offline played only the downloaded songs of a
        // list, skipping all the others (issue #10).
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** Downloaded songs, newest first. */
    fun list(): List<OfflineTrack> = tracks.values.sortedByDescending { it.addedAt }

    fun audioFile(t: OfflineTrack) = File(audioDir, t.file)
    fun coverFile(t: OfflineTrack): File? = t.cover.takeIf { it.isNotBlank() }?.let { File(coverDir, it) }?.takeIf { it.isFile }

    /** For the local player (player, mini player, notification…). */
    fun toLocalTrack(t: OfflineTrack) = LocalTrack(
        id = localIdOf(t.trackId),
        uri = Uri.fromFile(audioFile(t)),
        title = t.title,
        artist = t.artist,
        album = t.album,
        durationMs = t.durationMs,
        artUri = coverFile(t)?.let { Uri.fromFile(it) } ?: Uri.parse(app.myspoti.host.android.Covers.large(t.coverUrl)),
        speech = t.isEpisode,
    )

    fun toSong(t: OfflineTrack) = SongsModel(
        id = "track:${t.trackId}".hashCode() and 0x7fffffff,
        title = t.title, album = t.album, singer = t.artist,
        coverUri = coverFile(t)?.let { Uri.fromFile(it).toString() } ?: t.coverUrl,
        // An episode is keyed "episode:<id>" and must keep that url (playback, download state);
        // it has no Spotify track id, and giving it one would send it down the track paths.
        url = if (t.isEpisode) t.trackId else "spotify:track:${t.trackId}",
        spotifyTrackId = if (t.isEpisode) "" else t.trackId,
        durationMs = t.durationMs.toInt(), albumId = t.albumId,
    )

    /** Negative, so it never collides with a MediaStore id (Local Files). */
    fun localIdOf(trackId: String): Long = -1L - (trackId.hashCode().toLong() and 0x7fffffffL)

    /** Track id by [localIdOf], kept with [tracks]: [byLocalId] is asked often (player, queue, stats). */
    private val localIds = java.util.concurrent.ConcurrentHashMap<Long, String>()

    /** The downloaded track a local id plays, or null for files outside the downloads. */
    fun byLocalId(id: Long): OfflineTrack? = localIds[id]?.let { tracks[it] }

    /** An index read from [file]; [complete] is false when some entries could not be read. */
    internal class IndexRead(val file: File, val tracks: List<OfflineTrack>, val complete: Boolean)

    /** [file] read, an empty index when it does not exist, null when it cannot be parsed. */
    internal fun readIndex(file: File): IndexRead? {
        if (!file.exists()) return if (file == indexFile && !backupFile.exists()) IndexRead(file, emptyList(), true) else null
        return runCatching {
            val a = JSONArray(file.readText())
            val all = (0 until a.length()).map { runCatching { OfflineTrack.fromJson(a.getJSONObject(it)) }.getOrNull() }
            IndexRead(file, all.filterNotNull(), all.none { it == null })
        }.getOrNull()
    }

    /**
     * [indexFile] is one this process read in full or wrote itself: the next write keeps it as the
     * backup. False after a damaged index (or none) was read: it must not replace the good backup.
     */
    @Volatile private var indexComplete = false

    /**
     * Saves [tracks] as the index, the one before kept as the backup; throws when the index could not
     * be saved (storage full…). A failed write keeps the last good index (and its backup) rather
     * than a half-written one: both are replaced whole or not at all.
     */
    private fun writeIndex(also: List<OfflineTrack> = emptyList()) {
        val a = JSONArray()
        (tracks.values + also).forEach { a.put(it.toJson()) }
        if (indexComplete && indexFile.exists()) {
            // Not worth failing the write for: the index itself is what matters.
            runCatching { com.music.spotui.data.writeBytesSafely(backupFile, indexFile.readBytes(), sync = false) }
                .onFailure { app.myspoti.host.android.Logbook.log("offline: index backup not saved: ${it.message}") }
        }
        try {
            com.music.spotui.data.writeTextSafely(indexFile, a.toString())
        } catch (e: Exception) {
            app.myspoti.host.android.Logbook.log("offline: index not saved: ${e.message}")
            throw e
        }
        indexComplete = true
    }

    /** [writeIndex], a failure only logged (the next load puts the index right: see [remove]). */
    private fun saveIndex() { runCatching { writeIndex() } }
}
