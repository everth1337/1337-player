package com.music.spotui.data.offline

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** Songs a list sync takes off the phone: no step of the way may lose one, a killed process included. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class OfflineTrashTest {
    private lateinit var root: File
    private fun entry(id: String) = JSONObject().put("id", id).put("title", id).put("file", "$id.m4a").put("cover", "$id.jpg").put("bytes", 1)
    private fun f(path: String) = File(root, path)
    private fun ids() = OfflineStore.tracks.keys.toSet()
    private fun trash() = OfflineStore.trash.keys.toSet()

    @Before fun up() {
        root = Files.createTempDirectory("offline").toFile()
        listOf("audio", "covers", "lyrics").forEach { f(it).mkdirs() }
        listOf("a", "b", "c").forEach { f("audio/$it.m4a").writeText(it); f("covers/$it.jpg").writeText(it); f("lyrics/$it.json").writeText("{}") }
        f("index.json").writeText(JSONArray().put(entry("a")).put(entry("b")).put(entry("c")).toString())
        OfflineStore.load(root)
    }

    @After fun down() { root.deleteRecursively() }

    @Test fun trashedAndPutBackWithItsFiles() {
        OfflineStore.trashMany(listOf("a", "b", "unknown"))
        assertEquals(setOf("c"), ids()); assertEquals(setOf("a", "b"), trash())
        assertFalse(f("audio/a.m4a").exists()); assertEquals("a", f("trash/audio/a.m4a").readText())
        // The same after the app starts again.
        OfflineStore.load(root)
        assertEquals(setOf("c"), ids()); assertEquals(setOf("a", "b"), trash())
        assertEquals(setOf("a"), OfflineStore.restore(listOf("a")))
        OfflineStore.load(root)
        assertEquals(setOf("a", "c"), ids()); assertEquals(setOf("b"), trash())
        assertEquals("a", f("audio/a.m4a").readText()); assertTrue(f("covers/a.jpg").exists()); assertTrue(f("lyrics/a.json").exists())
        assertEquals("a", OfflineStore.byLocalId(OfflineStore.localIdOf("a"))?.trackId)
    }

    @Test fun killedAfterTheListWasSaved() {
        // The trash lists the song, its files never moved.
        f("trash").mkdirs()
        f("trash/index.json").writeText(JSONArray().put(entry("a").put("trashed", System.currentTimeMillis())).toString())
        OfflineStore.load(root)
        assertEquals(setOf("a", "b", "c"), ids()); assertEquals(emptySet<String>(), trash())
        assertTrue(f("audio/a.m4a").exists())
    }

    @Test fun killedBeforeTheIndexWasSaved() {
        val index = f("index.json").readText()
        OfflineStore.trashMany(listOf("a"))
        f("index.json").writeText(index)
        OfflineStore.load(root)
        assertEquals(setOf("b", "c"), ids()); assertEquals(setOf("a"), trash())
        assertEquals(setOf("a"), OfflineStore.restore(listOf("a")))
    }

    @Test fun killedWhilePuttingBack() {
        OfflineStore.trashMany(listOf("a", "b"))
        val list = f("trash/index.json").readText()
        OfflineStore.restore(listOf("a"))
        // The files are back, the trash's list still names them.
        f("trash/index.json").writeText(list)
        OfflineStore.load(root)
        assertEquals(setOf("a", "c"), ids()); assertEquals(setOf("b"), trash())
    }

    @Test fun aListThatCannotBeSavedKeepsTheSongs() {
        f("trash/index.json.tmp").mkdirs()
        OfflineStore.trashMany(listOf("a"))
        assertEquals(setOf("a", "b", "c"), ids()); assertEquals(emptySet<String>(), trash())
        assertTrue(f("audio/a.m4a").exists())
    }

    @Test fun aDamagedListDeletesNoFile() {
        OfflineStore.trashMany(listOf("a"))
        f("trash/index.json").writeText("{oops")
        OfflineStore.load(root)
        assertTrue(f("trash/audio/a.m4a").exists())
        assertEquals(setOf("b", "c"), ids())
    }

    @Test fun oldSongsAreDeletedAtTheNextStart() {
        OfflineStore.trashMany(listOf("a"), now = System.currentTimeMillis() - 8 * 24 * 3_600_000L)
        assertEquals(emptySet<String>(), trash())
        assertFalse(f("trash/audio/a.m4a").exists())
    }

    @Test fun downloadedAnewLeavesTheTrash() {
        OfflineStore.trashMany(listOf("a"))
        f("audio/a.m4a").writeText("new")
        OfflineStore.add(OfflineTrack.fromJson(entry("a")))
        assertEquals(emptySet<String>(), trash())
        assertFalse(f("trash/audio/a.m4a").exists()); assertEquals("new", f("audio/a.m4a").readText())
    }

    @Test fun removedByTheUserIsNotKept() {
        OfflineStore.removeMany(listOf("a"))
        assertEquals(emptySet<String>(), trash())
        OfflineStore.trashMany(listOf("b"))
        OfflineStore.removeAll()
        assertEquals(emptySet<String>(), trash()); assertFalse(f("trash/audio/b.m4a").exists())
    }

    @Test fun emptied() {
        OfflineStore.trashMany(listOf("a", "b"))
        assertEquals(2, OfflineStore.emptyTrash())
        assertEquals(0, f("trash/audio").list()!!.size)
        assertEquals(0, OfflineStore.emptyTrash())
    }
}
