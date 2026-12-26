package com.music.spotui.di

import com.music.spotui.di.PageSleepRules.Look
import com.music.spotui.di.PageSleepRules.sleeps
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PageSleepTest {
    private val long = 60 * 60_000L

    @Test fun `never on screen, never while something needs it`() {
        assertNull(sleeps(Look(visible = true, use = null, idleMs = long, paused = false, pressure = true)))
        assertNull(sleeps(Look(visible = false, use = "Spotify plays", idleMs = long, paused = false, pressure = true)))
    }

    @Test fun `a paused song keeps it longer than nothing at all`() {
        val at = 5 * 60_000L
        assertNotNull(sleeps(Look(false, null, at, paused = false)))
        assertNull(sleeps(Look(false, null, at, paused = true)))
        assertNotNull(sleeps(Look(false, null, PageSleepRules.PAUSED_MS, paused = true)))
    }

    @Test fun `short of memory it goes sooner, but not in the first seconds`() {
        assertNull(sleeps(Look(false, null, 10_000L, paused = true, pressure = true)))
        assertNotNull(sleeps(Look(false, null, PageSleepRules.PRESSURE_MS, paused = true, pressure = true)))
    }

    @Test fun `an app just let run again waits for the next look`() {
        assertNull(sleeps(Look(false, null, long, paused = false, frozen = true)))
    }
}
