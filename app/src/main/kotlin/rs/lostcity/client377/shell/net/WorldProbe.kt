package rs.lostcity.client377.shell.net

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlin.coroutines.resume

data class ProbeResult(
    val server: String = "",
    val httpOk: Boolean = false,
    val wsOk: Boolean = false,
    val latencyMs: Long = -1,
    val error: String? = null,
    val pending: Boolean = false,
)

/**
 * World reachability probe: HTTP `/rs2.cgi` liveness + WebSocket handshake to
 * `/` (the engine's game socket route, subprotocol `binary`). The shell uses
 * the same origin the web client uses; the ported login handshake (phase 3)
 * will ride the same connection.
 */
object WorldProbe {

    /** Engine `WEB_PORT` default on Linux (Environment.ts). */
    const val DEFAULT_PORT = 8888

    /** "host", "host:port", or a full URL → (host, port). */
    fun normalizeServer(raw: String, defaultPort: Int = DEFAULT_PORT): Pair<String, Int> {        var s = raw.trim()
            .removePrefix("http://").removePrefix("https://")
            .removePrefix("ws://").removePrefix("wss://")
        s = s.substringBefore('/').substringBefore('#')
        val host = s.substringBefore(':').trim()
        val port = s.substringAfter(':', "").trim().toIntOrNull() ?: defaultPort
        return host to port
    }

    /** `host:port` authority form (for `GameLoop`/login, which take no scheme). */
    fun authority(server: String, defaultPort: Int = DEFAULT_PORT): String {
        val (host, port) = normalizeServer(server, defaultPort)
        return "$host:$port"
    }

    fun httpBase(server: String, defaultPort: Int = DEFAULT_PORT): String {
        val (host, port) = normalizeServer(server, defaultPort)
        return "http://$host:$port"
    }

    fun wsUrl(server: String, defaultPort: Int = DEFAULT_PORT): String {
        val (host, port) = normalizeServer(server, defaultPort)
        return "ws://$host:$port/"
    }

    fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    suspend fun runProbe(client: OkHttpClient, server: String): ProbeResult =
        withContext(Dispatchers.IO) {
            val (host, _) = normalizeServer(server)
            if (host.isBlank()) {
                return@withContext ProbeResult(server = server, error = "no server configured")
            }

            var error: String? = null
            var httpOk = false
            try {
                val req = Request.Builder().url("${httpBase(server)}/rs2.cgi").get().build()
                client.newCall(req).execute().use { httpOk = it.isSuccessful }
            } catch (t: Throwable) {
                error = "http: ${t.message ?: t.javaClass.simpleName}"
            }

            var wsOk = false
            var latencyMs = -1L
            try {
                wsOk = handshake(client, wsUrl(server)) { ms -> latencyMs = ms }
            } catch (t: Throwable) {
                if (error == null) error = "ws: ${t.message ?: t.javaClass.simpleName}"
            }

            ProbeResult(server = server, httpOk = httpOk, wsOk = wsOk, latencyMs = latencyMs, error = error)
        }

    private suspend fun handshake(client: OkHttpClient, url: String, onLatency: (Long) -> Unit): Boolean =
        suspendCancellableCoroutine { cont ->
            val t0 = System.nanoTime()
            var measured = false
            var ws: WebSocket? = null
            ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (!measured) {
                        measured = true
                        onLatency((System.nanoTime() - t0) / 1_000_000)
                        webSocket.close(1000, "probe")
                        cont.resume(true)
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!measured) {
                        measured = true
                        cont.resume(false)
                    }
                }
            })
            cont.invokeOnCancellation { runCatching { ws.close(1000, "cancelled") } }
        }
}
