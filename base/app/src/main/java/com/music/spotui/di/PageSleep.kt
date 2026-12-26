/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import app.myspoti.host.android.Logbook
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.DataSaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** When the hidden Spotify page may be put to sleep (pure, see [PageSleep]). */
internal object PageSleepRules {
    /**
     * [use]: what the page is needed for now, null: nothing. [idleMs]: since it was last needed or
     * the app was last in sight, whichever is later. [paused]: a paused Spotify song waits on it.
     * [pressure]: Android asked for memory back. [frozen]: the app itself was stopped for a while
     * and has just been let run: the user may be on their way in, the next look decides.
     */
    data class Look(
        val visible: Boolean, val use: String?, val idleMs: Long, val paused: Boolean,
        val pressure: Boolean = false, val frozen: Boolean = false,
    )

    /** A paused song is often played on within minutes, and a page asleep needs some seconds to come back. */
    const val PAUSED_MS = 10 * 60_000L
    const val IDLE_MS = 3 * 60_000L
    const val PRESSURE_MS = 45_000L

    /** Why the page is put to sleep now; null: it stays awake. */
    fun sleeps(l: Look): String? {
        if (l.visible || l.use != null || l.frozen) return null
        val due = when {
            l.pressure -> PRESSURE_MS
            l.paused -> PAUSED_MS
            else -> IDLE_MS
        }
        if (l.idleMs < due) return null
        return if (l.pressure) "the phone is short of memory" else "not needed for ${l.idleMs / 60_000} min in the background"
    }
}

/**
 * The hidden Spotify page is a whole browser tab: it kept its renderer's memory and its timers for
 * as long as the app's process lived, though in the background with nothing playing nobody needs
 * it, and Android ended the app for it. Out of sight and unused for a while it is put away, and
 * built again when the app is opened, or when a play, the car or a lookup needs it
 * ([MyspotiRuntime.needPage]). It is only ever put away with nothing playing on it, and what was
 * paused waits for the user's play: waking up starts no sound.
 */
object PageSleep {
    private const val LOOK_MS = 30_000L
    private var shown = 0
    private var hiddenAt = 0L
    private var usedAt = 0L
    private var pressure = false
    private var looks: Job? = null

    /** The app is on screen. */
    val visible: Boolean get() = shown > 0

    fun install(app: Application) {
        if (!MyspotiRuntime.isStarted) return
        hiddenAt = SystemClock.elapsedRealtime()
        MyspotiRuntime.wakeAllowed = { !DataSaver.active }
        MyspotiRuntime.quiet = { !visible && SongPlayer.pageUse() == null }
        MyspotiRuntime.host.mayRest = { !visible && SongPlayer.pageUse() == null }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { if (shown++ == 0) cameBack() }
            override fun onActivityStopped(activity: Activity) { shown = (shown - 1).coerceAtLeast(0); if (shown == 0) wentAway() }
            override fun onActivityCreated(activity: Activity, state: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, out: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) { if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) short() }
            override fun onConfigurationChanged(newConfig: Configuration) {}
            @Deprecated("Deprecated in Java") override fun onLowMemory() = short()
        })
        // Started without a screen (a headset button, the car, a download): looked after as well.
        watch()
    }

    private fun cameBack() {
        pressure = false
        looks?.cancel()
        MyspotiRuntime.needPage("the app is open")
        MyspotiRuntime.lookNow()
    }

    private fun wentAway() {
        hiddenAt = SystemClock.elapsedRealtime()
        watch()
    }

    private fun short() {
        if (visible) return
        pressure = true
        look(frozen = false)
    }

    private fun watch() {
        looks?.cancel()
        looks = MyspotiRuntime.scope.launch(Dispatchers.Main) {
            var last = SystemClock.elapsedRealtime()
            while (!visible) {
                delay(LOOK_MS)
                val now = SystemClock.elapsedRealtime()
                runCatching { look(frozen = now - last > 3 * LOOK_MS) }.onFailure { Logbook.log("page sleep: look failed (${it.javaClass.simpleName})") }
                last = now
            }
        }
    }

    private fun look(frozen: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val use = SongPlayer.pageUse()
        if (use != null) usedAt = now
        if (MyspotiRuntime.host.asleep) return
        val why = PageSleepRules.sleeps(PageSleepRules.Look(
            visible = visible, use = use, idleMs = now - maxOf(hiddenAt, usedAt, MyspotiRuntime.pageNeededAt),
            paused = MyspotiRuntime.api.player.state.value?.item != null && !LocalPlayer.active.value,
            pressure = pressure, frozen = frozen,
        )) ?: return
        MyspotiRuntime.host.sleep(why)
    }
}
