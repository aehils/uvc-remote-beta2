package com.expiation.reemanremote

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import kotlin.random.Random

/**
 * The Robot Controller's state as it pushes it on `WS /v1/stream` (about 5 times a second), in
 * place of asking with `GET /v1/state` each time. [DriveController] reads [latest] where it used
 * to poll, and polls again whenever nothing fresh has come (see [DriveController.AGENT_STREAM_FRESH_MS]).
 */
interface AgentFeed {
    /** One state as the robot sent it, and when it came (the [DriveController]'s clock). */
    data class Pushed(val json: String, val at: Long)

    /** The newest state pushed; null before the first. */
    val latest: Pushed?

    /** False once the connection ended (or never opened): open another to try again. */
    val isOpen: Boolean

    fun close()
}

/**
 * Just enough of RFC 6455 for the Robot Controller's stream: the upgrade (with the pairing token, so
 * the robot gives this phone its own state), text messages, ping/pong and close. No extensions.
 * Our frames are masked, as a client's must be; the robot's never are. One daemon thread per
 * connection reads; [close] ends it.
 */
class AgentStream private constructor(
    private val address: String,
    private val token: String?,
    private val clock: () -> Long,
    private val connectMs: Int,
    private val silentMs: Int,
) : AgentFeed {
    @Volatile override var latest: AgentFeed.Pushed? = null
        private set
    @Volatile override var isOpen: Boolean = true
        private set
    @Volatile private var socket: Socket? = null

    private val reader = Thread({ run() }, "agent-stream").apply { isDaemon = true }

    /**
     * Ends the stream at once ([isOpen] false); the goodbye (close 1000) and the socket's close happen on
     * a thread of their own. [DriveController] calls this on the main thread, where Android refuses
     * socket writes: written there, the goodbye was silently never sent.
     */
    override fun close() {
        isOpen = false
        val s = socket ?: return
        Thread({
            runCatching { synchronized(s) { s.getOutputStream().write(Ws.encode(Ws.CLOSE, byteArrayOf(0x03, 0xE8.toByte()))) } }
            runCatching { s.close() }
        }, "agent-stream-close").apply { isDaemon = true }.start()
    }

    private fun run() {
        try {
            val host = address.substringBefore(':')
            val port = address.substringAfter(':', "").toIntOrNull() ?: RobotAgent.PORT
            val s = Socket()
            socket = s
            if (!isOpen) return
            s.connect(InetSocketAddress(host, port), connectMs)
            // The robot pings every 2 s and sends state 5 times a second: silence this long is a dead link.
            s.soTimeout = silentMs
            val out = s.getOutputStream()
            val input = BufferedInputStream(s.getInputStream())
            val key = Ws.base64(Random.nextBytes(16))
            out.write(Ws.upgradeRequest(address, key, token).toByteArray(Charsets.ISO_8859_1))
            out.flush()
            Ws.checkUpgrade(Ws.readHead(input), key)
            while (isOpen) {
                val text = Ws.readMessage(input) { opcode, payload ->
                    when (opcode) {
                        Ws.PING -> synchronized(s) { out.write(Ws.encode(Ws.PONG, payload)); out.flush() }
                        Ws.CLOSE -> runCatching { synchronized(s) { out.write(Ws.encode(Ws.CLOSE, payload.take(2).toByteArray())); out.flush() } }
                    }
                } ?: break
                latest = AgentFeed.Pushed(text, clock())
            }
        } catch (_: Exception) {
            // Refused, dropped, timed out or garbled: the poll takes over until a new stream opens.
        } finally {
            isOpen = false
            socket?.let { runCatching { it.close() } }
        }
    }

    companion object {
        /** Opens the stream to the Robot Controller at [address] ("ip:port") in the background; never blocks. */
        fun open(address: String, token: String?, clock: () -> Long, connectMs: Int = 1_500, silentMs: Int = 5_000): AgentFeed {
            if (!RobotApi.isLocalAddress(address)) return Closed
            return openUnchecked(address, token, clock, connectMs, silentMs)
        }

        /** [open] without the local-network check: tests, on 127.0.0.1. */
        internal fun openUnchecked(address: String, token: String?, clock: () -> Long, connectMs: Int = 1_500, silentMs: Int = 5_000): AgentFeed =
            AgentStream(address, token, clock, connectMs, silentMs).also { it.reader.start() }

        private object Closed : AgentFeed {
            override val latest: AgentFeed.Pushed? = null
            override val isOpen = false
            override fun close() = Unit
        }
    }
}

/** RFC 6455 framing for the client side ([AgentStream]). Pure, so the tests can run it on bytes. */
internal object Ws {
    const val CONT = 0x0
    const val TEXT = 0x1
    const val BINARY = 0x2
    const val CLOSE = 0x8
    const val PING = 0x9
    const val PONG = 0xA
    /** A robot state is a few KB; a full routine report inside it stays well under this. */
    const val MAX_MESSAGE = 1 shl 20
    private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

    fun upgradeRequest(address: String, key: String, token: String?): String =
        "GET ${RobotAgent.STREAM_PATH} HTTP/1.1\r\nHost: $address\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n" +
            (token?.let { "Authorization: Bearer $it\r\n" } ?: "") + "\r\n"

