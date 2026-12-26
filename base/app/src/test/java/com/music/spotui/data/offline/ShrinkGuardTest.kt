/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.offline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A list that loses most of its songs at once keeps its downloads until Spotify confirms it. */
class ShrinkGuardTest {
    private val hour = ShrinkGuard.CONFIRM_MS

    @Test fun everydayChangesAreFollowedAtOnce() {
        assertFalse(ShrinkGuard.holds(kept = 100, gone = 3, shrunkAt = 0, now = 10 * hour))
        assertFalse(ShrinkGuard.holds(kept = 30, gone = 20, shrunkAt = 0, now = 10 * hour))
        assertFalse(ShrinkGuard.holds(kept = 1, gone = 1, shrunkAt = 0, now = 10 * hour))
        assertFalse(ShrinkGuard.holds(kept = 500, gone = 0, shrunkAt = 0, now = 10 * hour))
    }

    @Test fun aListCutShortOrEmptiedWaits() {
        assertTrue(ShrinkGuard.holds(kept = 500, gone = 400, shrunkAt = 0, now = 10 * hour))
        assertTrue(ShrinkGuard.holds(kept = 5, gone = 5, shrunkAt = 0, now = 10 * hour))
    }

    @Test fun theSameAnswerLaterIsBelieved() {
        val seen = 10 * hour
        assertTrue(ShrinkGuard.holds(500, 400, shrunkAt = seen, now = seen + hour - 1))
        assertFalse(ShrinkGuard.holds(500, 400, shrunkAt = seen, now = seen + hour))
        // The phone's clock was set back: counted from now again.
        assertTrue(ShrinkGuard.holds(500, 400, shrunkAt = seen, now = seen - hour))
    }
}
