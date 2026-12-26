package app.myspoti.spotify

import app.myspoti.spotify.bridge.AdBlock
import app.myspoti.spotify.bridge.Bridge
import app.myspoti.spotify.bridge.BridgeHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/** The page put to sleep on a paused song: the song stays on the screens, and nothing plays before the user asks. */
class ParkTest {
    private class FakeHost : BridgeHost {
        override val messages = MutableSharedFlow<String>(extraBufferCapacity = 64)
        val calls = CopyOnWriteArrayList<Pair<String, String>>()
        override suspend fun evaluate(script: String) {
            val m = Regex("""Myspoti\.call\((\d+), "([^"]+)", (.*)\)\.catch""", RegexOption.DOT_MATCHES_ALL).find(script) ?: return
            calls += m.groupValues[2] to m.groupValues[3]
            messages.emit("""{"type":"result","id":${m.groupValues[1]},"ok":true,"value":null}""")
        }
    }

    private lateinit var scope: CoroutineScope
    private lateinit var host: FakeHost
    private lateinit var bridge: Bridge
    private lateinit var player: SpotifyPlayer

    private fun state(name: String?, paused: Boolean, at: Long = 0) = if (name == null) """{"type":"state","state":null}""" else
        """{"type":"state","state":{"track":{"kind":"track","uri":"spotify:track:$name","uid":"u$name","name":"$name","durationMs":200000},
            |"contextUri":"spotify:playlist:C","next":null,"isPaused":$paused,"isBuffering":false,"positionMs":$at,
            |"timestamp":${System.currentTimeMillis()},"restrictions":{}}}""".trimMargin()

    private fun waitFor(what: String, ms: Long = 6_000, cond: () -> Boolean) = runBlocking {
        val end = System.currentTimeMillis() + ms
        while (!cond()) { check(System.currentTimeMillis() < end) { "timed out: $what; calls ${host.calls}" }; delay(20) }
    }

    private fun plays() = host.calls.filter { it.first == "player.play" || it.first == "player.resume" }

    @BeforeEach fun up() = runBlocking {
        AdBlock.ahead.value = null
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        host = FakeHost(); bridge = Bridge(host, scope); player = SpotifyPlayer(bridge, scope)
        waitFor("bridge listening") { host.messages.subscriptionCount.value > 0 }
        host.messages.emit("""{"type":"ready"}""")
        host.messages.emit(state("A", paused = true, at = 60_000))
        waitFor("song shown") { player.state.value?.item?.name == "A" }
        // Asleep, then a new page that comes up empty.
        player.park()
        bridge.pageGone()
        host.messages.emit("""{"type":"ready"}""")
        host.messages.emit(state(null, paused = true))
        delay(300)
    }

    @AfterEach fun down() { AdBlock.ahead.value = null; scope.cancel() }

    @Test fun `the paused song stays and nothing plays`() = runBlocking {
        delay(1_500)
        assertEquals("A", player.state.value?.item?.name)
        assertTrue(player.state.value!!.isPaused)
        assertTrue(plays().isEmpty(), "played by itself: ${host.calls}")
    }

    @Test fun `play goes on with the same song of its list`() = runBlocking {
        scope.launch { player.resume() }
        waitFor("the song asked for again", ms = 20_000) { host.calls.any { it.first == "player.play" } }
        val args = host.calls.first { it.first == "player.play" }.second
        assertTrue("spotify:playlist:C" in args && "spotify:track:A" in args, args)
    }

    @Test fun `a place chosen while asleep is kept`() = runBlocking {
        player.seek(90_000)
        assertEquals(90_000L, player.state.value?.positionMs)
        assertFalse(host.calls.any { it.first == "player.seek" })
    }

    @Test fun `without the user's leave nothing starts`() = runBlocking {
        player.mayStart = { false }
        scope.launch { player.resume() }
        delay(2_500)
        assertFalse(host.calls.any { it.first == "player.play" }, host.calls.toString())
    }
}
