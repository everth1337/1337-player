package com.music.spotui.ui.immersive.pages

import com.music.spotui.ui.navigation.popBackStackSafely

import com.music.spotui.ui.components.TrackSectionSaver
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.engine.R
import com.music.spotui.data.local.ArtistGenres
import com.music.spotui.ui.components.SectionTrack
import com.music.spotui.ui.components.TrackSection
import com.music.spotui.ui.components.TrackSections
import com.music.spotui.ui.components.matches
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineDownloader
import com.music.spotui.data.offline.OfflineStatus
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.Haptics
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.DownloadBadge
import com.music.spotui.ui.components.DownloadGroupChips
import com.music.spotui.ui.components.downloadGroups
import com.music.spotui.ui.components.FastScrollbar
import com.music.spotui.ui.immersive.sheets.ImmersiveSongOptionsSheet
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.components.ImmersiveListRow
import com.music.spotui.ui.immersive.components.ImmersivePlayShuffleButtons
import com.music.spotui.ui.immersive.components.ImmersiveSongRow
import com.music.spotui.ui.immersive.components.ImmersiveRowDividerInset
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.immersive.screens.ImmersiveRowDivider
import com.music.spotui.ui.immersive.shell.ImmersiveLargeTitle
import com.music.spotui.ui.immersive.shell.ImmersiveTopBar
import com.music.spotui.ui.immersive.shell.immersiveHazeSource
import com.music.spotui.ui.immersive.shell.immersiveTopContentPadding
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.screens.DownloadSortButton
import com.music.spotui.ui.screens.TrackOrder

/**
 * "Downloaded" of the Immersive look, replacing the Classic `DownloadsScreen`: a large title with
 * the count and size, Play / Shuffle pills, the notice cards (SpotiFLAC verification, stop all),
 * the songs still on their way and the downloaded songs, played from the phone by [LocalPlayer].
 * A downloaded row swipes away to un-download it; its menu is the song sheet.
 */
