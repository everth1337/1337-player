package com.music.spotui.data.backup

import android.content.Context
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalItem
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.local.LocalTrack
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class BackupTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private fun file(parts: Map<String, String>) = ByteArrayOutputStream().also { BackupFile.write(it, BackupFile.Content(5L, "2.6.0", parts)) }.toByteArray()
    private fun zip(vararg entries: Pair<String, String>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
    }.toByteArray()
    private fun read(b: ByteArray) = BackupFile.read(ByteArrayInputStream(b))

    @Test fun theFileComesBackAsItWas() {
        val parts = mapOf(BackupFile.HISTORY to "строка\nещё", BackupFile.SETTINGS to "{}")
        val c = read(file(parts))
        assertEquals(parts, c.parts); assertEquals(5L, c.createdAt); assertEquals("2.6.0", c.appVersion)
    }

    @Test fun otherFilesAreRefused() {
        val good = file(mapOf(BackupFile.HISTORY to "x".repeat(100_000), BackupFile.SETTINGS to "{}"))
        val bad = BackupFile.NotABackup::class.java
        assertThrows(bad) { read("not a zip".toByteArray()) }
        assertThrows(bad) { read(ByteArray(0)) }
        assertThrows(bad) { read(zip("a.txt" to "x")) }
        assertThrows(bad) { read(zip("manifest.json" to """{"app":"other","version":1}""")) }
        assertThrows(bad) { read(good.copyOf(good.size / 2)) }
        assertThrows(bad) { read(zip("manifest.json" to """{"app":"1337-player","version":1,"parts":["history.jsonl"]}""")) }
        assertThrows(BackupFile.TooNew::class.java) { read(zip("manifest.json" to """{"app":"1337-player","version":2}""")) }
    }

    @Test fun aStrangeEntryIsLeftOut() {
        val c = read(zip("manifest.json" to """{"app":"1337-player","version":1}""", "../../evil" to "x", "settings.json" to "{}"))
        assertEquals(setOf("settings.json"), c.parts.keys)
    }

    @Test fun onlySettingsAreSavedNeverTheSignIn() {
        prefs("settings_prefs").edit().putBoolean("hide_dj", true).putInt("crossfade_seconds", 4).putString("secret", "s").commit()
        prefs("myspoti_prefs").edit().putBoolean("LoggedIn", true).putBoolean("automix_on", true).putString("token", "t").commit()
        prefs("equalizer_prefs").edit().putFloat("gain3", -2.5f).commit()
        prefs("lan_connect_code").edit().putString("code", "1234").commit()
        prefs("track_sort").edit().putString("spotify:playlist:x", "TITLE:reversed").commit()
        prefs("local_folders").edit().putStringSet("excluded", setOf("A/", "B/")).commit()
        val text = BackupSettings.export(context).toString()
        listOf("LoggedIn", "secret", "token", "1234", "lan_connect_code").forEach { assertFalse(it, text.contains(it)) }

        listOf("settings_prefs", "myspoti_prefs", "equalizer_prefs", "track_sort", "local_folders").forEach { prefs(it).edit().clear().commit() }
        assertEquals(6, BackupSettings.restore(context, JSONObject(text)))
        assertTrue(prefs("settings_prefs").getBoolean("hide_dj", false))
        assertEquals(4, prefs("settings_prefs").getInt("crossfade_seconds", 0))
        assertEquals(-2.5f, prefs("equalizer_prefs").getFloat("gain3", 0f))
        assertEquals("TITLE:reversed", prefs("track_sort").getString("spotify:playlist:x", null))
        assertEquals(setOf("A/", "B/"), prefs("local_folders").getStringSet("excluded", null))
    }

    @Test fun aValueOfAnotherTypeOrAnUnknownKeyIsNotWritten() {
        val o = JSONObject("""{"settings_prefs":{"hide_dj":"yes","crossfade_seconds":true,"evil":1},"myspoti_prefs":{"LoggedIn":true},
            |"spotify":{"x":"y"},"track_sort":{"spotify:playlist:x":"<script>"},"equalizer_prefs":{"speed":1}}""".trimMargin())
        assertEquals(mapOf("equalizer_prefs" to mapOf("speed" to 1f)), BackupSettings.accepted(o))
    }

    @Test fun historyIsMergedWithoutRepeats() {
        val f = File.createTempFile("history", ".jsonl")
        fun listen(at: Long) = ListenHistory.Listen(at, "k", "Title", "Artist", "Album", "", 60_000, ListenHistory.Source.SPOTIFY)
        ListenHistory.open(f)
        ListenHistory.record(listen(20)); ListenHistory.record(listen(40))
        assertEquals(2, ListenHistory.merge(listOf(listen(10), listen(20), listen(30), listen(30))))
        assertEquals(listOf(10L, 20L, 30L, 40L), ListenHistory.all().map { it.atMs })
        ListenHistory.open(f)
        assertEquals(listOf(10L, 20L, 30L, 40L), ListenHistory.all().map { it.atMs })
        assertEquals(0, ListenHistory.merge(listOf(listen(10))))
        f.delete()
    }

    private fun item(key: String, uri: String, title: String) = LocalItem(key, uri, title, "Artist", "", 200_000, "$uri/art")
    private fun phone(uri: String, title: String) =
        LocalTrack(1, android.net.Uri.parse(uri), title, "Artist", "", 200_500, android.net.Uri.parse("$uri/art"))

    @Test fun phoneSongsAreFoundAgainOnAnotherPhone() {
        val items = listOf(item("1", "content://m/1", "Same"), item("2", "content://m/2", "Moved"), item("3", "content://m/3", "Gone"), item("4", "content://m/9", "Taken"))
        val files = listOf(phone("content://m/1", "Same"), phone("content://m/7", "moved"), phone("content://m/9", "Another song"))
        val back = LocalPlaylists.rematch(items, files)
        assertEquals(listOf("1" to "content://m/1", "2" to "content://m/7", "3" to "content://m/3"), back.map { it.key to it.uri })
        assertEquals(items, LocalPlaylists.rematch(items, emptyList()))
    }

    @Test fun playlistsAreAddedNeverDeleted() {
        LocalPlaylists.playlists.clear(); LocalPlaylists.additions.clear()
        val mine = LocalPlaylists.create("Mine")
        val saved = LocalPlaylists.export()
        LocalPlaylists.playlists.clear()
        val later = LocalPlaylists.create("Later")
        LocalPlaylists.merge(saved, emptyList())
        assertEquals(setOf(mine.id, later.id), LocalPlaylists.playlists.keys.toSet())
        assertThrows(IllegalArgumentException::class.java) { LocalPlaylists.merge("""{"version":9}""", emptyList()) }
    }
}
