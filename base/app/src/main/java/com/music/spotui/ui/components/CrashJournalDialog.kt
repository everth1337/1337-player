package com.music.spotui.ui.components

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import app.myspoti.host.android.CrashJournal
import app.myspoti.host.android.Logbook
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppMuted
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.tone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The crash journal's row: what it says, and the dialog a tap opens (nothing to open without entries). */
internal class CrashJournalRow(val detail: String, val open: (() -> Unit)?)

private fun time(at: Long): String =
    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(at))

@Composable
internal fun rememberCrashJournalRow(): CrashJournalRow {
    val context = LocalContext.current
    var entries by remember { mutableStateOf<List<CrashJournal.Entry>>(emptyList()) }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entries = withContext(Dispatchers.IO) { CrashJournal.list(CrashJournal.folder(context)) } }
    if (shown) LookAlertDialog(
        onDismissRequest = { shown = false },
        containerColor = tone(0xFF282828),
        title = { Text(stringResource(R.string.crash_journal_title), color = AppText) },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                entries.forEach { e ->
                    val kind = when (e.kind) {
                        CrashJournal.Kind.CRASH -> R.string.crash_kind_crash
                        CrashJournal.Kind.FREEZE -> R.string.crash_kind_freeze
                        CrashJournal.Kind.NATIVE -> R.string.crash_kind_native
                        CrashJournal.Kind.MEMORY -> R.string.crash_kind_memory
                    }
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text(stringResource(kind) + " · " + time(e.at), color = AppText, fontSize = 14.sp)
                        // The state of the app, then what happened: the stack is in the shared file.
                        Text(e.text.lineSequence().filter { it.isNotBlank() }.take(2).joinToString("\n"),
                            color = AppMuted, fontSize = 12.sp, maxLines = 5, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                shown = false
                val file = runCatching { Logbook.exportCrashes(context) }.getOrNull()
                if (file != null) com.music.spotui.ui.screens.shareDiagnosticReport(context, file)
                else Toast.makeText(context, R.string.diagnostic_export_failed, Toast.LENGTH_SHORT).show()
            }) { Text(stringResource(R.string.crash_share), color = AppAccent) }
        },
        dismissButton = {
            TextButton(onClick = { shown = false; CrashJournal.clear(CrashJournal.folder(context)); entries = emptyList() }) {
                Text(stringResource(R.string.crash_clear), color = AppText)
            }
        },
    )
    return CrashJournalRow(
        detail = entries.firstOrNull()?.let { stringResource(R.string.crash_journal_detail, entries.size, time(it.at)) } ?: stringResource(R.string.crash_journal_none),
        open = if (entries.isEmpty()) null else ({ shown = true }),
    )
}
