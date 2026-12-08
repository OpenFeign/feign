/*
 * Copyright © 2012 The Feign Authors (feign@commonhaus.dev)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package feign.webflux

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** One frame observed on the wire: [opcode] per RFC 6455 and [payload] as raw bytes. */
class WireFrame(val opcode: Int, val payload: ByteArray) {
    val text: String
        get() = String(payload, Charsets.UTF_8)

    override fun toString(): String = "WireFrame(op=$opcode, ${payload.size}b)"
}

/** Constants for RFC 6455 opcodes. */
object WsOpcode {
    const val TEXT: Int = 0x1
    const val BINARY: Int = 0x2
    const val CLOSE: Int = 0x8
    const val PING: Int = 0x9
    const val PONG: Int = 0xA
}

/**
 * A minimal raw-socket RFC 6455 server for WebSocket testing. It does things a mocking server
 * cannot express: it writes frames one at a time while the session is open, answers pings only
 * when asked to, and observes exactly which frames the client put on the wire and when the client
 * disconnects.
 *
 * The server performs the upgrade handshake itself and records the request headers, so tests can
 * assert what reached the handshake. Server-side frames are written by the tests through
 * [WsTestConnection].
 */
class WebSocketTestServer(private val autoPong: Boolean = true) : AutoCloseable {

    private val serverSocket = ServerSocket(0, 128, InetAddress.getLoopbackAddress())
    private val connections = LinkedBlockingQueue<WsTestConnection>()
    private val liveConnections = ConcurrentLinkedQueue<WsTestConnection>()

    @Volatile private var closed = false

    val port: Int
        get() = serverSocket.localPort

    val baseUrl: String
        get() = "http://127.0.0.1:$port"

    init {
        thread(name = "ws-test-server-accept", isDaemon = true) {
            while (!closed) {
                try {
                    val connection = WsTestConnection(serverSocket.accept(), autoPong)
                    liveConnections.add(connection)
                    connections.put(connection)
                } catch (_: Exception) {
                    return@thread
                }
            }
        }
    }

    /** Blocks until a client completes the TCP connect. */
    fun awaitConnection(timeoutMillis: Long = 5_000): WsTestConnection =
        connections.poll(timeoutMillis, TimeUnit.MILLISECONDS)
            ?: error("No client connected within ${timeoutMillis}ms")

    /** Stops accepting and force-closes every live connection, queued or handed out. */
    override fun close() {
        closed = true
        serverSocket.close()
        liveConnections.forEach { it.forceClose() }
    }
}

/** One accepted client connection: writes server frames and records client frames. */
class WsTestConnection(private val socket: Socket, autoPong: Boolean) : AutoCloseable {

    private val output: OutputStream = socket.getOutputStream()
    private val received = ConcurrentLinkedQueue<WireFrame>()
    private val arrivalQueue = LinkedBlockingQueue<WireFrame>()
    private val closeCodeFromClient = LinkedBlockingQueue<Int>()
    private val clientDisconnect = CompletableFuture<Boolean>()
    private val requestHeaders = CopyOnWriteArrayList<Pair<String, String>>()
    private val writeLock = Any()

    init {
        // complete the upgrade handshake synchronously, before the connection is handed to the
        // test, so that server-side frames can never overtake the 101 response
        val input = socket.getInputStream()
        val request = readRequest(input)
        parseHeaders(request)
        writeUpgradeResponse(request)
        thread(name = "ws-test-server-connection", isDaemon = true) {
            try {
                while (true) {
                    val frame = readFrame(input) ?: break
                    received.add(frame)
                    arrivalQueue.put(frame)
                    when (frame.opcode) {
                        WsOpcode.CLOSE -> closeCodeFromClient.put(closeCode(frame.payload))
                        WsOpcode.PING -> if (autoPong) writePong(frame.payload)
                    }
                }
                clientDisconnect.complete(true)
            } catch (_: Exception) {
                clientDisconnect.complete(true)
            }
        }
    }

    private fun readRequest(input: InputStream): String {
        val builder = StringBuilder()
        val buffer = ByteArray(2048)
        while (!builder.contains("\r\n\r\n")) {
            val n = input.read(buffer)
            if (n == -1) throw EOFException()
            builder.append(String(buffer, 0, n, Charsets.UTF_8))
        }
        return builder.toString()
    }

    private fun parseHeaders(request: String) {
        request.split("\r\n")
            .drop(1)
            .filter { it.contains(':') }
            .forEach { line ->
                val name = line.substringBefore(':').trim()
                val value = line.substringAfter(':').trim()
                requestHeaders.add(name to value)
            }
    }

