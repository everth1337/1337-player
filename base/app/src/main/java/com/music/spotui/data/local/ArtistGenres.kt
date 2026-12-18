package com.music.spotui.data.local

import android.content.Context
import android.os.SystemClock
import com.music.spotui.data.offline.OfflineStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** MusicBrainz artist tags grouped into the genres shown in the library. */
internal object ArtistGenres {
    private const val URL = "https://musicbrainz.org/ws/2/artist"
    private const val PREFS = "artist_genres"
    private const val MAX_RESULTS = 100
    private val mutex = Mutex()
    private val http by lazy {
        OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    }
    private val cache = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val tags = cache.asStateFlow()
    private var loaded = false
    private var nextRequestAt = 0L

    private val SPACES = Regex("\\s+")

    fun primary(credit: String) = credit.substringBefore(", ").trim()
    /** Case, typographic apostrophes and repeated spaces do not make another artist. */
    fun key(name: String) = name.trim().lowercase(Locale.ROOT)
        .replace('\u2019', '\'').replace('\u2018', '\'').replace('\u02BC', '\'').replace(SPACES, " ")

    private val families = mapOf(
        "J-pop" to "j-pop|japanese pop|city pop|vocaloid|japanese idol",
        "J-rock" to "j-rock|japanese rock|visual kei",
        "K-pop" to "k-pop|korean pop|korean idol",
        "Pop" to "pop|dance-pop|synth-pop|indie pop|electropop|art pop|pop rock",
        "Hip-hop" to "hip hop|hip-hop|rap|trap|emo rap|cloud rap|underground hip hop|drill|boom bap",
        "Rock" to "rock|alternative rock|indie rock|hard rock|post-rock|psychedelic rock|grunge|punk|punk rock|emo|shoegaze",
        "Metal" to "metal|heavy metal|nu metal|metalcore|death metal|black metal|thrash metal|doom metal",
        "Electronic" to "electronic|electronica|edm|ambient|experimental electronic|hyperpop|glitchcore|breakcore|phonk",
        "House / Techno" to "house|techno|deep house|tech house|trance|progressive house|hardstyle",
        "Drum & Bass" to "drum and bass|drum & bass|jungle|liquid funk|neurofunk",
        "R&B / Soul" to "r&b|rhythm and blues|contemporary r&b|soul|neo soul|funk",
        "Jazz / Blues" to "jazz|blues|jazz fusion|bebop|smooth jazz",
        "Folk / Country" to "folk|country|americana|bluegrass|folk rock|indie folk",
        "Classical" to "classical|classical music|baroque|romantic music|contemporary classical",
        "Soundtrack" to "soundtrack|video game music|anime soundtrack|film score",
        "Reggae" to "reggae|ska|dub|dancehall",
        "Latin" to "latin|latin pop|reggaeton|reguetón|salsa|bachata|bossa nova",
    ).flatMap { (genre, names) -> names.split('|').map { it to genre } }.toMap()

    suspend fun load(context: Context) = withContext(Dispatchers.IO) {
        mutex.withLock { loadLocked(context) }
    }

    private fun loadLocked(context: Context) {
        if (loaded) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val meta = context.getSharedPreferences("$PREFS-meta", Context.MODE_PRIVATE)
        if (meta.getInt("version", 1) < 2) {
            // 2.4.8 kept "no genre" for every artist a page of results did not settle (common names,
            // the same name twice, an alias): those are forgotten, the next lookup finds them.
            val empty = prefs.all.filter { (_, value) -> (value as? Set<*>)?.isEmpty() == true }.keys
            if (empty.isNotEmpty()) prefs.edit().apply { empty.forEach(::remove) }.commit()
            meta.edit().putInt("version", 2).apply()
        }
        cache.value = prefs.all.mapNotNull { (name, value) ->
            (value as? Set<*>)?.filterIsInstance<String>()?.let { name to it.sorted() }
        }.toMap()
        loaded = true
    }

    /** How far the lookup running now is (artists done, artists to look up); null when none runs. */
    data class Lookup(val done: Int, val total: Int)

    /**
     * The lookup lives here, not in a screen's scope: it takes minutes for a large library (one
     * request a second), and it used to stop silently when its row scrolled away or the screen closed.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = MutableStateFlow<Lookup?>(null)
    val lookup = running.asStateFlow()
    private val lookupFailed = MutableStateFlow(false)
    val failed = lookupFailed.asStateFlow()
    @Volatile private var job: Job? = null

    /** Looks up the genres of [credits]' artists not known yet. Always user initiated. */
    fun start(context: Context, credits: List<String>) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        lookupFailed.value = false
        running.value = Lookup(0, 0)
        var mine: Job? = null
        mine = scope.launch(start = CoroutineStart.LAZY) {
            try {
                fetch(app, credits) { done, total -> if (job === mine) running.value = Lookup(done, total) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (job === mine) lookupFailed.value = true
            } finally {
                // Only this lookup's own end clears the state: a stopped one finishing late must not
                // hide the one started after it (which then could not be stopped any more).
                if (job === mine) running.value = null
            }
        }
        job = mine
        mine.start()
    }

