package rs.lostcity.client377.shell.net

import org.junit.Assert.assertEquals
import org.junit.Test

class WorldProbeTest {

    @Test
    fun bareHostGetsDefaultPort() {
        assertEquals("192.168.1.20" to WorldProbe.DEFAULT_PORT, WorldProbe.normalizeServer("192.168.1.20"))
    }

    @Test
    fun explicitPort() {
        assertEquals("host" to 7000, WorldProbe.normalizeServer("host:7000"))
    }

    @Test
    fun fullUrlsNormalizeToHostPort() {
        assertEquals("192.168.1.20" to 8888, WorldProbe.normalizeServer("http://192.168.1.20:8888/rs2.cgi"))
        assertEquals("world.example" to 443, WorldProbe.normalizeServer("wss://world.example:443/"))
        assertEquals("lan.host" to WorldProbe.DEFAULT_PORT, WorldProbe.normalizeServer("https://lan.host/other#frag"))
    }

    @Test
    fun blankHostStaysBlank() {
        assertEquals("" to WorldProbe.DEFAULT_PORT, WorldProbe.normalizeServer("   "))
    }

    @Test
    fun urlsAreBuiltForEngineRoutes() {
        // Engine serves the client page and the game WebSocket on one origin
        // (web.ts: HTTP + ws route on '/').
        assertEquals("http://h:8888", WorldProbe.httpBase("h"))
        assertEquals("ws://h:8888/", WorldProbe.wsUrl("h"))
        assertEquals("ws://h:9/", WorldProbe.wsUrl("h:9"))
    }
}
