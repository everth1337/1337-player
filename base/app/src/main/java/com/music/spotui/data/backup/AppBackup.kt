package com.music.spotui.data.backup

import android.content.Context
import android.net.Uri
import app.myspoti.host.android.Logbook
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.preferences.HiddenSongs
import com.music.spotui.radio.RadioFavoritesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Listening history, phone playlists, hidden songs, radio favorites and settings, saved to a file the
 * user chooses and brought back from it. Spotify's sign-in is never in it (see [BackupSettings]), nor
 * are the downloads. Bringing back only adds: nothing on the phone is deleted, the settings are replaced.
 */
object AppBackup {
    /** What a backup holds, shown before it is brought back. */
    data class Summary(val createdAt: Long, val listens: Int, val playlists: Int, val stations: Int, val hidden: Int)

    /** A backup read and checked, ready to be brought back. */
    class Opened internal constructor(internal val content: BackupFile.Content, internal val listens: List<ListenHistory.Listen>, val summary: Summary)

    suspend fun save(context: Context, to: Uri): Unit = withContext(Dispatchers.IO) {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
        val parts = linkedMapOf(
            BackupFile.HISTORY to ListenHistory.all().joinToString("\n") { ListenHistory.toLine(it) },
            BackupFile.PLAYLISTS to LocalPlaylists.export(),
            BackupFile.HIDDEN to HiddenSongs.export(),
            BackupFile.RADIO to RadioFavoritesStore.export(),
            BackupFile.SETTINGS to BackupSettings.export(context).toString(),
        )
        val bytes = java.io.ByteArrayOutputStream().also { BackupFile.write(it, BackupFile.Content(System.currentTimeMillis(), version, parts)) }.toByteArray()
        val out = context.contentResolver.openOutputStream(to, "wt") ?: throw java.io.IOException("the file could not be opened")
        out.use { it.write(bytes) }
        // Read back: a cloud folder or a full storage can take the file and keep only a part of it.
        open(context, to)
        Logbook.log("backup: saved, ${bytes.size / 1024} KB")
    }

    /** Throws [BackupFile.NotABackup] or [BackupFile.TooNew] for a file that cannot be used. */
    suspend fun open(context: Context, from: Uri): Opened = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(from) ?: throw java.io.IOException("the file could not be opened")
        val c = input.use { BackupFile.read(it) }
        val listens = c.parts[BackupFile.HISTORY].orEmpty().lineSequence().mapNotNull(ListenHistory::parse).toList()
        fun count(part: String, of: (JSONObject) -> Int) = runCatching { c.parts[part]?.let { of(JSONObject(it)) } }.getOrNull() ?: 0
        Opened(c, listens, Summary(
            createdAt = c.createdAt, listens = listens.size,
            playlists = count(BackupFile.PLAYLISTS) { it.optJSONArray("playlists")?.length() ?: 0 },
            stations = count(BackupFile.RADIO) { it.optJSONArray("favorites")?.length() ?: 0 },
            hidden = runCatching { org.json.JSONArray(c.parts[BackupFile.HIDDEN] ?: "[]").length() }.getOrDefault(0),
        ))
    }

    /**
     * Brings [backup] back. Each kind on its own: one that fails is logged and the others go on;
     * returns false when one did. The app must be started again after it ([restart]): the settings
     * are read when it starts.
     */
    suspend fun restore(context: Context, backup: Opened): Boolean = withContext(Dispatchers.IO) {
        val parts = backup.content.parts
        var ok = true
        fun part(name: String, run: (String) -> Unit) {
            val text = parts[name]?.takeIf { it.isNotBlank() } ?: return
            runCatching { run(text) }.onFailure { ok = false; Logbook.log("backup: $name not restored: ${it.javaClass.simpleName}") }
        }
        val phoneFiles = runCatching { LocalMusic.tracks(context, refresh = true) }.getOrDefault(emptyList())
        part(BackupFile.HISTORY) { ListenHistory.merge(backup.listens) }
        part(BackupFile.PLAYLISTS) { LocalPlaylists.merge(it, phoneFiles) }
        part(BackupFile.HIDDEN) { HiddenSongs.merge(context, it) }
        part(BackupFile.RADIO) { RadioFavoritesStore.merge(it) }
        part(BackupFile.SETTINGS) { BackupSettings.restore(context, JSONObject(it)) }
        Logbook.log("backup: restored${if (ok) "" else ", not all of it"}")
        ok
    }

    /** Starts the app again, for the restored settings. Nothing plays by itself after it. */
    fun restart(context: Context) {
        val app = context.applicationContext
        val open = app.packageManager.getLaunchIntentForPackage(app.packageName) ?: return
        app.startActivity(open.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        Runtime.getRuntime().exit(0)
    }
}
