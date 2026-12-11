package rs.lostcity.client377.game.net

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.GameLoop
import rs.lostcity.client377.game.client.ScenePreview
import rs.lostcity.client377.game.client.WorldRenderer

/**
 * Live client-loop smoke (v0.20): drive [GameLoop] against a running dev engine
 * — login (auto account), read the spawn zone, build the world, render camera
 * frames. Verifies the login→zone→build→render→camera spine works end to end
 * with real live data: the frame is substantially drawn, and rotating the
 * camera yields a *different* frame (so the scene renders live, not a static
 * image). Gated on `LC377_LIVE=host:port`.
 */
class LiveWorldLoopTest {

    @Test
    fun loginLoadAndRenderCameraFrames() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)

        val loop = GameLoop(OkHttpClient(), host!!)
        val username = "Kt${System.currentTimeMillis() % 1000000}".take(12)
        try {
            loop.login(username, "testpass")
            assertTrue("no REBUILD_NORMAL zone", loop.pumpToSpawn())
            val built = loop.loadWorld()
            assertTrue("world not ready", loop.worldReady)
            assertTrue("zone tracked", loop.centreZoneX == loop.zoneX && loop.centreZoneZ == loop.zoneZ)
            println("loop zone=${loop.centreZoneX},${loop.centreZoneZ} tiles=${built.tiles} models=${built.modelsLoaded}")

            // the camera follows the local player, so pump cycles until the
            // first PLAYER_INFO teleport lands (TS renders after net in the
            // same cycle; fresh logins get their position within a second)
            loop.camYaw = 0
            val lp = loop.entities!!.localPlayer
            assertTrue(
                "local player never received a position: ${lp.routeX[0]},${lp.routeZ[0]}",
                loop.pumpUntilSpawned(),
            )

            // forward view
            val f0 = loop.renderFrame()
            assertTrue("no frame", f0 != null)
            val lit0 = f0!!.count { it != 0 }
            println("frame0 lit=$lit0 lp=${lp.routeX[0]},${lp.routeZ[0]}")
            assertTrue("scene mostly blank: $lit0", lit0 > 50_000)

            // rotate the camera 90° → the scene must change (live render proof)
            loop.camYaw = 512
            val f90 = loop.renderFrame()!!
            assertNotEquals("rotating camera changed nothing", f0.toList(), f90.toList())
            assertTrue("rotated scene mostly blank", f90.count { it != 0 } > 50_000)

            // touch drag orbits the camera (K10 path) and changes the frame
            val before = f90.toList()
            loop.camera.orbit(120f, 60f)
            val forbit = loop.renderFrame()!!
            assertNotEquals("camera drag changed nothing", before, forbit.toList())

            assertTrue("frame size", f0.size == ScenePreview.WIDTH * ScenePreview.HEIGHT)
        } finally {
            loop.close()
        }
    }
}
