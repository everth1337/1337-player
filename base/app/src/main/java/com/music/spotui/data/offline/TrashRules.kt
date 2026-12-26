package com.music.spotui.data.offline

/** A downloaded song the app took off by itself, kept a while to be put back (see [OfflineStore.trash]). */
data class TrashedTrack(val track: OfflineTrack, val trashedAt: Long)

/**
 * How long the songs a list sync took off the phone stay in the trash. Only the space nobody needs is
 * used: the oldest go first when the trash is too big or the phone runs low, and a full storage
 * empties it (OfflineDownloader.pauseForStorage). Pure, tested off-device.
 */
internal object TrashRules {
    const val KEEP_DAYS = 7
    const val KEEP_MS = KEEP_DAYS * 24 * 3_600_000L
    const val MAX_BYTES = 2L shl 30
    /** With less free space than this, the trash gives room back. */
    const val LOW_SPACE = 500L shl 20

    /**
     * The ids to delete for good now. [free] is the storage's free space, 0 or less when it is not
     * known. A song put there "in the future" (the clock was moved back) counts as new.
     */
    fun expired(items: Collection<TrashedTrack>, free: Long, now: Long): Set<String> {
        val gone = LinkedHashSet<String>()
        val newestFirst = items.sortedByDescending { it.trashedAt }
        var kept = 0L
        for (t in newestFirst) {
            val bytes = t.track.bytes.coerceAtLeast(0L)
            if (now - t.trashedAt > KEEP_MS || kept + bytes > MAX_BYTES) gone += t.track.trackId else kept += bytes
        }
        if (free in 1 until LOW_SPACE) {
            var room = free + items.filter { it.track.trackId in gone }.sumOf { it.track.bytes.coerceAtLeast(0L) }
            for (t in newestFirst.asReversed()) {
                if (room >= LOW_SPACE) break
                if (gone.add(t.track.trackId)) room += t.track.bytes.coerceAtLeast(0L)
            }
        }
        return gone
    }

    /** Whole days left before [trashedAt]'s song is deleted, 1 on its last day. */
    fun daysLeft(trashedAt: Long, now: Long): Int {
        val left = (KEEP_MS - (now - trashedAt)).coerceIn(0L, KEEP_MS)
        return ((left + 24 * 3_600_000L - 1) / (24 * 3_600_000L)).toInt().coerceAtLeast(1)
    }
}
