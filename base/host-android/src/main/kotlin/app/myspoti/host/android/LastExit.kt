package app.myspoti.host.android

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File

/**
 * How the app last ended, put back in the diagnostic report of the next run: the report lives in
 * memory and died with the process, so a crash or a freeze ("app isn't responding") left nothing
 * to read (reported: crashes while typing in a playlist's search, with an empty report after).
 *
 * - A Kotlin/Java crash: its stack, written to storage by the default handler before Android ends
 *   the app, and put in the report at the next start.
 * - A freeze Android ended (ANR) or a native crash: Android's own record of the exit (API 30+),
 *   with the main thread's stack for an ANR.
 *
 * The last few stay in the [CrashJournal].
 *
 * Release builds rename the app's classes: the build's mapping file reads them back.
 */
object LastExit {
    private const val FILE = "last_crash.txt"
    private const val PREFS = "last_exit"
    private const val SEEN = "seen_at"
    /** The version running now, for the exits Android tells about at the next start. */
    private const val VERSION = "version"
    /** The crashes already put in a report. */
    private const val REPORTED = "reported_at"

    /** Called first thing at start: records crashes from now on, reports the last exit. */
    fun install(context: Context) {
        val app = context.applicationContext
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "?"
        val folder = CrashJournal.folder(app)
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val text = buildString {
                    append(state(version, startedAt)).append('\n')
                    append("crash on ").append(thread.name).append(": ").append(error.toString()).append('\n')
                    error.stackTrace.take(40).forEach { append("  at ").append(it.toString()).append('\n') }
                    generateSequence(error.cause) { it.cause }.take(3).forEach { c ->
                        append("caused by ").append(c.toString()).append('\n')
                        c.stackTrace.take(15).forEach { append("  at ").append(it.toString()).append('\n') }
                    }
                }
                CrashJournal.add(folder, System.currentTimeMillis(), CrashJournal.Kind.CRASH, text)
            }
            previous?.uncaughtException(thread, error)
        }
        runCatching { reportCrashes(app, folder) }
        runCatching { reportExitInfo(app, folder) }
        runCatching { app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(VERSION, version).apply() }
    }

    /** What an out-of-memory crash or a slow leak shows in: the version, how long it ran, the heap, the threads. */
    private fun state(version: String, startedAt: Long): String {
        val rt = Runtime.getRuntime()
        val mb = 1L shl 20
        return "version $version, up ${(android.os.SystemClock.elapsedRealtime() - startedAt) / 60_000} min, " +
            "heap ${(rt.totalMemory() - rt.freeMemory()) / mb} of ${rt.maxMemory() / mb} MB, " +
            "native ${android.os.Debug.getNativeHeapAllocatedSize() / mb} MB, threads ${Thread.activeCount()}"
    }

    private fun reportCrashes(context: Context, folder: File) {
        // The single record kept before the journal.
        val old = File(context.filesDir, FILE)
        if (old.exists()) {
            CrashJournal.add(folder, old.lastModified().takeIf { it > 0 } ?: System.currentTimeMillis(), CrashJournal.Kind.CRASH, old.readText())
            old.delete()
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val reported = prefs.getLong(REPORTED, 0L)
        val fresh = CrashJournal.list(folder).filter { it.kind == CrashJournal.Kind.CRASH && it.at > reported }
        fresh.maxOfOrNull { it.at }?.let { prefs.edit().putLong(REPORTED, it).apply() }
        val last = fresh.firstOrNull() ?: return
        Logbook.log("previous run crashed:")
        last.text.lines().take(60).forEach { Logbook.log("  $it") }
    }

    private fun reportExitInfo(context: Context, folder: File) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val am = context.getSystemService(ActivityManager::class.java) ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getLong(SEEN, 0L)
        val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, 16).filter { it.timestamp > seen }
        exits.maxOfOrNull { it.timestamp }?.let { prefs.edit().putLong(SEEN, it).apply() }
        val version = prefs.getString(VERSION, null) ?: "?"
        for (e in exits.sortedBy { it.timestamp }) {
            // Kept in the journal as well, with what is read below.
            val kept = StringBuilder()
            fun note(line: String) { Logbook.log("  $line"); kept.append(line).append('\n') }
            val reason = when (e.reason) {
                ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
                ApplicationExitInfo.REASON_CRASH -> "crash"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
                ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> continue
                ApplicationExitInfo.REASON_EXIT_SELF, ApplicationExitInfo.REASON_SIGNALED -> continue
                else -> "reason ${e.reason}"
            }
            val at = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date(e.timestamp))
            Logbook.log("previous exit at $at: $reason${e.description?.let { " ($it)" } ?: ""}")
            // Android does not always know the size of an app that crashed.
            val memory = (if (e.pss > 0) "memory ${e.pss / 1024} MB (resident ${e.rss / 1024} MB), " else "") + "importance ${e.importance}"
            // An ANR's trace: the main thread's stack is what was holding it.
            if (e.reason == ApplicationExitInfo.REASON_ANR) runCatching {
                val trace = e.traceInputStream?.bufferedReader()?.use { it.readText() } ?: return@runCatching
                val main = trace.substringAfter("\"main\"", "").lineSequence().take(30).toList()
                main.forEach { note(it) }
            }
            // A native crash's record is Android's tombstone (a protobuf): its readable strings, the
            // abort message, the signal and the stack's libraries and functions, say where it was
            // (dev 3135 crashed natively and the report had nothing but "native crash").
            if (e.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) runCatching {
                val bytes = e.traceInputStream?.use { it.readBytes() } ?: return@runCatching
                tombstoneLines(bytes).forEach { note(it) }
            }
            val kind = journalKind(e.reason, e.importance) ?: continue
            // The page's renderer is a process of its own: only its crash is worth a place.
            if (e.processName != context.packageName && kind != CrashJournal.Kind.NATIVE) continue
            // The crash handler already kept the stack: only the memory is added to it.
            if (kind == CrashJournal.Kind.CRASH && CrashJournal.complete(folder, e.timestamp, kind, memory)) continue
            runCatching {
                CrashJournal.add(folder, e.timestamp, kind, "version $version, $memory\n$reason${e.description?.let { " ($it)" } ?: ""}\n$kept")
            }
        }
    }

    /**
     * What an exit is in the journal, null when it is nothing wrong. Android ending an app nobody uses
     * for its memory is everyday life; the same while it was in use (seen, or playing) is not.
     */
    internal fun journalKind(reason: Int, importance: Int): CrashJournal.Kind? = when (reason) {
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> CrashJournal.Kind.CRASH
        ApplicationExitInfo.REASON_ANR -> CrashJournal.Kind.FREEZE
        ApplicationExitInfo.REASON_CRASH_NATIVE -> CrashJournal.Kind.NATIVE
        ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE ->
            CrashJournal.Kind.MEMORY.takeIf { importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE }
        else -> null
    }

    /**
     * The tombstone's printable strings worth reading: the abort message and signal first, then the
     * frames' libraries and functions (de-duplicated, 40 at most). No parsing of the protobuf: its
     * strings are stored as they are.
     */
    internal fun tombstoneLines(bytes: ByteArray): List<String> {
        val strings = ArrayList<String>()
        val cur = StringBuilder()
        fun flush() { if (cur.length >= 6) strings += cur.toString(); cur.setLength(0) }
        for (b in bytes) { val c = b.toInt() and 0xff; if (c in 0x20..0x7e) cur.append(c.toChar()) else flush() }
        flush()
        val wanted = Regex("abort|signal|SIG[A-Z]+|JNI|Exception|Error|\\.so\\b|\\.apk|java_|Java_|onnx|art::", RegexOption.IGNORE_CASE)
        return strings.filter { wanted.containsMatchIn(it) }.distinct().take(40).map { it.take(200) }
    }
}
