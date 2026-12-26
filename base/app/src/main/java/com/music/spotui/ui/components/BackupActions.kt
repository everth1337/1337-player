package com.music.spotui.ui.components

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.myspoti.engine.R
import app.myspoti.host.android.Logbook
import com.music.spotui.data.backup.AppBackup
import com.music.spotui.data.backup.BackupFile
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.launch

/** The two backup rows' actions; both looks draw their own rows. */
internal class BackupActions(val busy: Boolean, val save: () -> Unit, val restore: () -> Unit)

/**
 * Saving a backup to a file the user names, and bringing one back after showing what is in it. The
 * file is chosen in Android's own picker, so the app needs no access to the storage.
 */
@Composable
internal fun rememberBackupActions(): BackupActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<AppBackup.Opened?>(null) }

    fun run(what: String, failed: Int, work: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                work()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Logbook.log("backup: $what failed: ${e.javaClass.simpleName}")
                toast(context, if (e is BackupFile.TooNew) R.string.backup_too_new else failed)
            } finally {
                busy = false
            }
        }
    }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        if (uri != null) run("save", R.string.backup_save_failed) { AppBackup.save(context, uri); toast(context, R.string.backup_saved) }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) run("open", R.string.backup_bad_file) { opened = AppBackup.open(context, uri) }
    }

    opened?.let { b ->
        val s = b.summary
        val date = remember(b) { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.LONG, java.text.DateFormat.SHORT).format(java.util.Date(s.createdAt)) }
        LookAlertDialog(
            onDismissRequest = { if (!busy) opened = null },
            containerColor = tone(0xFF282828),
            title = { Text(stringResource(R.string.backup_from, date), color = AppText) },
            text = {
                Text(
                    stringResource(R.string.backup_contents, s.listens, s.playlists, s.stations, s.hidden) + "\n\n" +
                        stringResource(R.string.backup_restore_detail) + " " + stringResource(R.string.backup_restart_note),
                    color = AppMuted,
                )
            },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    run("restore", R.string.backup_partial) {
                        if (!AppBackup.restore(context, b)) toast(context, R.string.backup_partial)
                        AppBackup.restart(context)
                    }
                }) { Text(stringResource(R.string.backup_restore_button), color = AppAccent) }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { opened = null }) { Text(stringResource(R.string.cancel), color = AppText) } },
        )
    }

    return BackupActions(
        busy = busy,
        // A phone without a file picker (some TVs) has no screen for it.
        save = {
            val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
            runCatching { create.launch("1337-player-$day.zip") }.onFailure { toast(context, R.string.backup_save_failed) }
        },
        // Some file managers give a zip no type of its own: every file is offered, the content decides.
        restore = { runCatching { pick.launch(arrayOf("*/*")) }.onFailure { toast(context, R.string.backup_bad_file) } },
    )
}

private fun toast(context: Context, text: Int) = Toast.makeText(context.applicationContext, text, Toast.LENGTH_LONG).show()
