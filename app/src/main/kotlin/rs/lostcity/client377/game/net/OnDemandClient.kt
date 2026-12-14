package rs.lostcity.client377.game.net

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * On-demand cache service over the world WebSocket. Wire protocol verified
 * against the live `engine-377` world 2026-12-08:
 *  - connect `ws://host:WEB_PORT/` (subprotocol `binary`),
 *  - send `[15]`, server greets with 8 bytes (discarded),
 *  - request `[archive, file >> 8, file, priority]`
 *    (2 = urgent, 1 = normal, 0 = in-game prefetch),
 *  - responses are framed by [OnDemandFraming]; a complete file blob carries
 *    the `[crc:4][version:2-BE]` trailer.
 *
 * Raw WS messages carry the byte stream (no length prefixes), mirroring the
 * 289 client's `ClientStream`/`OnDemandWorker`.
 */
class OnDemandClient(
    private val http: OkHttpClient,
    private val wsUrl: String,
    private val onLog: (String) -> Unit = {},
) {

    class OnDemandException(message: String) : Exception(message)

    private sealed interface Event
    private class Incoming(val bytes: ByteArray) : Event
    private class Failed(val error: String) : Event

    private val events = Channel<Event>(Channel.UNLIMITED)
    private val framing = OnDemandFraming { archive, file, data ->
        val entry = pending[OnDemandFraming.key(archive, file)]
        if (entry != null) {
            pending.remove(OnDemandFraming.key(archive, file))
            entry.deferred.complete(data)
        }
    }

    private val requestMutex = Mutex()
    private val pending = HashMap<Long, PendingRequest>()

    private var socket: WebSocket? = null
    private var greetedBytes = 0
    private var connected = false
    private var closed = false

    private class PendingRequest(val deferred: CompletableDeferred<ByteArray?>) {
        var retries = 0
    }

    suspend fun connect() {
        if (connected || closed) return
        socket = http.newWebSocket(
            Request.Builder().url(wsUrl).header("Sec-WebSocket-Protocol", "binary").build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(ByteString.of(ONDEMAND_OPCODE))
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    events.trySend(Incoming(bytes.toByteArray()))
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    events.trySend(Failed(t.message ?: t.javaClass.simpleName))
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    events.trySend(Failed("server closed (${reason.ifBlank { "code $code" } })"))
                }
            },
        )
        connected = true
        try {
            while (greetedBytes < GREETING_BYTES) {
                when (val event = withTimeout(CONNECT_TIMEOUT_MS) { events.receive() }) {
                    is Incoming -> greetedBytes += event.bytes.size
                    is Failed -> throw OnDemandException("connect failed: ${event.error}")
                }
            }
        } catch (_: TimeoutCancellationException) {
            // v0.32.1: report as a stream failure — TimeoutCancellation
            // Exception IS a CancellationException, and callers that rethrow
            // cancellations (sceneJob) died SILENTLY on a slow greeting
            // (login stall: no scene ever built, no log, no retry).
            connected = false // the next caller re-connects
            throw OnDemandException("greeting timeout (${greetedBytes}/$GREETING_BYTES bytes)")
        }
    }

    /**
     * Fetch `archive`/`file`. Returns the blob including its crc/version
     * trailer, or `null` when the server reports the file missing.
     */
    suspend fun request(archive: Int, file: Int, urgent: Boolean = true): ByteArray? =
        requestMutex.withLock {
            if (closed) throw OnDemandException("client closed")
            if (!connected) connect()

            val key = OnDemandFraming.key(archive, file)
            val entry = PendingRequest(CompletableDeferred())
            pending[key] = entry
            framing.expect(archive, file)
            try {
                while (!entry.deferred.isCompleted) {
                    sendRequest(archive, file, urgent)
                    try {
                        while (!entry.deferred.isCompleted) {
                            handleEvent(withTimeout(REQUEST_TIMEOUT_MS) { events.receive() })
                        }
                    } catch (_: TimeoutCancellationException) {
                        if (++entry.retries >= MAX_RETRIES) {
                            throw OnDemandException("timeout fetching $archive/$file")
                        }
                        onLog("retry $archive/$file (${entry.retries})")
                        framing.abandon(archive, file)
                        framing.expect(archive, file)
                    }
                }
                entry.deferred.await()
            } finally {
                pending.remove(key)
                framing.abandon(archive, file)
            }
        }

    private suspend fun sendRequest(archive: Int, file: Int, urgent: Boolean) {
        val socket = socket ?: throw OnDemandException("not connected")
        val ok = socket.send(
            ByteString.of(
                archive.toByte(),
                (file ushr 8).toByte(),
                file.toByte(),
                if (urgent) URGENT else NORMAL,
            ),
        )
        if (!ok) throw OnDemandException("socket write failed")
    }

    private fun handleEvent(event: Event) {
        when (event) {
            is Failed -> throw OnDemandException("stream failed: ${event.error}")
            is Incoming -> framing.feed(event.bytes)
        }
    }

    fun close() {
        closed = true
        socket?.close(1000, "shell")
        socket = null
        connected = false
    }

    companion object {
        const val ONDEMAND_OPCODE: Byte = 15
        const val GREETING_BYTES = 8
        const val URGENT: Byte = 2
        const val NORMAL: Byte = 1
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val REQUEST_TIMEOUT_MS = 15_000L
        const val MAX_RETRIES = 3
    }
}