    private fun writeUpgradeResponse(request: String) {
        val key =
            request.split("\r\n")
                .firstOrNull { it.lowercase().startsWith("sec-websocket-key:") }
                ?.substringAfter(':')
                ?.trim()
                ?: error("no Sec-WebSocket-Key in request")
        val accept =
            Base64.getEncoder()
                .encodeToString(
                    MessageDigest.getInstance("SHA-1")
                        .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII)))
        // Content-Length: 0 is required for reactor-netty to treat the 101 as complete
        val response =
            "HTTP/1.1 101 Switching Protocols\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Content-Length: 0\r\n" +
                "Sec-WebSocket-Accept: $accept\r\n\r\n"
        synchronized(writeLock) {
            output.write(response.toByteArray(Charsets.US_ASCII))
            output.flush()
        }
    }

    /** Header values observed on the handshake request, last value wins. */
    fun header(name: String): String? =
        requestHeaders.lastOrNull { it.first.equals(name, ignoreCase = true) }?.second

    fun receivedFrames(): List<WireFrame> = received.toList()

    fun receivedCount(): Int = received.size

    /** Blocks until the next client frame of any opcode arrives. */
    fun awaitFrame(timeoutMillis: Long = 5_000): WireFrame =
        arrivalQueue.poll(timeoutMillis, TimeUnit.MILLISECONDS)
            ?: error("no frame arrived within ${timeoutMillis}ms; received=${received.toList()}")

    /** Blocks until the client puts a close frame on the wire; null when none arrived. */
    fun awaitCloseCode(timeoutMillis: Long = 5_000): Int? =
        try {
            closeCodeFromClient.poll(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            null
        }

    /** Resolves true when the client closed the TCP connection (EOF or reset). */
    fun awaitClientDisconnect(timeoutMillis: Long = 5_000): Boolean =
        try {
            clientDisconnect.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            false
        }

    fun writeText(text: String) = writeFrame(WsOpcode.TEXT, text.toByteArray(Charsets.UTF_8))

    fun writeBinary(payload: ByteArray) = writeFrame(WsOpcode.BINARY, payload)

    fun writePing(payload: ByteArray = ByteArray(0)) = writeFrame(WsOpcode.PING, payload)

    fun writePong(payload: ByteArray = ByteArray(0)) = writeFrame(WsOpcode.PONG, payload)

    /** Writes a close frame with the given status code; the socket stays open unless [close] follows. */
    fun writeClose(code: Int, reason: String = "") {
        val reasonBytes = reason.toByteArray(Charsets.UTF_8)
        val payload = ByteArray(2 + reasonBytes.size)
        payload[0] = ((code shr 8) and 0xFF).toByte()
        payload[1] = (code and 0xFF).toByte()
        reasonBytes.copyInto(payload, 2)
        writeFrame(WsOpcode.CLOSE, payload)
    }

    /** Closes the TCP connection without a WebSocket close frame, simulating an abrupt peer death. */
    fun abort() {
        try {
            socket.close()
        } catch (_: Exception) {}
    }

    private fun writeFrame(opcode: Int, payload: ByteArray) {
        val header = ByteArrayOutputStream()
        header.write(0x80 or opcode) // FIN + opcode, server frames are never masked
        val length = payload.size
        if (length < 126) {
            header.write(length)
        } else {
            header.write(126)
            header.write((length shr 8) and 0xFF)
            header.write(length and 0xFF)
        }
        synchronized(writeLock) {
            output.write(header.toByteArray())
            output.write(payload)
            output.flush()
        }
    }

    private fun closeCode(payload: ByteArray): Int =
        if (payload.size >= 2) {
            ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
        } else {
            1005 // no status code
        }

    /** Graceful shutdown: closes the socket so the client observes the end of the connection. */
    override fun close() {
        abort()
    }

    internal fun forceClose() = abort()
}

/** Reads one client frame; client-to-server frames are always masked. */
private fun readFrame(input: InputStream): WireFrame? {
    val first = input.read()
    if (first == -1) return null
    val second = input.read()
    if (second == -1) return null
    val masked = (second and 0x80) != 0
    var length = second and 0x7F
    if (length == 126) {
        val high = input.read()
        val low = input.read()
        if (high == -1 || low == -1) throw EOFException()
        length = (high shl 8) or low
    } else if (length == 127) {
        var long = 0L
        repeat(8) {
            val b = input.read()
            if (b == -1) throw EOFException()
            long = (long shl 8) or b.toLong()
        }
        length = long.toInt()
    }
    val mask =
        if (masked) {
            val bytes = ByteArray(4)
            if (input.readNBytes(bytes, 0, 4) != 4) throw EOFException()
            bytes
        } else null
    val payload = ByteArray(length)
    if (length > 0 && input.readNBytes(payload, 0, length) != length) throw EOFException()
    if (mask != null) {
        payload.forEachIndexed { index, byte -> payload[index] = (byte.toInt() xor mask[index % 4].toInt()).toByte() }
    }
    return WireFrame(first and 0x0F, payload)
}
