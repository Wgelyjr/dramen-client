package rs.lostcity.client377.game.net

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.LiveMapBuild
import rs.lostcity.client377.game.client.ScenePreview
import rs.lostcity.client377.game.constants.ClientProt
import rs.lostcity.client377.game.io.Packet

/**
 * Phase-4 integration smoke (v0.19): the whole read path together — log in to
 * a running dev engine, read the spawn zone from `REBUILD_NORMAL`, build that
 * zone's world on demand and render a perspective frame with [ScenePreview].
 * The frame must be substantially drawn, proving login → map build →
 * `World.renderAll` works end to end on a live session (the same chain the
 * on-device card runs, driven here by a real login position). Gated on
 * `LC377_LIVE=host:port`.
 */
class LiveSceneSessionTest {

    @Test
    fun loginThenRenderSceneAtSpawn() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)
        val base = "http://$host"
        val http = OkHttpClient()

        val crc = java.net.URL("$base/crc").openStream().use { it.readAllBytes() }
        val checksums = Packet(crc)
        val jagChecksum = IntArray(9) { checksums.g4() }

        val username = "Kt${System.currentTimeMillis() % 1000000}".take(12)
        val result = LoginSession.login(host!!, username, "testpass", jagChecksum)
        assertTrue("login failed: $result", result is LoginResult.Success)
        val game = GameSession((result as LoginResult.Success).session)
        game.login!!.beginOut(ClientProt.NO_TIMEOUT)
        game.login!!.flushOut()

        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && game.snapshot.zoneX == 0 && game.snapshot.zoneZ == 0) {
            if (!game.pump()) break
        }
        val zoneX = game.snapshot.zoneX
        val zoneZ = game.snapshot.zoneZ
        println("live spawn zone=$zoneX,$zoneZ — building + rendering")
        game.close()
        assertTrue("no REBUILD_NORMAL zone received", zoneX != 0 || zoneZ != 0)

        // build the spawn zone and render the on-device 3D preview frame
        var scene: IntArray? = null
        val built = LiveMapBuild.fetchAndBuild(http, base, "ws://$host", zoneX, zoneZ, sceneOut = { scene = it })
        val frame = scene
        org.junit.Assert.assertNotNull("scene preview produced", frame)
        val lit = frame!!.count { it != 0 }
        println("built squares=${built.squares} tiles=${built.tiles} lit=$lit")
        assertTrue("scene mostly blank: $lit", lit > 50_000)
        // the on-device preview runs through ScenePreview's own frame; assert
        // its dimensions are the shared viewport
        assertTrue(
            "scene size",
            frame.size == ScenePreview.WIDTH * ScenePreview.HEIGHT,
        )
    }
}
