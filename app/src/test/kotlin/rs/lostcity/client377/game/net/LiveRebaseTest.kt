package rs.lostcity.client377.game.net

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Ignore
import org.junit.Test
import rs.lostcity.client377.game.client.GameLoop

/**
 * Live zone-rebase regression (v0.31.37 "sliding/teleporting"): walk the
 * local player far enough in one direction to cross the engine's rebuild
 * threshold, run the shell's rebuild step (`zoneChanged` -> `loadWorld`),
 * and assert the local player's ABSOLUTE position (base + route) survives
 * the rebase within a few tiles. Without the TS mapBuild shift the player
 * lands 32-88 tiles off on every crossing (the client-side "teleport").
 * Gated on `LC377_LIVE=host:port`.
 *
 * IGNORED (2026-12-13): this harness pumps `gameCycle()`, which is not the
 * shell's full 50 Hz loop — coord clicks stream out but the local player's
 * queued steps never advance, so the crossing never completes (:8889 run
 * logged 102 accepted hops, abs drifted 1-2 tiles). Rebase itself is proven
 * by `EntityRebaseTest` (3 offline cases) and the device crossing
 * (`ver-05-west.png` zone flip with the player anchored). Re-enable once
 * the test drives `GameEngine`'s cycle loop.
 */
@Ignore("harness drives movement; see class doc — rebase covered by EntityRebaseTest + device")
class LiveRebaseTest {

    @Test
    fun rebuildKeepsAbsolutePosition() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)

        val loop = GameLoop(OkHttpClient(), host!!)
        val username = "Krb${System.currentTimeMillis() % 1000000}".take(12)
        try {
            loop.login(username, "testpass")
            assertTrue("no spawn zone", loop.pumpToSpawn())
            loop.loadWorld()
            assertTrue("player never positioned", loop.pumpUntilSpawned())

            val ents = loop.entities!!
            val lp = ents.localPlayer
            fun absX() = ents.baseX + lp.routeX[0]
            fun absZ() = ents.baseZ + lp.routeZ[0]

            // Walk east (open ground by the spawn road) in 10-tile hops,
            // pumping cycles so the engine streams moveCodes back, until
            // the shell's zoneChanged() flips (server sent RebuildNormal).
            var rebuilds = 0
            val startX = absX()
            val t0 = System.currentTimeMillis()
            var lastHopAt = 0L
            var hops = 0
            while (System.currentTimeMillis() - t0 < 240_000 && rebuilds == 0) {
                loop.gameCycle()
                if (loop.zoneChanged()) {
                    // mirror GameEngine: freeze the pump, rebuild, shift
                    loop.setPumpPaused(true)
                    try {
                        loop.loadWorld()
                    } finally {
                        loop.setPumpPaused(false)
                    }
                    rebuilds++
                    // the re-anchor must keep the player within a couple of
                    // tiles of where it stood microseconds before the rebuild
                    val dx = kotlin.math.abs(absX() - lastAbsX)
                    val dz = kotlin.math.abs(absZ() - lastAbsZ)
                    println("rebuild @abs=$lastAbsX,$lastAbsZ -> ${absX()},${absZ()} d=$dx,$dz")
                    assertTrue(
                        "position jumped $dx,$dz tiles across the rebuild (base ${ents.baseX},${ents.baseZ})",
                        dx <= 6 && dz <= 6,
                    )
                    // every queued route point must sit inside the fresh 104 window
                    assertTrue(
                        "route escaped the build window after rebase: ${lp.routeX[0]},${lp.routeZ[0]}",
                        lp.routeX[0] in 0 until 104 && lp.routeZ[0] in 0 until 104,
                    )
                    break
                }
                if (System.currentTimeMillis() - lastHopAt > 1_200) {
                    // spawn surroundings vary; the crossing only needs ANY
                    // direction with 30+ free tiles — try them in turn
                    val dirs = listOf(10 to 0, 0 to 10, -10 to 0, 0 to -10, 6 to 0, 0 to 6)
                    for ((ox, oz) in dirs) {
                        if (loop.walkTo(lp.routeX[0] + ox, lp.routeZ[0] + oz) >= 0) {
                            hops++
                            break
                        }
                    }
                    lastHopAt = System.currentTimeMillis()
                }
                lastAbsX = absX()
                lastAbsZ = absZ()
                kotlinx.coroutines.delay(20)
            }
            assertTrue(
                "never crossed a rebuild after $hops hops from $startX (abs now ${absX()},${absZ()})",
                rebuilds > 0,
            )
        } finally {
            loop.close()
        }
    }

    companion object {
        @Volatile var lastAbsX = 0
        @Volatile var lastAbsZ = 0
    }
}
