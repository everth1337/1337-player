package com.music.spotui.ui.components

import android.content.Context
import android.widget.Toast
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A change a menu asks of Spotify, made after the menu has closed. [done] is said once Spotify has
 * taken it, and a change that did not go through is said too: it used to be announced as made
 * before it was even sent.
 */
internal fun changeOnSpotify(context: Context, done: String? = null, change: suspend (app.myspoti.api.MyspotiApi) -> Unit) {
    val app = context.applicationContext
    val failed = context.getString(R.string.change_not_saved)
    MyspotiRuntime.scope.launch {
        val text = if (runCatching { change(MyspotiRuntime.api) }.isSuccess) done else failed
        if (text != null) withContext(Dispatchers.Main) { Toast.makeText(app, text, Toast.LENGTH_SHORT).show() }
    }
}
