package com.music.spotui.data.entity

/** Everything the album / playlist page shows, loaded by Spotify id. */
@kotlinx.serialization.Serializable
data class ContextPageModel(
    val uri: String,
    val type: String, // "album" | "playlist"
    val name: String,
    val coverUri: String,
    val description: String = "",
    val ownerName: String = "",
    val ownerAvatar: String = "",
    val ownerUri: String = "",
    val metaLine: String = "",
    val explicit: Boolean = false,
    val tracks: List<SongsModel> = emptyList(),
    val complete: Boolean = true,
    /**
     * Some of its songs could not be read ([complete] only says that no more are coming): shown as
     * it is, but never taken for the list as it is on Spotify (kept on storage, synced to downloads).
     */
    val partial: Boolean = false,
    /** A Spotify Blend: its page shows the members and the taste match. */
    val isBlend: Boolean = false,
    /** A member who is not the owner and may leave (`canCancelMembership`). */
    val canLeave: Boolean = false,
)
