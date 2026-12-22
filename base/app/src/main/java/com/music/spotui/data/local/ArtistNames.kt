package com.music.spotui.data.local

/**
 * The artists of a credit line ("A, B"), when only the line is known (downloads and phone files
 * carry no artist ids). A few artists have a comma in their own name: those stay whole.
 */
object ArtistNames {
    private val whole: List<List<String>> = listOf(
        "Tyler, The Creator", "Earth, Wind & Fire", "Crosby, Stills & Nash", "Crosby, Stills, Nash & Young",
        "Emerson, Lake & Palmer", "Blood, Sweat & Tears", "Peter, Paul and Mary", "Peter, Paul & Mary",
        "Dave Dee, Dozy, Beaky, Mick & Tich", "Now, Now",
    ).map { it.split(", ") }.sortedByDescending { it.size }

    fun split(credit: String): List<String> {
        val parts = credit.split(", ").map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<String>(parts.size)
        var i = 0
        while (i < parts.size) {
            val name = whole.firstOrNull { w ->
                i + w.size <= parts.size && w.indices.all { w[it].equals(parts[i + it], ignoreCase = true) }
            }
            val n = name?.size ?: 1
            out += parts.subList(i, i + n).joinToString(", ")
            i += n
        }
        return out.distinct()
    }

    /** The first artist of [credit], blank when there is none. */
    fun primary(credit: String): String = split(credit).firstOrNull().orEmpty()
}
