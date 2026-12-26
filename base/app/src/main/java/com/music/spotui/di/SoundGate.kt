/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.di

/**
 * Whether the user wants to hear music now. Their play opens it, their pause (or the headphones
 * going, a lost Cast device, the sleep timer) closes it, and every start the app makes by itself
 * asks it first. Before, each of those starts had its own idea of "was it playing", and one that
 * was wrong put music on in a quiet room. Closed when the app starts: nothing plays until asked.
 */
internal class SoundGateRules(private val clock: () -> Long) {
    /** [HELD]: paused for a while by the app (a phone call); only what held it may open it again. */
    enum class State { OFF, ON, HELD }

    data class Entry(val at: Long, val what: String, val by: String, val allowed: Boolean)

    var state = State.OFF
        private set
    private var holder = ""
    private val entries = ArrayDeque<Entry>()

    val open: Boolean get() = state == State.ON
    val history: List<Entry> get() = entries.toList()

    /** The user (or their other device) asked for music. */
    fun asked(by: String) {
        state = State.ON; holder = ""
        note("start", by, true)
    }

    /** Music is over until it is asked for again. True when that changed something. */
    fun stopped(by: String): Boolean {
        if (state == State.OFF) return false
        state = State.OFF; holder = ""
        note("stop", by, true)
        return true
    }

    /** Paused by [by], which gives the music back with [released]. Nothing when no music was wanted. */
    fun held(by: String) {
        if (state != State.ON) return
        state = State.HELD; holder = by
        note("hold", by, true)
    }

    /** [by] is over: true when the music it held may go on. */
    fun released(by: String): Boolean {
        val ok = state == State.HELD && holder == by || state == State.ON
        if (ok) { state = State.ON; holder = "" }
        note("release", by, ok)
        return ok
    }

    /** A start nobody tapped, for the reason [why]: allowed only while music is wanted. */
    fun allows(why: String): Boolean = open.also { note("auto", why, it) }

    private fun note(what: String, by: String, allowed: Boolean) {
        entries.addLast(Entry(clock(), what, by, allowed))
        while (entries.size > KEPT) entries.removeFirst()
    }

    companion object { const val KEPT = 30 }
}

/** The app's one [SoundGateRules], each decision written to the log. Any thread. */
object SoundGate {
    private val rules = SoundGateRules(System::currentTimeMillis)

    /** The user wants music right now. */
    val open: Boolean get() = synchronized(rules) { rules.open }

    fun asked(by: String) {
        val was = synchronized(rules) { rules.open.also { rules.asked(by) } }
        if (!was) log("on, asked by $by")
    }

    fun stopped(by: String) { if (synchronized(rules) { rules.stopped(by) }) log("off, $by") }

    /** [stopped], but for a pause the app will undo itself (see [held]). */
    fun stoppedUnlessHeld(by: String) { if (synchronized(rules) { rules.state != SoundGateRules.State.HELD && rules.stopped(by) }) log("off, $by") }

    fun held(by: String) { synchronized(rules) { rules.held(by) }; log("held by $by") }

    fun released(by: String): Boolean = synchronized(rules) { rules.released(by) }
        .also { log(if (it) "on again after $by" else "stays off after $by: not wanted any more") }

    fun allows(why: String): Boolean = synchronized(rules) { rules.allows(why) }
        .also { log(if (it) "goes on by itself: $why" else "NOT started by itself: $why (the user paused, or never asked)") }

    /** The last decisions for a report, oldest first: when, what, who; no song names. */
    fun report(): List<String> {
        val time = java.text.SimpleDateFormat("dd.MM HH:mm:ss", java.util.Locale.ROOT)
        return synchronized(rules) { rules.history }.map { "${time.format(java.util.Date(it.at))} ${it.what} ${it.by}${if (it.allowed) "" else " (refused)"}" }
    }

    private fun log(line: String) = app.myspoti.host.android.Logbook.log("sound: $line")
}
