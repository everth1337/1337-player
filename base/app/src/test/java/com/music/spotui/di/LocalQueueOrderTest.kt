package com.music.spotui.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalQueueOrderTest {
    // C is playing; Q1, Q2 were queued by the user; A, B, D are the list's next songs.
    private val order = listOf("P", "C", "Q1", "Q2", "A", "B", "D")
    private val queued = { s: String -> s.startsWith("Q") }

    @Test fun addToQueueGoesAfterTheQueuedSongsAndPlayNextFirst() {
        assertEquals(4, LocalQueueOrder.insertIndex(order, 1, next = false, isQueued = queued))
        assertEquals(2, LocalQueueOrder.insertIndex(order, 1, next = true, isQueued = queued))
        assertEquals(2, LocalQueueOrder.queuedAfter(order, 1, queued))
        // Nothing queued: "Add to queue" is the very next song, not the end of the list.
        assertEquals(2, LocalQueueOrder.insertIndex(listOf("P", "C", "A"), 1, next = false, isQueued = queued))
    }

    @Test fun aTapOnASongOfTheListKeepsTheQueuedSongsRightAfterIt() {
        val (after, at) = LocalQueueOrder.skip(order, 1, 5, queued)
        assertEquals(listOf("P", "C", "A", "B", "Q1", "Q2", "D"), after)
        assertEquals("B", after[at])
        // A tap on a queued song: it plays, nothing moves.
        assertEquals(order to 3, LocalQueueOrder.skip(order, 1, 3, queued))
    }

    @Test fun shuffleLeavesTheQueuedSongsInPlaceAndOffPutsTheListBack() {
        // The current song first, the queued ones next, every other song shuffled, the one before it too.
        val on = LocalQueueOrder.shuffled(order, 1, queued) { it.reversed() }
        assertEquals(listOf("C", "Q1", "Q2", "D", "B", "A", "P"), on)
        // Back in the list's order, the queued songs still next, a song added meanwhile at the end.
        val before = listOf("A", "P", "C", "B", "D")
        val now = listOf("P", "C", "Q1", "Q2", "D", "X", "B", "A")
        assertEquals(listOf("A", "P", "C", "Q1", "Q2", "B", "D", "X"), LocalQueueOrder.unshuffled(now, 1, before, queued))
    }

    @Test fun aListPlayedShuffledFromASongKeepsEverySongOfIt() {
        // B6: picked low in the list, the songs above it play too, after it and the queued ones.
        val list = listOf("A", "B", "C", "Q1", "D")
        val on = LocalQueueOrder.shuffledWhole(list, 2, queued) { it.reversed() }
        assertEquals(listOf("C", "Q1", "D", "B", "A"), on)
        assertEquals(list.toSet(), on.toSet())
        // Back in the list's order: the picked song at its place, the queued one next.
        assertEquals(listOf("A", "B", "C", "Q1", "D"), LocalQueueOrder.unshuffled(on, 0, list.filterNot(queued), queued))
        assertEquals(emptyList<String>(), LocalQueueOrder.shuffledWhole(emptyList<String>(), 0, queued) { it })
    }

    @Test fun aSongDraggedAmongTheQueuedOnesIsMovedUp() {
        assertEquals(listOf("P", "C", "Q1", "Q2", "Q3", "A", "B"), LocalQueueOrder.settle(listOf("P", "C", "Q1", "A", "Q2", "B", "Q3"), 1, queued))
    }

    @Test fun shuffleOnMidListShufflesTheSongsAlreadyPlayedToo() {
        val list = listOf("A", "B", "C", "D", "E")
        val on = LocalQueueOrder.shuffled(list, 3, queued) { it.sorted().reversed() }
        assertEquals(listOf("D", "E", "C", "B", "A"), on)
        assertEquals(list.toSet(), on.toSet())
        // Nothing to play: the order as it is.
        assertEquals(emptyList<String>(), LocalQueueOrder.shuffled(emptyList<String>(), 0, queued) { it })
    }

    @Test fun shuffleKeepsEveryRowOfASongListedTwice() {
        // Two rows of one song (equal, not the same): both stay, told apart by identity.
        val a1 = StringBuilder("A"); val a2 = StringBuilder("A"); val c = StringBuilder("C")
        val on = LocalQueueOrder.shuffled(listOf(a1, c, a2), 1, { false }) { it }
        assertEquals(3, on.size)
        assertTrue(on[0] === c && on.any { it === a1 } && on.any { it === a2 })
    }

    @Test fun shuffleOffDoesNotPlayAgainTheQueuedSongsAlreadyPlayed() {
        // Shuffled: Q0 was queued and played (no longer queued), then C; Q1 still queued.
        val before = listOf("A", "B", "C", "D")
        val now = listOf("B", "Q0", "C", "Q1", "D", "A")
        val queuedNow = { s: String -> s == "Q1" }
        assertEquals(listOf("Q0", "A", "B", "C", "Q1", "D"), LocalQueueOrder.unshuffled(now, 2, before, queuedNow))
    }

    @Test fun shuffleOffWhileAQueuedSongPlaysGoesOnAfterTheLastListSongPlayed() {
        // Q0 (queued, playing now, so no longer queued) after B: the list goes on with C, D.
        val before = listOf("A", "B", "C", "D")
        val now = listOf("D", "B", "Q0", "Q1", "A", "C")
        val queuedNow = { s: String -> s == "Q1" }
        assertEquals(listOf("A", "B", "Q0", "Q1", "C", "D"), LocalQueueOrder.unshuffled(now, 2, before, queuedNow))
    }

    @Test fun shuffleOffOfALongListIsQuick() {
        // Membership by identity sets: 20 000 songs back in order well within the test's time.
        val list = (0 until 20_000).map { StringBuilder("s$it") }
        val on = LocalQueueOrder.shuffled(list, 0, { false }) { it.reversed() }
        val started = System.nanoTime()
        val off = LocalQueueOrder.unshuffled(on, 0, list, { false })
        assertTrue(System.nanoTime() - started < 2_000_000_000L)
        assertEquals(list.size, off.size)
        assertTrue(off.indices.all { off[it] === list[it] })
    }
}
