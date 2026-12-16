package me.kavishdevar.librepods.flow.asr.network

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Minimal WebSocket abstraction so streaming ASR clients can be tested deterministically in JVM unit tests
 * while using a zero-dependency RFC 6455 TLS implementation on Android.
 */
interface FlowWebSocket {
    fun sendText(text: String): Boolean
    fun close(code: Int = 1000, reason: String = "normal")
}

interface FlowWebSocketListener {
    fun onOpen(ws: FlowWebSocket)
    fun onText(ws: FlowWebSocket, text: String)
    fun onClosed(ws: FlowWebSocket, code: Int, reason: String)
    fun onFailure(ws: FlowWebSocket, error: Throwable, httpStatus: Int? = null)
}

interface FlowWebSocketFactory {
    fun connect(
        url: String,
        headers: Map<String, String>,
        listener: FlowWebSocketListener,
    ): FlowWebSocket
}

/**
 * Self-contained RFC 6455 WebSocket client over TLS (`wss://`) or plain TCP (`ws://` for tests).
 * Supports custom auth headers (keeping API keys out of URL query strings), fragmented messages,
 * client frame masking, ping/pong keepalive, and clean close handshakes.
 */
class Rfc6455WebSocketFactory(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 0,
) : FlowWebSocketFactory {

    override fun connect(
        url: String,
        headers: Map<String, String>,
        listener: FlowWebSocketListener,
    ): FlowWebSocket {
        val ws = Rfc6455WebSocket(url, headers, listener, connectTimeoutMs, readTimeoutMs)
        ws.start()
        return ws
    }
}

