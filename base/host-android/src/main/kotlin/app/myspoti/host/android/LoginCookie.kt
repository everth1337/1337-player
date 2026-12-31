package app.myspoti.host.android

/**
 * The other way in: the session of a browser where the user is already signed in to Spotify, pasted
 * by the user. A Spotify session is one cookie, `sp_dc` (docs/api/SESSION.md). Whatever was copied
 * around it (the whole Cookie header, a cookie extension's export) is left out: only that value is
 * used, it goes to this phone's web view and nowhere else, and it is never logged.
 */
object LoginCookie {
    const val NAME = "sp_dc"

    /** What a cookie value is made of here; nothing that could end it and add an attribute of its own. */
    private const val VALUE = "[A-Za-z0-9_.%~+/-]{60,2000}"
    private val ALONE = Regex(VALUE)

    /** `sp_dc=…` in a header, `sp_dc: …`, or the row of a cookies table or a cookies.txt (tabs, spaces). */
    private val NAMED = Regex("(?<![\\w-])$NAME[\"']?(?:\\s*[=:]\\s*|\\s+)[\"']?($VALUE)(?![A-Za-z0-9_.%~+/-])")

    /** One cookie of a JSON export, its fields in any order. */
    private val JSON_OBJECT = Regex("\\{[^{}]*\\}")
    private val JSON_NAME = Regex("\"name\"\\s*:\\s*\"$NAME\"")
    private val JSON_VALUE = Regex("\"value\"\\s*:\\s*\"($VALUE)\"")

    /** The session in what was pasted, or null when there is none. */
    fun parse(pasted: String): String? {
        val text = pasted.trim()
        val bare = text.trim('"', '\'')
        if (ALONE.matches(bare)) return bare
        JSON_OBJECT.findAll(text).firstOrNull { JSON_NAME.containsMatchIn(it.value) }
            ?.let { o -> JSON_VALUE.find(o.value)?.let { return it.groupValues[1] } }
        return NAMED.find(text)?.groupValues?.get(1)
    }

    /** Spotify's own word that it does not take the session: it sends the page back to the player with this. */
    fun refused(url: String): Boolean =
        url.substringBefore('#').substringAfter('?', "").split('&').any { it == "_authfailed=1" }

    /** As Spotify sets it: for all of its pages, over https only, out of the reach of scripts. */
    fun setCookie(value: String): String {
        require(ALONE.matches(value)) { "not a session" }
        return "$NAME=$value; Domain=.spotify.com; Path=/; Max-Age=31536000; Secure; HttpOnly; SameSite=None"
    }
}
