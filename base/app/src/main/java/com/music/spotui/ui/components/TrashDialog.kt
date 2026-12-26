package com.music.spotui.ui.components

import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.TrashRules
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppDestructive
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Trash: 5 songs, 40 MB", null when it is empty: the row of the Downloaded page that opens [TrashDialog]. */
@Composable
internal fun trashCardTitle(): String? {
    val context = LocalContext.current
    val n = OfflineStore.trash.size
    return if (n == 0) null else stringResource(R.string.trash_card, n, Formatter.formatShortFileSize(context, OfflineStore.trashBytes()))
}

/** The songs a list sync took off the phone: put back one by one or all at once, or deleted for good. Both looks. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun TrashDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val songs by remember { derivedStateOf { OfflineStore.trash.values.sortedWith(compareByDescending<com.music.spotui.data.offline.TrashedTrack> { it.trashedAt }.thenBy { it.track.title }) } }
    var busy by remember { mutableStateOf(false) }
    var sure by remember { mutableStateOf(false) }
    val now = remember { System.currentTimeMillis() }

    fun restore(ids: List<String>) {
        if (busy) return
        busy = true
        scope.launch {
            val n = withContext(Dispatchers.IO) { OfflineCollections.restore(ids) }
            busy = false
            Toast.makeText(context, if (n > 0) context.getString(R.string.trash_restored, n) else context.getString(R.string.trash_restore_failed), Toast.LENGTH_SHORT).show()
            if (OfflineStore.trash.isEmpty()) onDismiss()
        }
    }

    LookAlertDialog(
        onDismissRequest = onDismiss,
        containerColor = tone(0xFF282828),
        title = { Text(stringResource(R.string.trash_title), color = AppText) },
        text = {
            Column {
                Text(stringResource(R.string.trash_intro, TrashRules.KEEP_DAYS), color = AppMuted, fontSize = 13.sp)
                LazyColumn(Modifier.padding(top = 10.dp).heightIn(max = 340.dp)) {
                    items(songs, key = { it.track.trackId }) { t ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            GlideImage(
                                model = OfflineStore.trashCover(t.track), contentDescription = null, contentScale = ContentScale.Crop,
                                loading = placeholder(R.drawable.placeholder), failure = placeholder(R.drawable.placeholder),
                                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)),
                            )
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(t.track.title, color = AppText, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(stringResource(R.string.trash_days_left, t.track.artist, TrashRules.daysLeft(t.trashedAt, now)),
                                    color = AppMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(enabled = !busy, onClick = { restore(listOf(t.track.trackId)) }) {
                                Text(stringResource(R.string.trash_restore), color = AppAccent, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && songs.isNotEmpty(), onClick = { restore(songs.map { it.track.trackId }) }) {
                Text(stringResource(R.string.trash_restore_all), color = AppAccent)
            }
        },
        dismissButton = {
            // The second tap deletes: nothing brings these songs back after it.
            TextButton(enabled = !busy && songs.isNotEmpty(), onClick = {
                if (!sure) { sure = true; return@TextButton }
                busy = true
                scope.launch { withContext(Dispatchers.IO) { OfflineStore.emptyTrash() }; busy = false; onDismiss() }
            }) { Text(stringResource(if (sure) R.string.trash_clear_sure else R.string.trash_clear), color = if (sure) AppDestructive else AppText) }
        },
    )
}
