package rs.lostcity.client377.game.net

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.GameLoop

/**
 * Live walk smoke (v0.24): login, build the spawn zone, click a nearby tile
 * via [GameLoop.walkTo] (`MOVE_GAMECLICK`) and verify the server-authoritative
 * walk lands — the local player's tile converges towards the clicked tile via
 * the `PLAYER_INFO` move stream. Gated on `LC377_LIVE=host:port`.
 */
class LiveWalkTest {

    @Test
    fun moveClickWalksTheLocalPlayer() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)

        val loop = GameLoop(OkHttpClient(), host!!)
        val username = "Kt${System.currentTimeMillis() % 1000000}".take(12)
        try {
            loop.login(username, "testpass")
            assertTrue("no spawn zone", loop.pumpToSpawn())
            loop.loadWorld()

            val ents = loop.entities!!
            val lp = ents.localPlayer
            assertTrue("player never positioned", loop.pumpUntilSpawned())
            val startTileX = lp.routeX[0]
            val startTileZ = lp.routeZ[0]
            assertTrue("player never positioned: $startTileX,$startTileZ", startTileX != 0 || startTileZ != 0)

            // click a few tiles east; Lumbridge spawn has open ground there,
            // and nearest-approach covers the odd blocked tile
            var accepted = false
            var dstX = 0
            var dstZ = 0
            for (dx in intArrayOf(5, 4, 6, -5, 0, 10)) {
                dstX = startTileX + dx
                dstZ = startTileZ
                if (loop.walkTo(dstX, dstZ) >= 0) {
                    accepted = true
                    break
                }
            }
            assertTrue("no route accepted for a nearby tile", accepted)
            println("walk: $startTileX,$startTileZ -> $dstX,$dstZ")

            // pump cycles; the engine paths + walks the player, streamed back
            // as moveCodes. Give it real time (server ticks at 50 ms).
            var moved = false
            var minDist = Int.MAX_VALUE
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 8_000) {
                loop.cycleAndRender()
                val d = maxOf(
                    kotlin.math.abs(lp.routeX[0] - dstX),
                    kotlin.math.abs(lp.routeZ[0] - dstZ),
                )
                minDist = minOf(minDist, d)
                if (d == 0 || (lp.routeX[0] != startTileX || lp.routeZ[0] != startTileZ)) {
                    moved = true
                    if (d == 0) break
                }
                kotlinx.coroutines.delay(20)
            }
            println("walk result: tile=${lp.routeX[0]},${lp.routeZ[0]} minDist=$minDist")
            assertTrue(
                "player never moved after MOVE_GAMECLICK (tile ${lp.routeX[0]},${lp.routeZ[0]})",
                moved,
            )
        } finally {
            loop.close()
        }
    }
}
