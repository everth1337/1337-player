package com.music.spotui.data.backup

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * The backup's file: a zip with a manifest and one text per kind of data. Read whole and checked
 * before anything on the phone is touched, so a damaged or foreign file changes nothing.
 * Pure, tested off-device.
 */
internal object BackupFile {
    const val VERSION = 1
    private const val APP = "1337-player"
    private const val MANIFEST = "manifest.json"
    private const val MAX_PART = 48 shl 20
    private const val MAX_PARTS = 16

    const val HISTORY = "history.jsonl"
    const val PLAYLISTS = "playlists.json"
    const val HIDDEN = "hidden.json"
    const val RADIO = "radio.json"
    const val SETTINGS = "settings.json"
    private val KNOWN = setOf(HISTORY, PLAYLISTS, HIDDEN, RADIO, SETTINGS)

    data class Content(val createdAt: Long, val appVersion: String, val parts: Map<String, String>)

    /** Not a backup of this app, or a damaged one. */
    class NotABackup(why: String) : IOException(why)
    /** Made by a newer version of the app. */
    class TooNew : IOException("backup of a newer version")

    fun write(out: OutputStream, content: Content) {
        ZipOutputStream(out).use { zip ->
            fun put(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
            }
            put(MANIFEST, JSONObject().put("app", APP).put("version", VERSION).put("created", content.createdAt)
                .put("appVersion", content.appVersion).put("parts", org.json.JSONArray(content.parts.keys.toList())).toString())
            content.parts.forEach { (name, text) -> put(name, text) }
        }
    }

    fun read(input: InputStream): Content {
        val texts = HashMap<String, String>()
        try {
            ZipInputStream(input).use { zip ->
                var count = 0
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (++count > MAX_PARTS) throw NotABackup("too many entries")
                    // The name is only compared, never used as a path.
                    if (e.name != MANIFEST && e.name !in KNOWN) continue
                    texts[e.name] = text(zip)
                }
            }
        } catch (e: NotABackup) {
            throw e
        } catch (e: Exception) {
            throw NotABackup("unreadable: ${e.javaClass.simpleName}")
        }
        val m = runCatching { JSONObject(texts.remove(MANIFEST) ?: throw NotABackup("no manifest")) }.getOrElse { throw NotABackup("no manifest") }
        if (m.optString("app") != APP || m.optInt("version") < 1) throw NotABackup("another app's file")
        if (m.optInt("version") > VERSION) throw TooNew()
        // A copy cut short lacks parts its manifest names.
        val named = m.optJSONArray("parts")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        if (named.any { it in KNOWN && it !in texts }) throw NotABackup("incomplete")
        return Content(m.optLong("created"), m.optString("appVersion"), texts)
    }

    private fun text(zip: ZipInputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 shl 10)
        while (true) {
            val n = zip.read(buf)
            if (n < 0) break
            if (out.size() + n > MAX_PART) throw NotABackup("too large")
            out.write(buf, 0, n)
        }
        return out.toString("UTF-8")
    }
}
