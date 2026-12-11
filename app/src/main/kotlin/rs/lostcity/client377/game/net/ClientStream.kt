package rs.lostcity.client377.game.net

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/**
 * Game/login socket over WebSocket (port of `io/ClientStream.ts` semantics):
 * each WS message is raw stream bytes; reads block until data arrives.
 * Deviation: OkHttp callbacks replace the browser `WebSocketReader` queue —
 * `readByte`/`readBytes` mirror the TS blocking behaviour (30 s timeout), and
 * close/timeout surfaces as [ClosedException] where TS `throw socket`s.
 */
class ClientStream private constructor(private val socket: WebSocket) {

    class ClosedException(message: String = "socket closed") : RuntimeException(message)

    private val queue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var closed = false
    private var leftover: ByteArray? = null
    private var leftoverPos = 0
    private var availableCount = 0

    val available: Int get() = availableCount

    fun write(src: ByteArray, len: Int) {
        if (closed) return
        if (len >= WRITE_LIMIT - 100) throw ClosedException("write too large: $len")
        val ok = socket.send(src.toByteString(0, len))
        if (!ok) throw ClosedException("send failed")
    }

    /** One unsigned byte, blocking; -1 once the socket is closed and drained. */
    fun readByte(): Int {
        while (true) {
            val cur = leftover
            if (cur != null && leftoverPos < cur.size) {
                availableCount--
                return cur[leftoverPos++].toInt() and 0xff
            }
            if (closed) return -1
            val next = queue.poll(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS) ?: throw ClosedException("read timeout")
            leftover = next
            leftoverPos = 0
        }
    }

    fun readBytes(dst: ByteArray, off: Int, len: Int) {
        var remaining = len
        var dstPos = off
        while (remaining > 0) {
            val cur = leftover
            if (cur != null && leftoverPos < cur.size) {
                val count = minOf(remaining, cur.size - leftoverPos)
                System.arraycopy(cur, leftoverPos, dst, dstPos, count)
                leftoverPos += count
                dstPos += count
                remaining -= count
                availableCount -= count
                continue
            }
            if (closed) throw ClosedException()
            val next = queue.poll(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS) ?: throw ClosedException("read timeout")
            leftover = next
            leftoverPos = 0
        }
    }

    fun close() {
        closed = true
        socket.close(1000, null)
    }

    private fun onBytes(bytes: ByteArray) {
        availableCount += bytes.size
        queue.put(bytes)
    }

    private fun onRemoteClose() {
        closed = true
    }

    companion object {
        private const val READ_TIMEOUT_MS = 10_000L // v0.31.13: the engine writes *something* to a live session every 300 ms cycle; 30 s let a stalled connection sit as a dead zombie (frozen taps) half a minute before the watchdog even spoke (user report "flicker + character won't move")
        private const val WRITE_LIMIT = 5_000

        /** Opens `ws://host` with the `binary` subprotocol (TS `openSocket`). */
        fun open(host: String, secured: Boolean = false): ClientStream {
            val client = OkHttpClient.Builder()
                .readTimeout(0, TimeUnit.MILLISECONDS)
                // v0.31.13: WS-level keepalive. A WiFi/Doze TCP blackhole
                // used to surface only as a 30 s mid-packet read timeout
                // (cycle loop frozen, taps dead); pings fail fast (~20 s)
                // and the shell reports the loss instead of hanging.
                .pingInterval(10, TimeUnit.SECONDS)
                .build()
            val scheme = if (secured) "wss" else "ws"
            val request = Request.Builder().url("$scheme://$host").header("Sec-WebSocket-Protocol", "binary").build()

            val holder = arrayOfNulls<ClientStream>(1)
            val opened = CountDownLatch(1)
            var failure: Throwable? = null
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened.countDown()
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    holder[0]?.onBytes(bytes.toByteArray())
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    holder[0]?.onRemoteClose()
                    opened.countDown()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    holder[0]?.onRemoteClose()
                    failure = t
                    opened.countDown()
                }
            }
            val socket = client.newWebSocket(request, listener)
            val stream = ClientStream(socket)
            holder[0] = stream
            if (!opened.await(30, TimeUnit.SECONDS)) {
                socket.cancel()
                throw ClosedException("open timeout")
            }
            failure?.let { throw ClosedException("open failed: ${it.message}") }
            return stream
        }
    }
}
