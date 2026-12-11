package rs.lostcity.client377.game.net

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.GameLoop
import rs.lostcity.client377.game.client.ScenePreview
import rs.lostcity.client377.game.dash3d.World

/**
 * Live ground-pick smoke (v0.24): tap near the centre of the viewport and
 * verify the picking render pass records a ground tile under the finger
 * (TS `updateMousePicking` inside the ground draw), within a sane distance of
 * the local player. Gated on `LC377_LIVE=host:port`.
 */
class LivePickTest {

    @Test
    fun viewportTapPicksTheGroundTile() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)

        val loop = GameLoop(OkHttpClient(), host!!)
        val username = "Kt${System.currentTimeMillis() % 1000000}".take(12)
        try {
            loop.login(username, "testpass")
            assertTrue("no spawn zone", loop.pumpToSpawn())
            loop.loadWorld()
            assertTrue("player never positioned", loop.pumpUntilSpawned())

            // a few settled frames (camera snaps onto the player)
            repeat(5) { loop.cycleAndRender() }

            val lp = loop.entities!!.localPlayer
            // tap slightly above centre — the ground in front of the player
            val r = loop.tapToWalk(ScenePreview.WIDTH / 2, ScenePreview.HEIGHT / 2 - 40)
            val gx = World.groundX
            val gz = World.groundZ
            println("pick: result=$r ground=$gx,$gz lp=${lp.routeX[0]},${lp.routeZ[0]}")
            assertTrue("tap picked no ground tile", r >= 0)
            assertTrue("picked tile far from the player", kotlin.math.abs(gx - lp.routeX[0]) <= 20 && kotlin.math.abs(gz - lp.routeZ[0]) <= 20)

            // the frame stays fully drawn after the extra pick pass
            val f = loop.cycleAndRender()
            assertTrue("scene mostly blank", f!!.count { it != 0 } > 50_000)
        } finally {
            loop.close()
        }
    }
}
