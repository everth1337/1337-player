package com.music.spotui.data.backup

import android.content.Context
import android.content.SharedPreferences
import com.music.spotui.data.preferences.ProfilePrefs
import org.json.JSONArray
import org.json.JSONObject

/**
 * The settings a backup carries: a list of what is allowed, so that sign-ins, tokens, device ids,
 * codes and caches can never end up in the file, nor be written from one. A value of another type
 * than the app reads is left out (it would crash the app when read).
 */
internal object BackupSettings {
    enum class Type { BOOL, INT, FLOAT, TEXT, SET }

    /** [perProfile]: the account's own value (ProfilePrefs), kept without the account's name. */
    class Setting(val file: String, val key: String, val type: Type, val perProfile: Boolean = false)

    private fun of(file: String, type: Type, vararg keys: String, perProfile: Boolean = false) = keys.map { Setting(file, it, type, perProfile) }

    val ALL: List<Setting> =
        of("settings_prefs", Type.BOOL, "library_grid_view", "lyrics_extra_sources", "lyrics_word_sync", "lyrics_romanization",
            "solid_nav_bar", "autoplay_similar", "myspoti_shuffle", "connect_mirror", "download_spotify_sync", "auto_update_check",
            "music_video_enabled", "hide_dj", "immersive_liquid_glass", "player_lyrics_card", "player_source_line",
            "immersive_player_capsule", "immersive_player_modes", "immersive_player_volume", "lyrics_keep_screen_on", "song_pip",
            "canvas_wifi_only", "quality_chosen", "dynamic_color", "system_font", "download_lyrics", "look_chosen", "look_offered") +
            of("settings_prefs", Type.INT, "crossfade_seconds") +
            of("settings_prefs", Type.TEXT, "lyric_translate_lang", "screen_orientation", "look") +
            of("settings_prefs", Type.TEXT, "streaming_quality", "streaming_quality_cellular", perProfile = true) +
            of("LosslessPref", Type.BOOL, "hires_24bit", "enabled", "small_aac", "ask_each_time", perProfile = true) +
            of("equalizer_prefs", Type.BOOL, "enabled", "skip_silence", "spatial") +
            of("equalizer_prefs", Type.FLOAT, "preamp", "speed", "spatial_width") +
            (0 until com.music.spotui.di.EqBands.COUNT).map { Setting("equalizer_prefs", "gain$it", Type.FLOAT) } +
            of("equalizer_prefs", Type.TEXT, "preset") +
            of("sponsorblock", Type.BOOL, "on", "sponsor", "selfpromo", "intro_outro", "interaction") +
            of("live_radio_prefs", Type.BOOL, "live_radio_enabled") +
            of("energy_settings", Type.BOOL, "manual_saver", "black_background", "canvas") +
            of("music_video", Type.BOOL, "clip_sound") +
            of("new_releases", Type.BOOL, "on") +
            of("support_reminder", Type.TEXT, "accent_classic", "accent_immersive") +
            of("local_folders", Type.SET, "excluded", "seen") +
            of("local_folders", Type.INT, "rules") +
            of("myspoti_prefs", Type.BOOL, "DataSaver", "automix_on", "automix_album_order", "automix_show", "automix_session_dj",
                "automix_eq", "automix_harmonic", "automix_podcasts", "automix_mobile_data", "automix_segue") +
            of("myspoti_prefs", Type.INT, "media_cache_mb", "automix_next_style", "automix_length", "automix_tempo", "automix_pulse", "automix_style")

    /** Files whose keys are the lists themselves: the library's order, each list's sort. */
    private val OPEN = mapOf(
        "library_order" to { key: String, _: String -> key == "sort" || key.startsWith("order:") },
        "track_sort" to { _: String, value: String -> SORT.matches(value) },
    )
    private val SORT = Regex("[A-Z_]{1,40}(:reversed)?")
    private const val MAX_TEXT = 2_000_000

    fun export(context: Context): JSONObject = export { context.getSharedPreferences(it, Context.MODE_PRIVATE) }

    internal fun export(prefs: (String) -> SharedPreferences): JSONObject {
        val out = JSONObject()
        fun file(name: String) = out.optJSONObject(name) ?: JSONObject().also { out.put(name, it) }
        for (s in ALL) {
            val all = prefs(s.file).all
            val value = (if (s.perProfile) all[ProfilePrefs.key(s.key)] else null) ?: all[s.key] ?: continue
            json(s.type, value)?.let { file(s.file).put(s.key, it) }
        }
        for ((name, allowed) in OPEN) prefs(name).all.forEach { (k, v) -> if (v is String && allowed(k, v)) file(name).put(k, v) }
        return out
    }

    /** What of [o] can be written, checked: file → key → value. */
    internal fun accepted(o: JSONObject): Map<String, Map<String, Any>> {
        val out = LinkedHashMap<String, LinkedHashMap<String, Any>>()
        for (s in ALL) {
            val value = o.optJSONObject(s.file)?.opt(s.key)?.let { value(s.type, it) } ?: continue
            out.getOrPut(s.file) { LinkedHashMap() }[if (s.perProfile) ProfilePrefs.key(s.key) else s.key] = value
        }
        for ((name, allowed) in OPEN) {
            val f = o.optJSONObject(name) ?: continue
            f.keys().forEach { k -> (f.opt(k) as? String)?.takeIf { it.length <= MAX_TEXT && allowed(k, it) }?.let { out.getOrPut(name) { LinkedHashMap() }[k] = it } }
        }
        return out
    }

    /** Written at once and on storage when this returns: the app is started again right after. Returns how many. */
    fun restore(context: Context, o: JSONObject): Int {
        val all = accepted(o)
        for ((file, values) in all) context.getSharedPreferences(file, Context.MODE_PRIVATE).edit().apply {
            values.forEach { (k, v) ->
                when (v) {
                    is Boolean -> putBoolean(k, v)
                    is Int -> putInt(k, v)
                    is Float -> putFloat(k, v)
                    is String -> putString(k, v)
                    is Set<*> -> putStringSet(k, v.filterIsInstance<String>().toSet())
                }
            }
        }.commit()
        return all.values.sumOf { it.size }
    }

    private fun json(type: Type, value: Any): Any? = when (type) {
        Type.BOOL -> value as? Boolean
        Type.INT -> value as? Int
        Type.FLOAT -> (value as? Float)?.takeIf { it.isFinite() }?.toDouble()
        Type.TEXT -> value as? String
        Type.SET -> (value as? Set<*>)?.let { JSONArray(it.filterIsInstance<String>()) }
    }

    private fun value(type: Type, json: Any): Any? = when (type) {
        Type.BOOL -> json as? Boolean
        Type.INT -> (json as? Number)?.toInt()
        Type.FLOAT -> (json as? Number)?.toFloat()?.takeIf { it.isFinite() }
        Type.TEXT -> (json as? String)?.takeIf { it.length <= 200 }
        Type.SET -> (json as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String }.toSet() }
    }
}
