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
        // Said until it is heard: the player may start listening after the bridge does.
        while (player.state.value?.item?.name != "A") { host.messages.emit(state("A", paused = true, at = 60_000)); delay(50) }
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

    @Test fun `a place chosen after the page woke up is not lost`() = runBlocking {
        host.messages.emit(state("A", paused = true, at = 0))
        waitFor("the page shows the song again") { player.state.value?.positionMs != null }
        delay(200)
        scope.launch { player.seek(120_000) }
        waitFor("the page is moved too") { host.calls.any { it.first == "player.seek" && "120000" in it.second } }
        assertTrue(plays().isEmpty(), "played by itself: ${host.calls}")
    }

    @Test fun `a pause while the song is still being asked for keeps it silent`() = runBlocking {
        scope.launch { player.resume() }
        delay(300)
        player.pause()
        val before = plays().size
        delay(4_000)
        assertEquals(before, plays().size, "started after the pause: ${host.calls}")
    }

    /** A page put to sleep with [names] queued, and woken up empty. */
    private suspend fun sleepWithQueue(vararg names: String) {
        fun item(n: String) = """{"kind":"track","uri":"spotify:track:$n","uid":"u$n","name":"$n","durationMs":200000,"provider":"queue"}"""
        val queue = """{"type":"queue","queue":{"current":null,"queued":[${names.joinToString(",") { item(it) }}],"nextUp":[]}}"""
        host.messages.emit(state("A", paused = true, at = 60_000))
        host.messages.emit(queue)
        waitFor("queue shown") { player.queue.value?.queued?.size == names.size }
        player.park()
        bridge.pageGone()
        host.messages.emit("""{"type":"ready"}""")
        host.messages.emit(state(null, paused = true))
        delay(300)
    }

    /** The page plays what it was asked, with no queue of its own. */
    private suspend fun pagePlays() {
        waitFor("a play sent", ms = 20_000) { host.calls.any { it.first == "player.play" } }
        host.messages.emit(state("B", paused = false))
        host.messages.emit("""{"type":"queue","queue":{"current":null,"queued":[],"nextUp":[]}}""")
    }

    private fun added() = host.calls.filter { it.first == "queue.add" }.joinToString { it.second }

    @Test fun `the queue from before the sleep comes back, without what was taken out since`() = runBlocking {
        sleepWithQueue("Q1", "Q2")
        player.removeFromQueue(player.queue.value!!.queued.take(1))
        scope.launch { player.next() }
        pagePlays()
        waitFor("queued again", ms = 20_000) { "Q2" in added() }
        assertFalse("Q1" in added(), added())
    }

    @Test fun `a queue cleared after the sleep stays empty`() = runBlocking {
        sleepWithQueue("Q1", "Q2")
        player.clearQueue()
        scope.launch { player.next() }
        pagePlays()
        delay(4_000)
        assertEquals("", added())
    }
}
