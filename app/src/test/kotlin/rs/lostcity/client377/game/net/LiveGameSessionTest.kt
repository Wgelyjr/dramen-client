package rs.lostcity.client377.game.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.constants.ClientProt
import rs.lostcity.client377.game.constants.ServerProt
import rs.lostcity.client377.game.io.Packet

/**
 * Live game-stream smoke against a running dev engine (v0.13 slice): logs in,
 * pumps game packets through [GameSession] and asserts the shell-level state
 * (rebuild position + 21 stat updates + run energy) arrives. Gated on
 * `LC377_LIVE=host:port` like [LiveLoginTest].
 */
class LiveGameSessionTest {

    @Test
    fun loginThenReadGameState() {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)

        val crc = java.net.URL("http://$host/crc").openStream().use { it.readAllBytes() }
        val checksums = Packet(crc)
        val jagChecksum = IntArray(9) { checksums.g4() }

        val username = "Kt${System.currentTimeMillis() % 1000000}".take(12)
        val result = LoginSession.login(host!!, username, "testpass", jagChecksum)
        assertTrue("login failed: $result", result is LoginResult.Success)
        val game = GameSession((result as LoginResult.Success).session)

        game.login!!.beginOut(ClientProt.NO_TIMEOUT)
        game.login!!.flushOut()

        // pump until the login burst is in (stats + run energy arrive early)
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline &&
            (game.snapshot.zoneX == 0 || game.snapshot.statsReceived < 21 || game.snapshot.runEnergy < 0)
        ) {
            if (!game.pump()) {
                break
            }
        }

        val snap = game.snapshot
        println(
            "live game session user=$username — msgs=${snap.messageCount} zone=${snap.zoneX},${snap.zoneZ} " +
                "energy=${snap.runEnergy} stats=${snap.statsReceived} top=${snap.topOpcodes(8)}",
        )
        game.close()

        assertTrue("no REBUILD_NORMAL zone received", snap.zoneX != 0 || snap.zoneZ != 0)
        assertEquals("expected 21 UPDATE_STAT packets", 21, snap.statsReceived)
        assertTrue("no run energy update", snap.runEnergy >= 0)
        // every base level must match the shared xp table (TS loop)
        for (i in 0 until 21) {
            var base = 1
            for (j in 0 until 98) {
                if (snap.statXp[i] >= GameSession.LEVEL_EXPERIENCE[j]) {
                    base = j + 2
                }
            }
            assertEquals("level for skill $i xp ${snap.statXp[i]}", base, snap.statBase[i])
        }
        assertEquals(snap.statBase[3], snap.statEffective[3]) // fresh account: undamaged
        assertTrue(snap.topOpcodes(20).any { it.startsWith(ServerProt.nameOf(ServerProt.REBUILD_NORMAL)) })
    }
}