private class Rfc6455WebSocket(
    private val url: String,
    private val headers: Map<String, String>,
    private val listener: FlowWebSocketListener,
    private val connectTimeoutMs: Int,
    private val readTimeoutMs: Int,
) : FlowWebSocket {

    private val random = SecureRandom()
    private val writeLock = Any()
    private val closed = AtomicBoolean(false)
    @Volatile private var socket: Socket? = null
    @Volatile private var outStream: BufferedOutputStream? = null

    fun start() {
        Thread({
            try {
                openAndReadLoop()
            } catch (t: Throwable) {
                if (closed.compareAndSet(false, true)) {
                    closeSocketQuietly()
                    val status = (t as? HttpUpgradeException)?.statusCode
                    listener.onFailure(this, t, status)
                }
            }
        }, "flow-ws-reader").apply { isDaemon = true }.start()
    }

    override fun sendText(text: String): Boolean {
        if (closed.get()) return false
        return runCatching {
            sendFrame(OPCODE_TEXT, text.toByteArray(Charsets.UTF_8))
            true
        }.getOrDefault(false)
    }

    override fun close(code: Int, reason: String) {
        if (!closed.compareAndSet(false, true)) return
        val payload = ByteArrayOutputStream().apply {
            write((code ushr 8) and 0xFF)
            write(code and 0xFF)
            write(reason.toByteArray(Charsets.UTF_8).take(123).toByteArray())
        }.toByteArray()
        runCatching { sendFrame(OPCODE_CLOSE, payload) }
        closeSocketQuietly()
    }

    private fun openAndReadLoop() {
        val uri = URI(url)
        val secure = uri.scheme.equals("wss", ignoreCase = true)
        val host = uri.host ?: throw IOException("Missing host in WebSocket URL")
        val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
        val path = buildString {
            append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
            uri.rawQuery?.takeIf { it.isNotEmpty() }?.let { append('?').append(it) }
        }

        val rawSocket: Socket = if (secure) {
            val ssl = SSLSocketFactory.getDefault().createSocket() as SSLSocket
            val params = ssl.sslParameters
            params.serverNames = listOf(SNIHostName(host))
            params.endpointIdentificationAlgorithm = "HTTPS"
            ssl.sslParameters = params
            ssl.connect(InetSocketAddress(host, port), connectTimeoutMs)
            ssl.startHandshake()
            ssl
        } else {
            Socket().apply { connect(InetSocketAddress(host, port), connectTimeoutMs) }
        }
        rawSocket.tcpNoDelay = true
        if (readTimeoutMs > 0) rawSocket.soTimeout = readTimeoutMs
        socket = rawSocket

        val input = DataInputStream(BufferedInputStream(rawSocket.getInputStream(), 16 * 1024))
        val output = BufferedOutputStream(rawSocket.getOutputStream(), 16 * 1024)
        outStream = output

        val keyBytes = ByteArray(16).also { random.nextBytes(it) }
        val wsKey = Base64.getEncoder().encodeToString(keyBytes)
        val hostHeader = if ((secure && port == 443) || (!secure && port == 80)) host else "$host:$port"

        val req = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            for ((k, v) in headers) {
                append(k).append(": ").append(v).append("\r\n")
            }
            append("\r\n")
        }
        synchronized(writeLock) {
            output.write(req.toByteArray(Charsets.US_ASCII))
            output.flush()
        }

        val statusLine = readAsciiLine(input) ?: throw EOFException("Empty HTTP upgrade response")
        val statusParts = statusLine.split(" ", limit = 3)
        val statusCode = statusParts.getOrNull(1)?.toIntOrNull() ?: 0
        val responseHeaders = mutableMapOf<String, String>()
        while (true) {
            val line = readAsciiLine(input) ?: throw EOFException("Truncated HTTP upgrade headers")
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                responseHeaders[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
        }
        if (statusCode != 101) {
            throw HttpUpgradeException(statusCode, "WebSocket upgrade rejected: $statusLine")
        }
        val expectedAccept = computeAccept(wsKey)
        val actualAccept = responseHeaders["sec-websocket-accept"]
        if (actualAccept != expectedAccept) {
            throw IOException("Invalid Sec-WebSocket-Accept header")
        }

        listener.onOpen(this)

        val fragmentBuf = ByteArrayOutputStream()
        var fragmentOpcode = -1

        while (!closed.get()) {
            val b0 = try {
                input.readUnsignedByte()
            } catch (_: EOFException) {
                if (closed.compareAndSet(false, true)) {
                    listener.onClosed(this, 1006, "EOF")
                }
                return
            }
            val b1 = input.readUnsignedByte()
            val fin = (b0 and 0x80) != 0
            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var length = (b1 and 0x7F).toLong()
            when (length) {
                126L -> length = input.readUnsignedShort().toLong()
                127L -> length = input.readLong()
            }
            if (length < 0L || length > MAX_FRAME_BYTES) {
                throw IOException("WebSocket frame too large: $length bytes")
            }
            val maskKey = if (masked) ByteArray(4).also { input.readFully(it) } else null
            val payload = ByteArray(length.toInt())
            if (payload.isNotEmpty()) input.readFully(payload)
            if (maskKey != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor maskKey[i and 3].toInt()).toByte()
                }
            }

            when (opcode) {
                OPCODE_PING -> runCatching { sendFrame(OPCODE_PONG, payload) }
                OPCODE_PONG -> Unit
                OPCODE_CLOSE -> {
                    val closeCode = if (payload.size >= 2) {
                        ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
                    } else 1000
                    val closeReason = if (payload.size > 2) {
                        String(payload, 2, payload.size - 2, Charsets.UTF_8)
                    } else ""
                    if (closed.compareAndSet(false, true)) {
                        runCatching { sendFrame(OPCODE_CLOSE, payload) }
                        closeSocketQuietly()
                        listener.onClosed(this, closeCode, closeReason)
                    }
                    return
                }
                OPCODE_TEXT, OPCODE_BINARY -> {
                    if (fin) {
                        if (opcode == OPCODE_TEXT || opcode == OPCODE_BINARY) {
                            listener.onText(this, String(payload, Charsets.UTF_8))
                        }
                    } else {
                        fragmentBuf.reset()
                        fragmentBuf.write(payload)
                        fragmentOpcode = opcode
                    }
                }
                OPCODE_CONTINUATION -> {
                    if (fragmentOpcode != -1) {
                        fragmentBuf.write(payload)
                        if (fin) {
                            val combined = fragmentBuf.toByteArray()
                            fragmentBuf.reset()
                            fragmentOpcode = -1
                            listener.onText(this, String(combined, Charsets.UTF_8))
                        }
                    }
                }
            }
        }
    }

    private fun sendFrame(opcode: Int, payload: ByteArray) {
        val out = outStream ?: throw IOException("WebSocket not connected")
        val mask = ByteArray(4).also { random.nextBytes(it) }
        synchronized(writeLock) {
            out.write(0x80 or (opcode and 0x0F))
            val len = payload.size
            when {
                len < 126 -> out.write(0x80 or len)
                len <= 65_535 -> {
                    out.write(0x80 or 126)
                    out.write((len ushr 8) and 0xFF)
                    out.write(len and 0xFF)
                }
                else -> {
                    out.write(0x80 or 127)
                    val l = len.toLong()
                    for (shift in 56 downTo 0 step 8) {
                        out.write(((l ushr shift) and 0xFFL).toInt())
                    }
                }
            }
            out.write(mask)
            val masked = ByteArray(len)
            for (i in 0 until len) {
                masked[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            }
            out.write(masked)
            out.flush()
        }
    }

    private fun readAsciiLine(input: DataInputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString(Charsets.US_ASCII.name())
            if (b == '\n'.code) {
                val bytes = buf.toByteArray()
                val end = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                return String(bytes, 0, end, Charsets.US_ASCII)
            }
            buf.write(b)
            if (buf.size() > 8_192) throw IOException("HTTP header line too long")
        }
    }

    private fun computeAccept(wsKey: String): String {
        val sha1 = MessageDigest.getInstance("SHA-1")
            .digest((wsKey + RFC6455_GUID).toByteArray(Charsets.US_ASCII))
        return Base64.getEncoder().encodeToString(sha1)
    }

    private fun closeSocketQuietly() {
        runCatching { outStream?.close() }
        runCatching { socket?.close() }
        outStream = null
        socket = null
    }

    private class HttpUpgradeException(val statusCode: Int, message: String) : IOException(message)

    private companion object {
        const val RFC6455_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        const val OPCODE_CONTINUATION = 0x0
        const val OPCODE_TEXT = 0x1
        const val OPCODE_BINARY = 0x2
        const val OPCODE_CLOSE = 0x8
        const val OPCODE_PING = 0x9
        const val OPCODE_PONG = 0xA
        const val MAX_FRAME_BYTES = 16L * 1024L * 1024L
    }
}
