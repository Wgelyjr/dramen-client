package rs.lostcity.client377.game.net

import java.io.File
import java.net.Socket
import java.util.zip.Adler32
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import rs.lostcity.client377.game.client.InterfaceState
import rs.lostcity.client377.game.config.IfType
import rs.lostcity.client377.game.constants.ServerProt
import rs.lostcity.client377.game.dash3d.EntityUpdates
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/**
 * Interface engine decode/packet tests (v0.29+, docs/android-ui-plan.md S3)
 * against the offline jags in testdata + the live config master: component
 * decode, IF_SETTEXT/IF_SETHIDE/VARP_* handling and the modal slots.
 */
class InterfacePacketTest {

    /**
     * Live-family test: pulls the config + title masters over HTTP from a
     * dev engine on localhost:8888 (the SSH tunnel). CI runners have no
     * engine — skip the whole class when the port is cold (v1.0.0 CI fix).
     */
    @Before
    fun requireEngine() {
        val up = try {
            Socket("localhost", 8888).use { true }
        } catch (e: Exception) {
            false
        }
        Assume.assumeTrue("no engine at localhost:8888 — skipped", up)
    }

    private fun jags(): Pair<JagFile, JagFile> {
        val config = fetchInterfacesMaster()
        val title = runBlocking {
            val http = OkHttpClient()
            val base = "http://localhost:8888"
            val crcs = CacheBootstrap.fetchCrcs(http, base)
            CacheBootstrap.fetchMaster(http, base, "title", 1, crcs[1], null).jagFile
        }
        return config to title
    }

    private fun interfaceState(): Pair<InterfaceState, JagFile> {
        val (config, title) = jags()
        val state = InterfaceState(GameSession(null), null)
        state.loadMedia(config, media = title, fonts = null, config = config)
        return state to title
    }

    @Test
    fun decodesInterfaceDefinitions() {
        interfaceState()
        assertTrue("interface count ${IfType.numDefinitions}", IfType.numDefinitions > 1000)
    }

    @Test
    fun setTextHideAndVarpPackets() {
        val (state, _) = interfaceState()
        val comId = firstComponentId()

        // p2_alt3(com), pjstr(text) — engine IfSetTextEncoder
        val body = p2alt3(comId) + "Hello %1".toByteArray() + byteArrayOf(0)
        assertTrue(state.handle(ServerProt.IF_SETTEXT, Packet(body)))
        assertEquals("Hello %1", IfType.list[comId]?.text)

        // pbool(hidden), p2(com) — engine IfSetHideEncoder
        val hide = byteArrayOf(1, (comId shr 8).toByte(), comId.toByte())
        assertTrue(state.handle(ServerProt.IF_SETHIDE, Packet(hide)))
        assertTrue(IfType.list[comId]!!.hide)

        // p2_alt2(varp), p1_alt3(value) — engine VarpSmallEncoder
        val varp = p2alt2(1181) + byteArrayOf((128 - 5).toByte())
        state.handle(ServerProt.VARP_SMALL, Packet(varp))
        assertEquals(5, state.getVar(1181))

        // p4_alt3(value), p2_alt1(varp) — engine VarpLargeEncoder
        val v = 123456
        val varpId = 1000
        val large = byteArrayOf(
            (v shr 16).toByte(), (v shr 24).toByte(), v.toByte(), (v shr 8).toByte(),
            varpId.toByte(), (varpId shr 8).toByte(),
        )
        state.handle(ServerProt.VARP_LARGE, Packet(large))
        assertEquals(123456, state.getVar(1000))
    }

    @Test
    fun opensClosesModalSlots() {
        val (state, _) = interfaceState()
        val open = Packet(p2alt3(900))
        assertTrue(state.handle(ServerProt.IF_OPENMAIN, open))
        assertEquals(900, state.mainModalId)
        assertTrue(state.handle(ServerProt.IF_CLOSE, Packet(2)))
        assertEquals(-1, state.mainModalId)
    }

    @Test
    fun loadsFontsFromTitleJag() {
        val (_, title) = jags()
        // TS loads p11/p12/b12/q8 from the title jag during prepareGame (876)
        var ok = 0
        for ((name, quill) in listOf("p11_full" to false, "b12_full" to false, "q8_full" to true)) {
            runCatching { rs.lostcity.client377.game.graphics.PixFont.depack(title, name, quill) }
                .onSuccess { ok++ }
        }
        assertEquals("fonts unpacked from title jag", 3, ok)
    }

    // TS writer byte orders (engine-node io/Packet.ts), mirrored byte-exactly.
    private fun p2alt3(v: Int) = byteArrayOf((v + 128).toByte(), (v shr 8).toByte())
    private fun p2alt2(v: Int) = byteArrayOf((v shr 8).toByte(), (v + 128).toByte())

    private fun firstComponentId(): Int {
        for (i in 0 until IfType.numDefinitions) {
            IfType.list[i]?.let { return it.id }
        }
        error("no components decoded")
    }

    private fun fetchInterfacesMaster(): JagFile = runBlocking {
        val http = OkHttpClient()
        val base = "http://localhost:8888"
        val crcs = CacheBootstrap.fetchCrcs(http, base)
        CacheBootstrap.fetchMaster(http, base, "interface", 3, crcs[3], null).jagFile
    }

    private fun testdataDir(): File {
        var dir = File(System.getProperty("user.dir"))
        while (!File(dir, "testdata/mapfiles").isDirectory) {
            dir = requireNotNull(dir.parentFile) { "testdata not found" }
        }
        return File(dir, "testdata")
    }
}
