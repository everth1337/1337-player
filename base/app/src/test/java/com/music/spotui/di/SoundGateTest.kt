package com.music.spotui.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundGateTest {
    private val gate = SoundGateRules { 0L }

    @Test fun `nothing starts by itself after a launch`() {
        assertFalse(gate.allows("the page is ready"))
        gate.asked("user")
        assertTrue(gate.allows("the page is ready"))
    }

    @Test fun `a pause refuses every automatic start until the next play`() {
        gate.asked("user"); gate.stopped("user")
        assertFalse(gate.allows("the extension answered"))
        assertFalse(gate.released("phone call"))
        gate.asked("media session")
        assertTrue(gate.allows("the extension answered"))
    }

    @Test fun `music held by a call comes back, once`() {
        gate.asked("user"); gate.held("phone call")
        assertFalse(gate.open)
        assertFalse("something else must not start it during the call", gate.allows("the page is ready"))
        assertTrue(gate.released("phone call"))
        assertTrue(gate.open)
    }

    @Test fun `headphones unplugged during a call keep the music off after it`() {
        gate.asked("user"); gate.held("phone call"); gate.stopped("headphones unplugged")
        assertFalse(gate.released("phone call"))
        assertFalse(gate.open)
    }

    @Test fun `only what held the music gives it back`() {
        gate.asked("user"); gate.held("phone call")
        assertFalse(gate.released("something else"))
        assertFalse(gate.open)
    }

    @Test fun `a call with no music wanted holds nothing`() {
        gate.held("phone call")
        assertFalse(gate.released("phone call"))
    }

    @Test fun `the journal keeps the last decisions with their reasons`() {
        repeat(100) { gate.allows("try $it") }
        assertEquals(SoundGateRules.KEPT, gate.history.size)
        assertEquals("try 99", gate.history.last().by)
        assertFalse(gate.history.last().allowed)
    }
}
