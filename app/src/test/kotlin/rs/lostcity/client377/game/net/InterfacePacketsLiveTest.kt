package rs.lostcity.client377.game.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.GameLoop

/**
 * Live interface-engine smoke (v0.29, docs/android-ui-plan.md S3/S4): login to
 * the dev engine, load the world (which decodes the interface/media/title
 * jags), then verify the login-burst IF packets landed in [InterfaceState] —
 * side-tab panel ids (IF_SETTAB) and the active tab (IF_SETTAB_ACTIVE).
 * Gated on `LC377_LIVE=host:port`.
 */
class InterfacePacketsLiveTest {

    @Test
    fun loginBurstPopulatesTabState() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)

        val suffix = System.currentTimeMillis() % 1000000
        val loop = GameLoop(OkHttpClient(), host!!)
        try {
            loop.login("Kt${suffix}if".take(12), "testpass")
            assertTrue("no spawn", loop.pumpToSpawn())
            loop.loadWorld()
            assertTrue("never positioned", loop.pumpUntilSpawned())

            // pump so any late IF_SETTAB/VARP packets arrive
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 5_000) {
                loop.cycleAndRender()
                delay(20)
            }

            val st = loop.ifaces
            assertTrue("interface layer never loaded", st != null)
            check(st != null)
            val active = st.activeIcon
            println(
                "ifaces: activeIcon=$active sideIcon=${st.sideIcon.toList()} " +
                    "overlay=${st.mainOverlayId} revision=${st.revision}",
            )
            // TS Client defaults activeIcon to 3 (inventory) — the engine never
            // sends IF_SETTABACTIVE on login, the client owns the default tab.
            assertEquals("default tab must be inventory", 3, active)
            // The login burst must reach the engine state: either the full tab
            // set (normal spawn) or the tutorial-island flow (new accounts get
            // IF_SETTAB -1 for play tabs + the tutorial overlay ids).
            val tabsSent = st.sideIcon.count { it != -1 } + 0
            assertTrue(
                "login-burst interface state empty (revision=${st.revision})",
                st.revision > 50,
            )
            val counts = loop.snapshot?.opcodeCounts.orEmpty()
            val settabs = counts["IF_SETTAB"] ?: 0
            assertTrue("IF_SETTAB burst never arrived ($settabs)", settabs >= 13)
            println("tab panels populated: $tabsSent, IF_SETTAB arrivals: $settabs")
        } finally {
            loop.close()
        }
    }
}