    fun accept(key: String): String = base64(MessageDigest.getInstance("SHA-1").digest((key + GUID).toByteArray(Charsets.ISO_8859_1)))

    /** The status line and headers, up to the blank line (at most 8 KB). */
    fun readHead(input: InputStream): String {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) throw EOFException("closed during the upgrade")
            buf.write(b)
            val n = buf.size()
            if (n >= 4) {
                val a = buf.toByteArray()
                if (a[n - 4] == '\r'.code.toByte() && a[n - 3] == '\n'.code.toByte() && a[n - 2] == '\r'.code.toByte() && a[n - 1] == '\n'.code.toByte())
                    return String(a, Charsets.ISO_8859_1)
            }
            if (n > 8_192) throw IOException("upgrade reply too long")
        }
    }

    /** Throws unless [head] is a 101 with the accept value for [key]. */
    fun checkUpgrade(head: String, key: String) {
        val lines = head.split("\r\n")
        val status = lines.first().split(' ').getOrNull(1)
        if (status != "101") throw IOException("stream refused: ${lines.first()}")
        val got = lines.drop(1).firstOrNull { it.startsWith("sec-websocket-accept:", ignoreCase = true) }?.substringAfter(':')?.trim()
        if (got != accept(key)) throw IOException("stream accept key doesn't match")
    }

    /** One frame from us: always masked, as RFC 6455 requires of a client. */
    fun encode(opcode: Int, payload: ByteArray, mask: ByteArray = Random.nextBytes(4)): ByteArray {
        val out = ByteArrayOutputStream(payload.size + 14)
        out.write(0x80 or opcode)
        when {
            payload.size < 126 -> out.write(0x80 or payload.size)
            payload.size <= 0xFFFF -> { out.write(0x80 or 126); out.write(payload.size shr 8); out.write(payload.size and 0xFF) }
            else -> { out.write(0x80 or 127); for (i in 7 downTo 0) out.write(((payload.size.toLong() shr (8 * i)) and 0xFF).toInt()) }
        }
        out.write(mask)
        for (i in payload.indices) out.write(payload[i].toInt() xor mask[i % 4].toInt())
        return out.toByteArray()
    }

    /**
     * The next text message, joined from its fragments, with control frames handed to [onControl] on
     * the way. Null when the robot closed. Throws [IOException] on a broken frame or the end of the input.
     */
    fun readMessage(input: InputStream, onControl: (opcode: Int, payload: ByteArray) -> Unit): String? {
        val msg = ByteArrayOutputStream()
        var inMessage = false
        var isText = false
        while (true) {
            val b0 = byte(input); val b1 = byte(input)
            val fin = b0 and 0x80 != 0
            val opcode = b0 and 0x0F
            if (b0 and 0x70 != 0) throw IOException("reserved bits set")
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) len = ((byte(input) shl 8) or byte(input)).toLong()
            else if (len == 127L) { len = 0; repeat(8) { len = (len shl 8) or byte(input).toLong() } }
            if (len < 0 || len > MAX_MESSAGE) throw IOException("message too big")
            val mask = if (b1 and 0x80 != 0) ByteArray(4).also { fully(input, it) } else null
            val p = ByteArray(len.toInt()).also { fully(input, it) }
            if (mask != null) for (i in p.indices) p[i] = (p[i].toInt() xor mask[i % 4].toInt()).toByte()
            when (opcode) {
                CLOSE -> { onControl(opcode, p); return null }
                PING, PONG -> onControl(opcode, p)
                TEXT, BINARY, CONT -> {
                    if (opcode == CONT && !inMessage) throw IOException("continuation with nothing to continue")
                    if (opcode != CONT) { if (inMessage) throw IOException("new message inside a fragmented one"); inMessage = true; isText = opcode == TEXT }
                    msg.write(p)
                    if (msg.size() > MAX_MESSAGE) throw IOException("message too big")
                    if (fin) {
                        if (isText) return msg.toString(Charsets.UTF_8.name())
                        msg.reset(); inMessage = false // binary: nothing of ours, skip it
                    }
                }
                else -> throw IOException("unknown opcode $opcode")
            }
        }
    }

    private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /** Standard Base64 with padding (java.util.Base64 needs Android 8; this app runs on 7). */
    fun base64(bytes: ByteArray): String {
        val sb = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else -1
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else -1
            sb.append(B64[b0 shr 2])
            sb.append(B64[((b0 and 0x03) shl 4) or (if (b1 < 0) 0 else b1 shr 4)])
            sb.append(if (b1 < 0) '=' else B64[((b1 and 0x0F) shl 2) or (if (b2 < 0) 0 else b2 shr 6)])
            sb.append(if (b2 < 0) '=' else B64[b2 and 0x3F])
            i += 3
        }
        return sb.toString()
    }

    private fun byte(input: InputStream): Int { val b = input.read(); if (b < 0) throw EOFException(); return b }
    private fun fully(input: InputStream, into: ByteArray) {
        var got = 0
        while (got < into.size) { val r = input.read(into, got, into.size - got); if (r < 0) throw EOFException(); got += r }
    }
}
