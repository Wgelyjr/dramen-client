package rs.lostcity.client377.game.client

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.config.SeqType
import rs.lostcity.client377.game.dash3d.AnimFrame
import rs.lostcity.client377.game.dash3d.ClientLocAnim

/**
 * Live regression for the v0.28.11 entity-animation fix. Gated on
 * `LC377_LIVE=host:port` (same as the other live tests).
 *
 * Guards three silent-failure modes that made the client render every
 * entity/loc as a frozen T-pose while still "cycling":
 *  1. `AnimFrame.list` sized by the anim *file* count (~1k) instead of the
 *     anim-frame id space (`anim_index`, ~33k) — every seq transform past
 *     the file count resolved to null.
 *  2. prefetch fetching seq values as file ids — only ~116 frames unpacked.
 *  3. `ClientLocAnim.loopCycle` (TS `Client.loopCycle`) never advanced —
 *     animated locs (torches, doors) never moved.
 */
class AnimLiveTest {
    @Test
    fun entityAnimationsAdvanceOnLiveSession() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)
        val tag = "kkt${System.currentTimeMillis() % 100000}"
        val loop = GameLoop(OkHttpClient(), host!!)
        try {
            loop.login(tag, "testpass")
            Assume.assumeTrue("spawn", loop.pumpToSpawn())
            loop.loadWorld()
            // settle: fetch anim files, resolve the tutorial NPCs
            repeat(20) { loop.tick(); delay(20) }

            // (1)+(2): the whole anim-frame table must be populated, not just
            // the first file-count worth.
            val loaded = AnimFrame.list.count { it != null }
            assertTrue(
                "anim frames unpacked (was ~116 when prefetch treated seq ids as files): $loaded",
                loaded > 1000,
            )

            // the local player's idle sequence must resolve real transforms
            val lp = loop.entities!!.localPlayer
            val ready = lp.readyanim
            assertTrue("local player has an idle anim", ready >= 0)
            val frames = SeqType.list[ready].frames
            assertTrue("idle seq has frame ids", frames != null && SeqType.list[ready].numFrames > 1)
            var resolved = 0
            for (i in 0 until SeqType.list[ready].numFrames) {
                if (AnimFrame.list.getOrNull(frames!![i].toInt()) != null) resolved++
            }
            assertTrue("idle seq transforms resolve ($resolved/${SeqType.list[ready].numFrames})", resolved > 0)

            // (3): the shared loop clock drives animated locs too
            val before = ClientLocAnim.loopCycle
            repeat(10) { loop.gameCycle() }
            assertTrue(
                "ClientLocAnim.loopCycle advanced with the game loop",
                ClientLocAnim.loopCycle > before,
            )
            assertNotEquals(0, ClientLocAnim.loopCycle)

            // rendered proof: two frames a game-second apart differ (idle breathing)
            val f1 = loop.cycleAndRender()?.copyOf()
            repeat(40) { loop.tick(); loop.cycleAndRender(); delay(20) }
            val f2 = loop.cycleAndRender()?.copyOf()
            var diff = 0
            if (f1 != null && f2 != null) {
                for (i in f1.indices) if (f1[i] != f2[i]) diff++
            }
            assertTrue("idle animation repaints pixels between frames: $diff", diff > 0)
        } finally {
            loop.close()
        }
    }
}
