package com.music.spotui.ui.components

import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.myspoti.engine.R
import com.music.spotui.data.local.LocalPlaylists
import com.music.spotui.data.offline.DownloadGroups
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.ui.navigation.isImmersive
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone

/** The groups of what is downloaded now (snapshot state: read in a derivedStateOf). */
internal fun downloadGroups(): List<DownloadGroups.Group> =
    DownloadGroups.of(OfflineStore.tracks.values, OfflineCollections.collections.values, LocalPlaylists.playlists.values)

/** A filter pill of the screens shared by both looks. */
@Composable
internal fun LookChip(label: String, selected: Boolean, onClick: () -> Unit) {
    if (isImmersive()) com.music.spotui.ui.immersive.screens.ImmersiveChip(label, selected = selected, onClick = onClick)
    else FilterChip(selected = selected, onClick = onClick,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 240.dp)) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AppAccent, selectedLabelColor = Color.Black,
            labelColor = AppText, containerColor = tone(0xFF2A2A2A)))
}

/** The downloads by library: every song, Liked Songs, each playlist and album, podcasts, single songs. */
@Composable
internal fun DownloadGroupChips(groups: List<DownloadGroups.Group>, selected: String?, onSelect: (String?) -> Unit, modifier: Modifier = Modifier) {
    val immersive = isImmersive()
    val picked = groups.firstOrNull { it.key == selected }?.key
    @Composable fun chip(label: String, key: String?) = LookChip(label, selected = key == picked) { onSelect(key) }
    LazyRow(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = if (immersive) com.music.spotui.ui.immersive.Immersive.Gutter else 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "all") { chip(stringResource(R.string.download_group_all), null) }
        items(groups, key = { it.key }) { g ->
            val name = when (g.kind) {
                DownloadGroups.Kind.PODCASTS -> stringResource(R.string.download_group_podcasts)
                DownloadGroups.Kind.SINGLES -> stringResource(R.string.download_group_singles)
                DownloadGroups.Kind.LIKED -> g.name.ifBlank { stringResource(R.string.downloads_kind_liked) }
                DownloadGroups.Kind.ALBUM -> g.name.ifBlank { stringResource(R.string.downloads_kind_album) }
                else -> g.name.ifBlank { stringResource(R.string.downloads_kind_playlist) }
            }
            chip(stringResource(R.string.download_group_count, name, g.count), g.key)
        }
    }
}
