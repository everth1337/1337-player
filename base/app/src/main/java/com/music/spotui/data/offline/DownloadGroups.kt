package com.music.spotui.data.offline

import com.music.spotui.data.local.LocalPlaylist

/**
 * The downloads told apart by the library they belong to: Liked Songs, each downloaded playlist and
 * album, this phone's own playlists, the podcasts, and what was downloaded on its own. A song in two
 * lists is in both groups; the file is on the phone once.
 */
internal object DownloadGroups {
    const val PODCASTS = "podcasts"
    const val SINGLES = "singles"
    private const val PHONE = "phone:"

    enum class Kind { LIKED, PLAYLIST, ALBUM, PHONE, PODCASTS, SINGLES }

    data class Group(val key: String, val kind: Kind, val name: String, val trackIds: Set<String>) {
        val count: Int get() = trackIds.size
    }

    /** Liked Songs first, then the other lists by size, podcasts and single songs last; none when there is no list. */
    fun of(tracks: Collection<OfflineTrack>, lists: Collection<OfflineCollection>, phone: Collection<LocalPlaylist>): List<Group> {
        val (episodes, songs) = tracks.partition { it.isEpisode }
        val ids = songs.mapTo(HashSet()) { it.trackId }
        val spotify = lists.map { c ->
            Group(c.uri, when (c.type) { "liked" -> Kind.LIKED; "album" -> Kind.ALBUM; else -> Kind.PLAYLIST }, c.name, c.trackIds.filterTo(LinkedHashSet()) { it in ids })
        }
        val byFile = songs.associate { it.file to it.trackId }
        val own = phone.map { p ->
            Group(PHONE + p.id, Kind.PHONE, p.name, p.items.mapNotNullTo(LinkedHashSet()) { i ->
                if (i.uri.startsWith("file:")) byFile[i.uri.substringAfterLast('/')] else null
            })
        }
        val named = (spotify + own).filter { it.count > 0 }
            .sortedWith(compareBy<Group> { it.kind != Kind.LIKED }.thenByDescending { it.count }.thenBy { it.name })
        val rest = ids - named.flatMapTo(HashSet()) { it.trackIds }
        return buildList {
            addAll(named)
            if (episodes.isNotEmpty()) add(Group(PODCASTS, Kind.PODCASTS, "", episodes.mapTo(HashSet()) { it.trackId }))
            if (rest.isNotEmpty()) add(Group(SINGLES, Kind.SINGLES, "", rest))
            // Everything in one group: nothing to tell apart.
            if (size < 2) clear()
        }
    }
}