@Composable
fun ImmersiveDownloadsScreen(navController: NavController) {
    val context = LocalContext.current
    val title = stringResource(R.string.collection_downloaded)
    var order by remember { mutableStateOf(TrackOrder.load(context, TrackOrder.DOWNLOADS)) }
    var section by rememberSaveable(stateSaver = TrackSectionSaver) { mutableStateOf<TrackSection?>(null) }
    val tags by ArtistGenres.tags.collectAsState()
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var showQueue by rememberSaveable { mutableStateOf(false) }
    var restart by rememberSaveable { mutableStateOf(false) }
    val tracks by remember {
        derivedStateOf { order.downloads(OfflineStore.tracks.values.sortedBy { it.trackId }) }
    }
    val groups by remember { derivedStateOf { downloadGroups() } }
    // A list no longer downloaded: back to every song.
    val inGroup by remember {
        derivedStateOf { groups.firstOrNull { it.key == group }?.let { g -> tracks.filter { it.trackId in g.trackIds } } ?: tracks }
    }
    val inSection by remember {
        derivedStateOf {
            section?.let { picked -> inGroup.filter { picked.matches(it.artist, it.album, tags) } } ?: inGroup
        }
    }
    val waiting by remember {
        derivedStateOf { OfflineDownloader.requests.values.filter { !OfflineStore.isDownloaded(it.trackId) } }
    }
    // Only queued or running songs can be stopped; a failed one has nothing left to cancel.
    val stoppable = waiting.count {
        val s = OfflineStore.status[it.trackId]
        s == OfflineStatus.Queued || s is OfflineStatus.Downloading
    }
    val failedCount = waiting.count { OfflineStore.status[it.trackId] == OfflineStatus.Failed }
    val np by SongPlayer.nowPlaying
    val playingHere = LocalPlayer.active.value && LocalPlayer.contextUri == TrackOrder.DOWNLOADS && !restart
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    // Reported: the search of the Immersive look found songs in the whole catalogue, not here.
    // The page's own find field, as Local Files has.
    var find by rememberSaveable { mutableStateOf("") }
    val shown by remember {
        derivedStateOf {
            if (find.isBlank()) inSection else inSection.filter { com.music.spotui.ui.components.matchesFind(find, it.title, it.artist, it.album) }
        }
    }
    val shownWaiting by remember {
        derivedStateOf {
            if (find.isBlank()) waiting else waiting.filter { com.music.spotui.ui.components.matchesFind(find, it.title, it.artist, it.album) }
        }
    }
    menuSong?.let { sel ->
        ImmersiveSongOptionsSheet(song = sel, navController = navController, context = context, onDismiss = { menuSong = null })
    }
    fun play(index: Int, shuffle: Boolean = false) {
        if (index !in shown.indices) return
        restart = false
        LocalPlayer.play(shown.map(OfflineStore::toLocalTrack), index, shuffle = shuffle,
            context = title, contextUri = TrackOrder.DOWNLOADS, includeSpotifyQueue = false)
    }

    val listState = rememberLazyListState()
    val trashTitle = com.music.spotui.ui.components.trashCardTitle()
    var showTrash by rememberSaveable { mutableStateOf(false) }
    if (showTrash) com.music.spotui.ui.components.TrashDialog(onDismiss = { showTrash = false })
    ImmersivePageFrame {
        if (tracks.isEmpty() && waiting.isEmpty()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
            ) {
                Image(
                    painterResource(R.drawable.downloads_cover), null,
                    modifier = Modifier.size(120.dp).clip(Immersive.CoverMedium),
                )
                Text(
                    stringResource(R.string.downloads_empty_title),
                    style = Immersive.Title, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 24.dp),
                )
                Text(
                    stringResource(R.string.downloads_empty_subtitle),
                    style = Immersive.Subhead, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (trashTitle != null) {
                    Spacer(Modifier.size(20.dp))
                    NoticeCard(title = trashTitle, detail = stringResource(R.string.trash_card_detail), onClick = { showTrash = true })
                }
            }
        } else {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = immersiveTopContentPadding(), bottom = Immersive.BottomChrome),
                modifier = Modifier.fillMaxSize().immersiveHazeSource(),
            ) {
                item(key = "downloads:title") {
                    val n = tracks.size
                    val size = Formatter.formatShortFileSize(context, OfflineStore.totalBytes())
                    ImmersiveLargeTitle(
                        title = title,
                        subtitle = pluralStringResource(R.plurals.local_files_count, n, n) + " · " +
                            stringResource(R.string.downloads_size, size),
                    )
                    Text(
                        stringResource(R.string.downloads_source),
                        style = Immersive.Caption,
                        modifier = Modifier.padding(horizontal = Immersive.Gutter).padding(bottom = 14.dp),
                    )
                }
                if (shown.isNotEmpty()) item(key = "downloads:buttons") {
                    ImmersivePlayShuffleButtons(
                        onPlay = {
                            when {
                                playingHere && SongPlayer.isPlaying() -> SongPlayer.pause()
                                playingHere -> SongPlayer.play()
                                else -> play(0)
                            }
                        },
                        onShuffle = { play(shown.indices.random(), shuffle = true) },
                        modifier = Modifier.padding(bottom = 14.dp),
                    )
                }
                if (tracks.isNotEmpty() || waiting.isNotEmpty()) item(key = "downloads:find") {
                    com.music.spotui.ui.immersive.components.ImmersiveSearchField(
                        query = find, onQueryChange = { find = it; restart = true }, onSubmit = {},
                        placeholder = stringResource(R.string.immersive_detail_find),
                        modifier = Modifier.padding(horizontal = Immersive.Gutter, vertical = 6.dp),
                    )
                }
                if (groups.isNotEmpty()) item(key = "downloads:groups") {
                    DownloadGroupChips(groups, group, onSelect = { group = it; section = null; restart = true })
                }
                if (tracks.isNotEmpty()) item(key = "downloads:sort") {
                    DownloadSortButton(order, onChange = {
                        order = it
                        restart = true
                        TrackOrder.save(context, TrackOrder.DOWNLOADS, it)
                    }, modifier = Modifier.padding(horizontal = Immersive.Gutter))
                }
                if (tracks.isNotEmpty()) item(key = "downloads:sections") {
                    val choices = remember(inGroup) { inGroup.map { SectionTrack(it.artist, it.album, !it.isEpisode) } }
                    TrackSections(choices, tags, section, onSelect = { section = it; restart = true })
                    if (section != null && inSection.isEmpty()) {
                        Text(stringResource(R.string.track_sections_empty), modifier = Modifier.padding(horizontal = Immersive.Gutter))
                    }
                }
                if (shownWaiting.isNotEmpty()) item(key = "downloads:queue") {
                    NoticeCard(
                        // Failed or unavailable songs stay in the list: counted apart, the number matches the notification's.
                        title = shownWaiting.count {
                            val s = OfflineStore.status[it.trackId]
                            s == OfflineStatus.Queued || s is OfflineStatus.Downloading
                        }.let { queued ->
                            val notDone = shownWaiting.size - queued
                            if (notDone > 0) stringResource(R.string.player_download_queue_title_failed, queued, notDone)
                            else stringResource(R.string.player_download_queue_title, shownWaiting.size)
                        },
                        detail = null,
                        onClick = { showQueue = !showQueue },
                    )
                }
                if (tracks.isEmpty() && !com.music.spotui.extensions.Extensions.hasDownloadSource()) item(key = "source") {
                    NoticeCard(
                        title = stringResource(R.string.downloads_need_source),
                        detail = null,
                        onClick = { navController.navigate(Routes.Extensions.route) },
                    )
                }
                // One tap empties the queue; the songs already downloaded stay untouched.
                if (showQueue && stoppable > 0) item(key = "stop_all") {
                    NoticeCard(
                        title = stringResource(R.string.downloads_stop_all_title),
                        detail = stringResource(R.string.downloads_stop_all_detail),
                        icon = true,
                        onClick = { Haptics.click(); OfflineDownloader.stopAll() },
                    )
                }
                // Every failed song back into the queue at once, instead of a tap on each.
                if (showQueue && failedCount > 0) item(key = "retry_failed") {
                    NoticeCard(
                        title = stringResource(R.string.downloads_retry_failed_title, failedCount),
                        detail = stringResource(R.string.downloads_retry_failed_detail),
                        onClick = { Haptics.click(); OfflineDownloader.retryFailed() },
                    )
                }
                // Songs still on their way (or that could not be downloaded).
                if (showQueue) items(shownWaiting, key = { "w:" + it.trackId }) { r ->
                    val status = OfflineStore.status[r.trackId]
                    val line = when (status) {
                        OfflineStatus.Queued -> stringResource(R.string.player_download_queued)
                        OfflineStatus.Unavailable -> stringResource(R.string.download_unavailable)
                        OfflineStatus.Failed ->
                            (OfflineStore.notAnswering[r.trackId]?.let { stringResource(R.string.download_source_not_answering, it) }
                                ?: stringResource(R.string.download_badge_error_content_description)) + " · " + stringResource(R.string.download_retry)
                        else -> stringResource(R.string.download_notification_downloading)
                    }
                    ImmersiveListRow(
                        title = r.title,
                        subtitle = line,
                        imageUrl = r.coverUrl,
                        round = false,
                        onClick = { if (status == OfflineStatus.Failed) OfflineDownloader.retry(r.trackId) },
                        modifier = Modifier.animateItem(),
                        trailing = {
                            DownloadBadge(status, size = 20.dp)
                            Spacer(Modifier.width(12.dp))
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.download_cancel),
                                tint = Immersive.TextSecondary,
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .immersiveClickable(onClick = { Haptics.click(); OfflineDownloader.cancel(r.trackId) }, pressedScale = 0.9f)
                                    .padding(6.dp),
                            )
                        },
                    )
                }
                if (trashTitle != null && find.isBlank()) item(key = "downloads:trash") {
                    NoticeCard(title = trashTitle, detail = stringResource(R.string.trash_card_detail), onClick = { showTrash = true })
                }
                if (shown.isEmpty() && shownWaiting.isEmpty() && find.isNotBlank()) item(key = "downloads:find-empty") {
                    com.music.spotui.ui.immersive.components.ImmersiveMessageState(stringResource(R.string.assisted_curation_search_empty_view_no_result_title, find.trim()))
                }
                itemsIndexed(shown, key = { _, t -> t.trackId }) { i, t ->
                    val current = LocalPlayer.active.value && np.uri == "local:${OfflineStore.localIdOf(t.trackId)}"
                    val song = OfflineStore.toSong(t)
                    Column(Modifier.animateItem()) {
                        ImmersiveSwipeToRemove(t.trackId, stringResource(R.string.context_menu_undownload), onRemove = {
                            val gone = OfflineCollections.removeSong(t.trackId)
                            Toast.makeText(
                                context,
                                if (gone) context.getString(R.string.toast_undownload) else OfflineCollections.keptMessage(context, t.trackId),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }) {
                            ImmersiveSongRow(
                                song = song,
                                playing = current && SongPlayer.isPlaying(),
                                current = current,
                                onClick = { play(i) },
                                onMore = { menuSong = song },
                            )
                        }
                        if (i < shown.lastIndex) ImmersiveRowDivider(ImmersiveRowDividerInset)
                    }
                }
            }
            FastScrollbar(listState, Modifier.align(Alignment.CenterEnd))
        }
        ImmersiveTopBar(title = title, listState = listState, onBack = { navController.popBackStackSafely() })
    }
}

/** A rounded notice under the buttons: a title, an optional detail line and, with [icon], a cross. */
@Composable
private fun NoticeCard(title: String, detail: String?, onClick: () -> Unit, icon: Boolean = false) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(horizontal = Immersive.Gutter, vertical = 6.dp)
            .fillMaxWidth()
            .immersiveClickable(onClick = onClick, pressedScale = 0.98f)
            .clip(Immersive.Card)
            .background(Immersive.Raised)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Immersive.Body.copy(fontSize = 14.sp, lineHeight = 19.sp))
            if (detail != null) Text(detail, style = Immersive.Caption)
        }
        if (icon) {
            Spacer(Modifier.width(12.dp))
            Icon(Icons.Rounded.Close, contentDescription = title, tint = Immersive.TextSecondary, modifier = Modifier.size(20.dp))
        }
    }
}
