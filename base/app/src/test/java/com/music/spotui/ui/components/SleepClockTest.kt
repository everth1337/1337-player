package com.music.spotui.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class SleepClockTest {
    @Test fun theTimeLeftIsRoundedUpAndNeverNegative() {
        assertEquals("15:00", sleepClock(15 * 60_000L))
        assertEquals("9:05", sleepClock(9 * 60_000L + 4_200))
        assertEquals("0:01", sleepClock(1))
        assertEquals("0:00", sleepClock(-5_000))
        assertEquals("1:00:00", sleepClock(3_600_000))
    }
}
