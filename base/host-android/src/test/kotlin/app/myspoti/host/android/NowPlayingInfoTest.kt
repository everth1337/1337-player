package app.myspoti.host.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingInfoTest {
    private fun info(id: String = "spotify:track:x", playing: Boolean = false, buffering: Boolean = false) =
        NowPlayingInfo(id, "t", "a", "al", null, 200_000L, 0L, playing, buffering)

    @Test fun playingOrLoadingMakesSound() {
        assertTrue(info(playing = true).makesSound)
        assertTrue(info(buffering = true).makesSound)
    }

    /** An ad break is shown paused, but the service keeps the foreground and the locks through it. */
    @Test fun adBreakMakesSoundThoughShownPaused() {
        assertTrue(info(id = NowPlayingInfo.AD_ID).makesSound)
    }

    @Test fun pausedSongMakesNoSound() {
        assertFalse(info().makesSound)
    }

    @Test fun aPositionMovingAsExtrapolatedIsNotRepublished() {
        val shown = info(playing = true).copy(positionMs = 10_000L)
        // 5 s later at 5 s further: what the system shows already.
        assertFalse(shown.needsRepublish(shown.copy(positionMs = 15_000L), 5_000L, 1_500L))
        // At 1.5x the system moves on faster: 7.5 s further after 5 s.
        val fast = shown.copy(speed = 1.5f)
        assertFalse(fast.needsRepublish(fast.copy(positionMs = 17_500L), 5_000L, 1_500L))
    }

    @Test fun aStallOrASeekIsRepublished() {
        val shown = info(playing = true).copy(positionMs = 10_000L)
        // Stuck at 10 s for 5 s (a stall reported as playing), or sought back: off by more than 1.5 s.
        assertTrue(shown.needsRepublish(shown.copy(positionMs = 10_000L), 5_000L, 1_500L))
        assertTrue(shown.needsRepublish(shown.copy(positionMs = 2_000L), 100L, 1_500L))
        // Paused: the position stays, the same position is not news.
        val paused = info().copy(positionMs = 10_000L)
        assertFalse(paused.needsRepublish(paused, 60_000L, 1_500L))
        // Any other change goes through at once.
        assertTrue(shown.needsRepublish(shown.copy(positionMs = 10_100L, buffering = true), 100L, 1_500L))
        assertTrue(shown.needsRepublish(shown.copy(speed = 2f), 0L, 1_500L))
    }
}
