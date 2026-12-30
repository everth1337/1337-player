package com.music.spotui.data.local

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The phone's playlists survive a damaged file and a write cut short. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class LocalPlaylistsFileTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var file: File
    private fun field(name: String) = LocalPlaylists::class.java.getDeclaredField(name).apply { isAccessible = true }

    /** As after a start of the app: nothing read yet. */
    private fun restart() {
        LocalPlaylists.playlists.clear(); LocalPlaylists.additions.clear()
        field("file").set(LocalPlaylists, file); field("loaded").setBoolean(LocalPlaylists, false)
    }

    @Before fun up() { file = File(folder.root, "local_playlists.json"); restart() }
    @After fun down() { restart() }

    @Test fun `a list that cannot be read is put aside, not written over`() {
        file.writeText("{ damaged")
        LocalPlaylists.create("New")
        assertEquals("{ damaged", File(file.path + ".bad").readText())
        restart(); LocalPlaylists.export()
        assertEquals(listOf("New"), LocalPlaylists.list().map { it.name })
    }

    @Test fun `the list before a write cut short comes back`() {
        LocalPlaylists.create("Kept")
        assertTrue(file.renameTo(File(file.path + ".old")))
        assertFalse(file.exists())
        restart(); LocalPlaylists.export()
        assertEquals(listOf("Kept"), LocalPlaylists.list().map { it.name })
    }
}
