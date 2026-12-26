package app.myspoti.host.android

import android.content.Context
import java.io.File

/**
 * The last [KEEP] times the app crashed, froze or was ended for want of memory, one small text file
 * each: a crash used to be readable only in the very next run, and the one after erased it. They stay
 * on the phone, and go into the diagnostic report (masked) or are shared from Settings.
 */
object CrashJournal {
    const val KEEP = 5
    private const val MAX_CHARS = 24_000

    enum class Kind { CRASH, FREEZE, NATIVE, MEMORY }

    /** One end of the app: when (epoch ms), what, and what is known of it. */
    data class Entry(val at: Long, val kind: Kind, val text: String)

    private val NAME = Regex("""(\d{1,18})-([a-z]+)\.txt""")

    fun folder(context: Context) = File(context.filesDir, "crashes")

    /** Keeps [text]; the oldest entries over [KEEP] go. Called while the app is crashing: plain and short. */
    fun add(dir: File, at: Long, kind: Kind, text: String) {
        dir.mkdirs()
        file(dir, at, kind).writeText(text.take(MAX_CHARS))
        files(dir).drop(KEEP).forEach { it.delete() }
    }

    /** Newest first. */
    fun list(dir: File): List<Entry> = files(dir).mapNotNull { f ->
        val (at, kind) = parse(f.name) ?: return@mapNotNull null
        runCatching { Entry(at, kind, f.readText()) }.getOrNull()
    }

    /** Adds a line to the entry of [kind] nearest to [at] (within [withinMs]); false when there is none. */
    fun complete(dir: File, at: Long, kind: Kind, line: String, withinMs: Long = 30_000L): Boolean {
        val f = files(dir).filter { parse(it.name)?.second == kind }
            .minByOrNull { kotlin.math.abs(parse(it.name)!!.first - at) }
            ?.takeIf { kotlin.math.abs(parse(it.name)!!.first - at) <= withinMs } ?: return false
        return runCatching { f.appendText(if (f.readText().endsWith("\n")) "$line\n" else "\n$line\n") }.isSuccess
    }

    fun clear(dir: File) { files(dir).forEach { it.delete() } }

    /**
     * The journal as text, each line through [mask]: the newest entry with [first] lines, the older
     * ones with [older], so a report stays small enough to send.
     */
    fun render(entries: List<Entry>, first: Int, older: Int, mask: (String) -> String): String = buildString {
        val format = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
        entries.forEachIndexed { i, e ->
            append(format.format(java.util.Date(e.at))).append(' ').append(e.kind.name.lowercase()).append('\n')
            e.text.lineSequence().filter { it.isNotBlank() }.take(if (i == 0) first else older).forEach { append("  ").append(mask(it).take(300)).append('\n') }
        }
    }

    private fun file(dir: File, at: Long, kind: Kind) = File(dir, "$at-${kind.name.lowercase()}.txt")

    private fun parse(name: String): Pair<Long, Kind>? {
        val m = NAME.matchEntire(name) ?: return null
        val kind = Kind.entries.firstOrNull { it.name.lowercase() == m.groupValues[2] } ?: return null
        return m.groupValues[1].toLong() to kind
    }

    private fun files(dir: File): List<File> =
        dir.listFiles()?.filter { parse(it.name) != null }?.sortedByDescending { parse(it.name)!!.first }.orEmpty()
}
