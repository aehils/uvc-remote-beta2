package com.expiation.reemanremote

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.util.Random

/**
 * The phone's side of `WS /v1/stream`: the framing ([Ws]), the client against a socket that
 * answers as the Robot Controller does, and [DriveController] taking its state from the stream,
 * with `GET /v1/state` only while nothing fresh comes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentStreamTest {

    // ---- framing

    @Test fun base64MatchesTheJavaOne() {
        val r = kotlin.random.Random(7)
        for (n in 0..40) {
            val b = r.nextBytes(n)
            assertEquals("length $n", java.util.Base64.getEncoder().encodeToString(b), Ws.base64(b))
        }
    }

    @Test fun acceptKeyFromTheRfc() {
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", Ws.accept("dGhlIHNhbXBsZSBub25jZQ=="))
    }

    @Test fun ourFramesAreMaskedAsTheRfcShows() {
        val rfc = byteArrayOf(0x81.toByte(), 0x85.toByte(), 0x37, 0xfa.toByte(), 0x21, 0x3d, 0x7f, 0x9f.toByte(), 0x4d, 0x51, 0x58)
        assertArrayEquals(rfc, Ws.encode(Ws.TEXT, "Hello".toByteArray(), byteArrayOf(0x37, 0xfa.toByte(), 0x21, 0x3d)))
        for (n in listOf(0, 125, 126, 65_535, 65_536)) {
            val text = "x".repeat(n)
            assertEquals("length $n", text, Ws.readMessage(ByteArrayInputStream(Ws.encode(Ws.TEXT, text.toByteArray()))) { _, _ -> })
        }
    }

    @Test fun theRobotsFramesAreReadFragmentsJoinedAndPingsAnswered() {
        val bytes = plain(Ws.TEXT, "{\"api\":", fin = false) + plain(Ws.PING, "p") + plain(Ws.CONT, "1}") + plain(Ws.TEXT, "{}")
        val input = ByteArrayInputStream(bytes)
        val controls = ArrayList<Int>()
        assertEquals("{\"api\":1}", Ws.readMessage(input) { op, _ -> controls += op })
        assertEquals(listOf(Ws.PING), controls)
        assertEquals("{}", Ws.readMessage(input) { _, _ -> })
        assertNull("close ends it", Ws.readMessage(ByteArrayInputStream(plain(Ws.CLOSE, ""))) { _, _ -> })
        try { Ws.readMessage(ByteArrayInputStream(plain(Ws.CONT, "x"))) { _, _ -> }; fail() } catch (_: IOException) {}
        try { Ws.readMessage(ByteArrayInputStream(byteArrayOf(0x81.toByte()))) { _, _ -> }; fail() } catch (_: IOException) {}
    }

    @Test fun anUpgradeIsCheckedAndTheTokenGoesWithIt() {
        val req = Ws.upgradeRequest("192.168.0.5:8765", "k", "tok")
        assertTrue(req.startsWith("GET /v1/stream HTTP/1.1\r\n"))
        assertTrue(req.contains("Authorization: Bearer tok\r\n"))
        assertFalse(Ws.upgradeRequest("192.168.0.5:8765", "k", null).contains("Authorization"))
        val key = "dGhlIHNhbXBsZSBub25jZQ=="
        Ws.checkUpgrade("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nSec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=\r\n\r\n", key)
        try { Ws.checkUpgrade("HTTP/1.1 426 Upgrade Required\r\n\r\n", key); fail() } catch (_: IOException) {}
        try { Ws.checkUpgrade("HTTP/1.1 101 Switching Protocols\r\nSec-WebSocket-Accept: wrong\r\n\r\n", key); fail() } catch (_: IOException) {}
    }

    // ---- the client, against a socket that answers as the Robot Controller does

    @Test fun theClientReadsPushedStatesAndAnswersPings() {
        ServerSocket(0).use { server ->
            var heard = ""
            val pong = java.util.concurrent.CountDownLatch(1)
            val robot = Thread {
                server.accept().use { s ->
                    val input = BufferedInputStream(s.getInputStream())
                    val head = Ws.readHead(input)
                    heard = head
                    val key = head.split("\r\n").first { it.startsWith("Sec-WebSocket-Key:") }.substringAfter(':').trim()
                    val out = s.getOutputStream()
                    out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${Ws.accept(key)}\r\n\r\n".toByteArray())
                    for (i in 1..3) { out.write(plain(Ws.TEXT, "{\"n\":$i}")); out.flush(); Thread.sleep(50) }
                    out.write(plain(Ws.PING, "hi")); out.flush()
                    // The answer must be a masked pong with the same payload.
                    val b0 = input.read(); val b1 = input.read()
                    val mask = ByteArray(4).also { input.read(it) }
                    val p = ByteArray(b1 and 0x7F).also { input.read(it) }.mapIndexed { i, b -> (b.toInt() xor mask[i % 4].toInt()).toByte() }
                    if (b0 == 0x8A && b1 and 0x80 != 0 && String(p.toByteArray()) == "hi") pong.countDown()
                    Thread.sleep(300)
                }
            }.apply { isDaemon = true; start() }
            val feed = AgentStream.openUnchecked("127.0.0.1:${server.localPort}", "tok", { System.currentTimeMillis() })
            val until = System.currentTimeMillis() + 3_000
            while (feed.latest?.json != "{\"n\":3}" && System.currentTimeMillis() < until) Thread.sleep(20)
            assertEquals("{\"n\":3}", feed.latest?.json)
            assertTrue("pong", pong.await(3, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue("token sent with the upgrade", heard.contains("Authorization: Bearer tok"))
            robot.join(3_000)
            val gone = System.currentTimeMillis() + 3_000
            while (feed.isOpen && System.currentTimeMillis() < gone) Thread.sleep(20)
            assertFalse("closed when the robot hangs up", feed.isOpen)
            feed.close()
        }
    }

    @Test fun closingSaysGoodbyeToTheRobot() {
        ServerSocket(0).use { server ->
            val goodbye = java.util.concurrent.CountDownLatch(1)
            Thread {
                server.accept().use { s ->
                    val input = BufferedInputStream(s.getInputStream())
                    val key = Ws.readHead(input).split("\r\n").first { it.startsWith("Sec-WebSocket-Key:") }.substringAfter(':').trim()
                    val out = s.getOutputStream()
                    out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${Ws.accept(key)}\r\n\r\n".toByteArray())
                    out.write(plain(Ws.TEXT, "{}")); out.flush()
                    // A masked close frame, code 1000.
                    val b0 = input.read(); val b1 = input.read()
                    val mask = ByteArray(4).also { input.read(it) }
                    val p = ByteArray(b1 and 0x7F).also { input.read(it) }.mapIndexed { i, b -> (b.toInt() xor mask[i % 4].toInt()) and 0xFF }
                    if (b0 == 0x88 && b1 and 0x80 != 0 && p == listOf(0x03, 0xE8)) goodbye.countDown()
                }
            }.apply { isDaemon = true; start() }
            val feed = AgentStream.openUnchecked("127.0.0.1:${server.localPort}", null, { System.currentTimeMillis() })
            val until = System.currentTimeMillis() + 3_000
            while (feed.latest == null && System.currentTimeMillis() < until) Thread.sleep(20)
            assertNotNull(feed.latest)
            feed.close()
            assertFalse("ended at once", feed.isOpen)
            assertTrue("the robot was told", goodbye.await(3, java.util.concurrent.TimeUnit.SECONDS))
        }
    }

    /**
     * Not part of the normal run (skipped without AGENT_URL): the client against the agent repository's
     * own server, to check the two sides of the handshake and framing agree.
     *
     *   (agent repo)  AGENT_REQUIRE_PAIRING=0 ./gradlew -q :core:fakeAgent
     *   (this repo)   AGENT_URL=127.0.0.1:8765 ./gradlew testDebugUnitTest --tests '*AgentStreamTest*'
     */
    @Test fun theAgentsOwnServerStreamsToThisClient() {
        val address = System.getenv("AGENT_URL")
        org.junit.Assume.assumeTrue("AGENT_URL not set", address != null)
        val feed = AgentStream.openUnchecked(address!!, null, { System.currentTimeMillis() })
        try {
            val seen = HashSet<String>()
            val until = System.currentTimeMillis() + 3_000
            while (System.currentTimeMillis() < until) { feed.latest?.let { seen += it.json }; Thread.sleep(50) }
            val status = RobotAgent.parseState(feed.latest!!.json)
            assertNotNull("a state the phone can read", status)
            assertTrue("pushed again and again, got ${seen.size} different", seen.size >= 3)
            assertTrue(feed.isOpen)
        } finally { feed.close() }
    }

    @Test fun onlyLocalAddressesAreOpened() {
        assertFalse(AgentStream.open("8.8.8.8:8765", null, { 0L }).isOpen)
        assertFalse("loopback isn't the robot's network either", AgentStream.open("127.0.0.1:8765", null, { 0L }).isOpen)
    }

    // ---- DriveController: state from the stream, the poll as the fallback

    /** A stream pushing [robot]'s agent state with the voice volume set to [marker], while [pushing]. */
    private class FeedFake(private val robot: FakeRobot, private val clock: () -> Long, val marker: Int) : AgentFeed {
        @Volatile var pushing = true
        var opened = 0
        private var last: AgentFeed.Pushed? = null
        override val latest: AgentFeed.Pushed?
            get() {
                if (pushing) {
                    val o = JSONObject(robot.handle("GET", RobotAgent.STATE_PATH, null)!!.body)
                    o.put("voice", (o.optJSONObject("voice") ?: JSONObject()).put("volume", marker))
                    last = AgentFeed.Pushed(o.toString(), clock())
                }
                return last
            }
        override val isOpen = true
        override fun close() = Unit
    }

    private fun TestScope.live(robot: FakeRobot, at: String, feed: FeedFake): DriveController {
        val c = DriveController(
            backgroundScope, RobotApi.demo(robot), FakeRobot(), demo = false, now = { testScheduler.currentTime },
            phoneId = "phone-test",
            agentSearch = { _, _, _ -> FoundAgent(at, RobotAgent.parseInfo(robot.handle("GET", RobotAgent.INFO_PATH, null)!!.body)!!) },
            agentApi = { a -> RobotApi.demo(if (a == at) robot else FakeRobot().apply { isOffline = true }) },
            agentStream = { address, _, _ -> assertEquals(at, address); feed.opened++; feed },
        )
        c.setUvSettings(UvSettings(minutes = 1, delaySeconds = 15))
        c.resume()
        return c
    }

    private fun TestScope.waitFor(c: DriveController, maxMs: Long = 120_000, cond: (RemoteState) -> Boolean) {
        val start = currentTime
        while (!cond(c.state.value)) {
            check(currentTime - start < maxMs) { "timed out\n" + c.state.value.log.joinToString("\n") }
            advanceTimeBy(50)
        }
    }

    @Test fun theStateComesFromTheStreamAndThePollTakesOverWhenItGoesQuiet() = runTest {
        val robot = FakeRobot({ testScheduler.currentTime * 1_000_000 }, Random(1), realistic = true, withAgent = true)
        val at = "192.0.2.61:8765"
        val feed = FeedFake(robot, { testScheduler.currentTime }, marker = 42)
        val c = live(robot, at, feed)
        waitFor(c, maxMs = 15_000) { it.agent?.status?.voiceVolume == 42 }
        assertEquals("one stream, kept open", 1, feed.opened)
        // The stream stops pushing: within about a second the phone asks for the state itself.
        feed.pushing = false
        waitFor(c, maxMs = 2_500) { it.agent?.status != null && it.agent.status.voiceVolume != 42 }
        assertTrue("still reachable: the poll answered", c.state.value.agent!!.reachable)
        feed.pushing = true
        waitFor(c, maxMs = 1_000) { it.agent?.status?.voiceVolume == 42 }
    }

    @Test fun aRunCountsDownLightsAndEndsOnStateFromTheStream() = runTest {
        val robot = FakeRobot({ testScheduler.currentTime * 1_000_000 }, Random(1), realistic = true, withAgent = true)
        val at = "192.0.2.62:8765"
        val feed = FeedFake(robot, { testScheduler.currentTime }, marker = 55)
        val c = live(robot, at, feed)
        waitFor(c, maxMs = 15_000) { it.canDisinfect && it.agent?.status?.voiceVolume == 55 }
        c.startDisinfection()
        waitFor(c) { it.uv is Uv.Countdown && it.uvByAgent }
        waitFor(c) { it.uv is Uv.On }
        assertTrue(robot.isUvOn)
        waitFor(c) { it.uv == null }
        assertFalse(robot.isUvOn)
        assertNotNull(c.state.value.log.firstOrNull { "done: UV lamps off" in it })
    }

    private fun plain(opcode: Int, text: String, fin: Boolean = true): ByteArray {
        val p = text.toByteArray()
        val out = ByteArrayOutputStream()
        out.write((if (fin) 0x80 else 0) or opcode)
        out.write(p.size)
        out.write(p)
        return out.toByteArray()
    }
}
