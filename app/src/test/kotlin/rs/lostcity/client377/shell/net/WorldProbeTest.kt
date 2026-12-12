package rs.lostcity.client377.shell.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
        // wss/https scheme without a port means the TLS port (v0.31.28 —
        // public entry wss://rs2.elyworks.net behind nginx)
        assertEquals("lan.host" to 443, WorldProbe.normalizeServer("https://lan.host/other#frag"))
    }

    @Test
    fun tlsIsChosenBySchemeOrPort() {
        assertTrue(WorldProbe.secure("wss://rs2.elyworks.net/"))
        assertTrue(WorldProbe.secure("https://rs2.elyworks.net"))
        assertTrue(WorldProbe.secure("rs2.elyworks.net:443"))
        assertFalse(WorldProbe.secure("10.55.1.21:8888"))
        assertEquals("wss://rs2.elyworks.net:443/", WorldProbe.wsUrl("wss://rs2.elyworks.net"))
        assertEquals("https://rs2.elyworks.net:443", WorldProbe.httpBase("wss://rs2.elyworks.net"))
        assertEquals("ws://10.55.1.21:8888/", WorldProbe.wsUrl("10.55.1.21:8888"))
    }

    @Test
    fun barePublicNamesDefaultToTlsEntry() {
        // v0.31.29: typing "rs.elyworks.net" plain hits the TLS entry;
        // LAN conveniences keep the plain 8888 default
        assertTrue(WorldProbe.secure("rs.elyworks.net"))
        assertEquals("rs.elyworks.net" to 443, WorldProbe.normalizeServer("rs.elyworks.net"))
        assertEquals("wss://rs.elyworks.net:443/", WorldProbe.wsUrl("rs.elyworks.net"))
        assertFalse(WorldProbe.secure("world"))
        assertFalse(WorldProbe.secure("10.55.1.21"))
        assertFalse(WorldProbe.secure("pihole.local"))
        assertEquals("world" to WorldProbe.DEFAULT_PORT, WorldProbe.normalizeServer("world"))
        assertEquals("10.55.1.21" to WorldProbe.DEFAULT_PORT, WorldProbe.normalizeServer("10.55.1.21"))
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
