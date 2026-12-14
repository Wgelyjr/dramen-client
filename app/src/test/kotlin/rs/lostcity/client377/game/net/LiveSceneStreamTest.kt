package rs.lostcity.client377.game.net

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.GameLoop

/**
 * v0.32.0 scene-streaming (TS `sceneState` port): a zone load runs WITHOUT
 * pausing the pump — the fetch resolves in the background while messages keep
 * flowing, the synchronous build lands via `checkSceneBuild`, and the
 * `MAP_BUILD_COMPLETE` (opcode 6) the build sends must not disturb the
 * session (engine-377 declares the opcode with no handler). Gated on
 * `LC377_LIVE=host:port`.
 */
class LiveSceneStreamTest {

    @Test
    fun sceneStreamsWithoutPausingThePump() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)

        val loop = GameLoop(OkHttpClient(), host!!)
        val username = "Krb${System.currentTimeMillis() % 1000000}".take(12)
        try {
            loop.login(username, "testpass")
            assertTrue("no spawn zone", loop.pumpToSpawn())
            loop.loadWorld()
            assertTrue("player never positioned", loop.pumpUntilSpawned())
            assertEquals("first build must land sceneState 2", 2, loop.sceneState)
            assertNotNull("world never published", loop.entities)

            val zx = loop.zoneX
            val zz = loop.zoneZ

            // TS supersede: begin loading an OFF-centre zone (the server's
            // REBUILD never moved) — the gate must discard it and rebuild the
            // server's actual centre, exactly like RebuildNormal simply
            // overwriting mapBuildCentreZone. Drive real gameCycles: the pump
            // must stay live throughout (no freeze, session alive).
            loop.beginSceneLoad(zx + 16, zz)
            assertEquals("beginSceneLoad must enter sceneState 1", 1, loop.sceneState)

            var waited = 0L
            while (loop.sceneState == 1 && waited < 30_000) {
                loop.gameCycle()
                kotlinx.coroutines.delay(20)
                waited += 20
            }
            assertEquals("scene gate never rebuilt through gameCycle()", 2, loop.sceneState)
            assertFalse("session died during streaming", loop.connectionDead)
            val ents = loop.entities!!
            assertEquals("centre must follow the SERVER zone (supersede)", zx, ents.centreX)
            assertEquals("base must match the centre", (zx - 6) * 8, ents.baseX)
            assertEquals((zz - 6) * 8, ents.baseZ)
            assertFalse("MAP_BUILD_COMPLETE killed the session", loop.connectionDead)
        } finally {
            loop.close()
        }
    }
}
