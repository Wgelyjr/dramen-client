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

    /** TLS engine port (public reverse-proxy entry). */
    const val TLS_PORT = 443

    /** TLS requested by the scheme (v0.31.28 — public entry like
     * `wss://rs2.elyworks.net/` fronts the engine behind nginx; the LAN dev
     * world stays plain `ws://host:8888`). */
    fun secure(raw: String): Boolean {
        val s = raw.trim().lowercase()
        if (s.startsWith("wss://") || s.startsWith("https://")) return true
        // plain host forms: 443 means TLS (the only port a public engine
        // proxy terminates ws on besides an explicit scheme), and a bare
        // PUBLIC domain name defaults to the TLS entry (v0.31.29 —
        // "rs.elyworks.net" typed plain should just work; LAN IPs and
        // dot-less hostnames keep the plain 8888 default)
        if (authorityPort(s) == 443) return true
        return !hasExplicitPort(s) && isPublicName(stripScheme(s).substringBefore('/').substringBefore(':'))
    }

    private fun stripScheme(s: String) = s
        .removePrefix("http://").removePrefix("https://")
        .removePrefix("ws://").removePrefix("wss://")

    private fun hasExplicitPort(s: String): Boolean =
        stripScheme(s).substringBefore('/').substringBefore('#')
            .substringAfter(':', "").trim().isNotEmpty()

    /** Public DNS name (has dots; LAN conveniences opt out explicitly). */
    private fun isPublicName(host: String): Boolean =
        host.isNotEmpty() && host.contains('.') &&
            !host.endsWith(".local") && !host.endsWith(".lan") &&
            !host.endsWith(".internal") && !host.matches(Regex("""\d+(\.\d+){3}"""))

    private fun authorityPort(s: String): Int? =
        s.removePrefix("http://").removePrefix("https://")
            .removePrefix("ws://").removePrefix("wss://")
            .substringBefore('/').substringBefore('#')
            .substringAfter(':', "").trim().toIntOrNull()

    /** "host", "host:port", or a full URL → (host, port). A `wss/https` scheme
     * without an explicit port means 443. */
    fun normalizeServer(raw: String, defaultPort: Int = DEFAULT_PORT): Pair<String, Int> {
        val s = raw.trim()
        val secure = secure(s)
        val bare = stripScheme(s).substringBefore('/').substringBefore('#')
        val host = bare.substringBefore(':').trim()
        val explicit = bare.substringAfter(':', "").trim().toIntOrNull()
        val port = explicit ?: if (secure) TLS_PORT else defaultPort
        return host to port
    }

    /** `host:port` authority form (for `GameLoop`/login, which take no scheme). */
    fun authority(server: String, defaultPort: Int = DEFAULT_PORT): String {
        val (host, port) = normalizeServer(server, defaultPort)
        return "$host:$port"
    }

    fun httpBase(server: String, defaultPort: Int = DEFAULT_PORT): String {
        val (host, port) = normalizeServer(server, defaultPort)
        val scheme = if (port == TLS_PORT || secure(server)) "https" else "http"
        return "$scheme://$host:$port"
    }

    fun wsUrl(server: String, defaultPort: Int = DEFAULT_PORT): String {
        val (host, port) = normalizeServer(server, defaultPort)
        val scheme = if (port == TLS_PORT || secure(server)) "wss" else "ws"
        return "$scheme://$host:$port/"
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