    fun stop() {
        job?.cancel()
        job = null
        running.value = null
    }

    /** Only distinct artist names go to MusicBrainz. */
    private suspend fun fetch(context: Context, credits: List<String>, progress: (Int, Int) -> Unit) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                loadLocked(context)
                val artists = credits.map(::primary).filter(String::isNotBlank).distinctBy(::key)
                    .filter { key(it) !in cache.value }
                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                progress(0, artists.size)
                var done = 0
                for (batch in artists.chunked(5)) {
                    if (!OfflineStore.isOnline(context)) throw IOException("No connection")
                    // An artist MusicBrainz did not find is not kept: the next lookup tries it again,
                    // instead of it staying in "no genre" for good.
                    val found = fetchBatch(batch).filterValues { it != null }.mapValues { it.value.orEmpty() }
                    if (found.isNotEmpty()) {
                        prefs.edit().apply { found.forEach { (name, genres) -> putStringSet(name, genres.toSet()) } }.apply()
                        cache.value += found
                    }
                    done += batch.size
                    progress(done, artists.size)
                }
            }
        }

    private suspend fun fetchBatch(artists: List<String>): Map<String, List<String>?> {
        val query = artists.joinToString(" OR ") { name ->
            val escaped = name.replace("\\", "\\\\").replace("\"", "\\\"")
            // Aliases too: the name a streaming service shows is often not MusicBrainz's main one
            // (米津玄師 / Kenshi Yonezu, Cyrillic and Latin spellings).
            "(artist:\"$escaped\" OR alias:\"$escaped\")"
        }
        val url = URL.toHttpUrl().newBuilder().addQueryParameter("fmt", "json")
            .addQueryParameter("limit", MAX_RESULTS.toString()).addQueryParameter("query", query).build()
        val request = Request.Builder().url(url)
            .header("User-Agent", "1337Player/2 (https://github.com/everth1337/1337-player)").build()
        val body = search(request, retry = true)
        val results = body.getJSONArray("artists")
        if (body.getInt("count") > results.length() && artists.size > 1) {
            // A truncated search may hide one of several artists: each half on its own. A single
            // artist is read from the page as it is: results come best match first, and a common
            // name (Drake, Queen, Muse) always has more partial matches than one page holds.
            val mid = artists.size / 2
            return fetchBatch(artists.take(mid)) + fetchBatch(artists.drop(mid))
        }
        return classify(artists, results)
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        // A stopped lookup ends at once instead of waiting out a blocking call.
        cont.invokeOnCancellation { runCatching { cancel() } }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }

    private suspend fun search(request: Request, retry: Boolean): JSONObject {
        delay((nextRequestAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        nextRequestAt = SystemClock.elapsedRealtime() + 1_200L
        val pause = http.newCall(request).await().use { response ->
            if (response.isSuccessful) return JSONObject(response.body.string())
            if (response.code != 503 || !retry) throw IOException("MusicBrainz HTTP ${response.code}")
            val hint = response.header("Retry-After")
            val seconds = if (hint == null) 5L else hint.toLongOrNull()
            if (seconds == null || seconds > 30L) throw IOException("MusicBrainz asked to retry later")
            seconds.coerceAtLeast(5L) * 1_000L
        }
        delay(pause)
        return search(request, retry = false)
    }

    private fun tagVotes(artist: JSONObject): List<Pair<String, Int>> {
        val tags = artist.optJSONArray("tags") ?: return emptyList()
        return (0 until tags.length()).mapNotNull { index ->
            val tag = tags.optJSONObject(index) ?: return@mapNotNull null
            val genre = families[key(tag.optString("name"))] ?: return@mapNotNull null
            val count = tag.optInt("count")
            if (count > 0) genre to count else null
        }
    }

    private fun names(artist: JSONObject): Set<String> {
        val aliases = artist.optJSONArray("aliases")
        return (listOf(artist.optString("name"), artist.optString("sort-name")) +
            (0 until (aliases?.length() ?: 0)).mapNotNull { aliases?.optJSONObject(it)?.optString("name") })
            .filter(String::isNotBlank).map(::key).toSet()
    }

    /**
     * The genres of each of [artists] found in [results] by its name or an alias; null for an artist
     * not found (not kept, so it is looked up again later). Several artists of the same name: the one
     * best known (most tag votes), as the library almost always means the famous one.
     */
    internal fun classify(artists: List<String>, results: JSONArray): Map<String, List<String>?> {
        val candidates = (0 until results.length()).mapNotNull(results::optJSONObject)
            .filter { it.optString("id").isNotBlank() }
            .distinctBy { it.optString("id") }
        return artists.associate { name ->
            val matching = candidates.filter { key(name) in names(it) }
            val best = matching.maxByOrNull { artist -> tagVotes(artist).sumOf { it.second } }
                ?: return@associate key(name) to null
            key(name) to tagVotes(best).groupingBy { it.first }.fold(0) { total, vote -> total + vote.second }
                .entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .take(3).map { it.key }
        }
    }
}
