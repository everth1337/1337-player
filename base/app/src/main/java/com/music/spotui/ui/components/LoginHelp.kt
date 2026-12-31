package com.music.spotui.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import app.myspoti.engine.R
import app.myspoti.host.android.Logbook
import app.myspoti.host.android.LoginCookie
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.ui.screens.shareDiagnosticReport
import com.music.spotui.ui.theme.AppAccent
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppText

/**
 * A failed sign-in had no way to a diagnostic report: the export lives in the settings, which
 * only a signed-in app reaches (the reported "Oops! Something went wrong" and e-mail loops came
 * with no log at all). What the page shows is noted first, then the usual share sheet.
 */
fun sendLoginReport(context: android.content.Context) {
    MyspotiRuntime.host.noteLoginPage {
        val file = runCatching { Logbook.export(context) }.getOrNull()
        if (file != null) shareDiagnosticReport(context, file)
        else android.widget.Toast.makeText(context, context.getString(R.string.diagnostic_export_failed), android.widget.Toast.LENGTH_SHORT).show()
    }
}

/**
 * "Help" over Spotify's sign-in page. The page is a WebView above the app's screens, so this is a
 * popup (a window of its own, above it), small, in the top corner Spotify's page leaves empty, and
 * not focusable: the keyboard and the form keep working under it.
 */
@Composable
fun LoginHelpButton(onCookie: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val top = WindowInsets.statusBars.getTop(LocalDensity.current)
    val gap = with(LocalDensity.current) { 12.dp.roundToPx() }
    Popup(alignment = Alignment.TopEnd, offset = IntOffset(-gap, top + gap)) {
        Text(
            stringResource(R.string.login_help_button),
            color = AppText, fontFamily = AppSans, fontWeight = FontWeight.Bold, fontSize = 13.sp,
            modifier = Modifier.clip(RoundedCornerShape(50)).background(Color(0xCC2A2A2A))
                .clickable { open = true }.padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }
    if (open) LoginHelpDialog(onCookie = { open = false; onCookie() }, onClose = { open = false })
}

@Composable
fun LoginHelpDialog(onCookie: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Color(0xFF242424),
        title = { Text(stringResource(R.string.login_help_title), color = AppText) },
        text = {
            Column {
                Text(stringResource(R.string.login_help_detail), color = AppText.copy(alpha = 0.7f))
                TextButton(onClick = onCookie, contentPadding = PaddingValues(0.dp), modifier = Modifier.padding(top = 8.dp)) {
                    Text(stringResource(R.string.login_cookie_open), color = AppAccent)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onClose(); sendLoginReport(ctx) }) {
                Text(stringResource(R.string.login_help_send), color = AppAccent)
            }
        },
        dismissButton = {
            // A half-finished flow is what Spotify answers "Oops! Something went wrong" to: from nothing.
            TextButton(onClick = { onClose(); MyspotiRuntime.host.retryLogin() }) {
                Text(stringResource(R.string.login_help_restart), color = AppText)
            }
        },
    )
}

/** Where Spotify lets an account made with Google get a password of its own (its support page's own advice). */
private const val SPOTIFY_PASSWORD_URL = "https://accounts.spotify.com/password-reset"

/**
 * An account made with "Continue with Google": Google refuses its sign-in inside any app's page, so
 * the same Spotify account is reached with its Gmail address. [onEmail] goes to Spotify's page; the
 * password is made in the browser, on Spotify's own form. The app sees neither.
 */
@Composable
fun GoogleSignInDialog(onEmail: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Color(0xFF242424),
        title = { Text(stringResource(R.string.login_google_title), color = AppText) },
        text = { Text(stringResource(R.string.login_google_detail), color = AppText.copy(alpha = 0.7f)) },
        confirmButton = {
            TextButton(onClick = onEmail) { Text(stringResource(R.string.login_google_email), color = AppAccent) }
        },
        dismissButton = {
            // Stays open: back from the browser, the next step is the button beside this one.
            TextButton(onClick = {
                val open = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(SPOTIFY_PASSWORD_URL))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                // No browser (some TVs): the address, to open on another device.
                if (runCatching { ctx.startActivity(open) }.isFailure)
                    android.widget.Toast.makeText(ctx, SPOTIFY_PASSWORD_URL, android.widget.Toast.LENGTH_LONG).show()
            }) { Text(stringResource(R.string.login_google_password), color = AppText) }
        },
    )
}

/**
 * A session copied from a browser on another device (see [LoginCookie]). The field shows dots and is
 * a password for the keyboard, so that it is not learnt; the value is not kept over a recreation, and
 * the clipboard is emptied once it was used.
 */
@Composable
fun CookieSignInDialog(refused: Boolean, onSession: (String) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val clipboard = remember { ctx.getSystemService(android.content.ClipboardManager::class.java) }
    fun clip() = runCatching { clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString() }.getOrNull().orEmpty()
    var text by remember { mutableStateOf("") }
    // The last answer goes as soon as something else is typed.
    var error by remember { mutableStateOf(if (refused) R.string.login_cookie_refused else 0) }
    fun submit() {
        val session = LoginCookie.parse(text)
        if (session == null) { error = R.string.login_cookie_invalid; return }
        if (android.os.Build.VERSION.SDK_INT >= 28 && LoginCookie.parse(clip()) == session) runCatching { clipboard?.clearPrimaryClip() }
        onSession(session)
    }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Color(0xFF242424),
        title = { Text(stringResource(R.string.login_cookie_title), color = AppText) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    text, { text = it; error = 0 }, singleLine = true, isError = error != 0,
                    label = { Text(stringResource(R.string.login_cookie_field)) },
                    supportingText = if (error == 0) null else ({ Text(stringResource(error)) }),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = AppText, unfocusedTextColor = AppText, cursorColor = AppAccent,
                        focusedBorderColor = AppAccent, focusedLabelColor = AppAccent, unfocusedLabelColor = AppText.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { clip().let { if (it.isNotBlank()) { text = it; error = 0 } else error = R.string.login_cookie_empty } }, contentPadding = PaddingValues(0.dp)) {
                    Text(stringResource(R.string.login_cookie_paste), color = AppAccent)
                }
                Text(stringResource(R.string.login_cookie_detail), color = AppText.copy(alpha = 0.7f))
            }
        },
        confirmButton = {
            TextButton(onClick = { submit() }, enabled = text.isNotBlank()) {
                Text(stringResource(R.string.login_cookie_go), color = if (text.isNotBlank()) AppAccent else AppText.copy(alpha = 0.4f))
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.login_cookie_cancel), color = AppText) } },
    )
}

/** Under a wait that lasts (the loading screen after the sign-in), the same way to a report. */
@Composable
fun LoginReportLink(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    Text(
        stringResource(R.string.login_help_slow),
        color = AppText.copy(alpha = 0.6f), fontFamily = AppSans, fontSize = 14.sp,
        modifier = modifier.clip(RoundedCornerShape(50)).clickable { sendLoginReport(ctx) }.padding(horizontal = 14.dp, vertical = 10.dp),
    )
}
