package rs.lostcity.client377.game.net

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.GameLoop

/**
 * Live chat echo smoke (v0.25): two sessions on the dev engine — one sends
 * public chat via [GameLoop.say] (`MESSAGE_PUBLIC`), the other must receive
 * it through the `PLAYER_INFO` CHAT block into its console queue
 * (WordPack unpack + word filter path). Gated on `LC377_LIVE=host:port`.
 */
class LiveChatEchoTest {

    @Test
    fun publicChatReachesOtherPlayers() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)

        val suffix = System.currentTimeMillis() % 1000000
        val a = GameLoop(OkHttpClient(), host!!)
        val b = GameLoop(OkHttpClient(), host)
        try {
            a.login("Kt${suffix}a".take(12), "testpass")
            assertTrue("A: no spawn", a.pumpToSpawn())
            a.loadWorld()
            assertTrue("A: never positioned", a.pumpUntilSpawned())

            b.login("Kt${suffix}b".take(12), "testpass")
            assertTrue("B: no spawn", b.pumpToSpawn())
            b.loadWorld()
            assertTrue("B: never positioned", b.pumpUntilSpawned())

            // walk them apart is unnecessary: Lumbridge spawn radius sees the
            // name either way (CHAT needs only name + ready, not screen range)
            var heard = false
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 10_000 && !heard) {
                a.say("hello from kotlin")
                repeat(25) { b.cycleAndRender() }
                heard = synchronized(b.entities!!) {
                    b.entities!!.chatText.any {
                        it != null && it.lowercase().contains("hello from kotlin")
                    }
                }
            }
            val lines = synchronized(b.entities!!) { b.entities!!.chatLines(5) }
            println("chat echo heard=$heard lines=$lines")
            assertTrue("B never heard A's public chat", heard)
            assertTrue(
                "console line missing the sender",
                lines.any {
                    it.lowercase().contains("hello from kotlin") && it.lowercase().contains("kt${suffix}a")
                },
            )
        } finally {
            a.close()
            b.close()
        }
    }
}
