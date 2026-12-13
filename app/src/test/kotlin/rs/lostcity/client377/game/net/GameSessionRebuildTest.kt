package rs.lostcity.client377.game.net

import org.junit.Assert.assertEquals
import org.junit.Test
import rs.lostcity.client377.game.constants.ServerProt
import rs.lostcity.client377.game.dash3d.EntityUpdates
import rs.lostcity.client377.game.io.Packet

/**
 * Mid-session `REBUILD_NORMAL` must rebase the entity frame inline, before
 * any later packet in the same batch decodes positions (TS mapBuild order).
 * Device regression (v0.31.38): after the Edgeville sewer ladder, the
 * engine's post-rebuild PLAYER_INFO (absolute local to the NEW centre) was
 * decoded against the old base, leaving the view thousands of tiles off the
 * built map — black world after every level teleport.
 */
class GameSessionRebuildTest {

    private fun store(): EntityUpdates {
        val groundh = Array(4) { Array(16) { IntArray(16) } }
        val mapl = Array(4) { Array(16) { ByteArray(16) } }
        return EntityUpdates(rs.lostcity.client377.game.dash3d.World(groundh, 16, 4, 16), groundh, mapl)
    }

    /** 377 framing: p2(zoneZ) then p2_alt3(zoneX) (GameSession REBUILD_NORMAL). */
    private fun rebuild(zoneX: Int, zoneZ: Int): Packet {
        val pkt = Packet(ByteArray(16))
        pkt.p2(zoneZ)
        pkt.p2_alt3(zoneX)
        pkt.pos = 0
        return pkt
    }

    @Test
    fun midGameRebuildSwapsBaseImmediately() {
        val session = GameSession(null)
        val ents = store()
        // built around zone (10,10): base (32,32), entities decode there now
        ents.baseX = 32
        ents.baseZ = 32
        ents.centreX = 10
        ents.centreZ = 10
        ents.localPlayer.teleport(true, 60, 60)
        session.entities = ents

        session.handle(ServerProt.REBUILD_NORMAL, rebuild(12, 10))

        // base shifted to the new centre frame, absolute position preserved
        assertEquals((12 - 6) * 8, ents.baseX)
        assertEquals((10 - 6) * 8, ents.baseZ)
        assertEquals(12, ents.centreX)
        assertEquals(10, ents.centreZ)
        // (route head still maps to the same absolute tile 60+32=92)
        assertEquals(92, ents.localPlayer.routeX[0] + ents.baseX)
        assertEquals(92, ents.localPlayer.routeZ[0] + ents.baseZ)
    }

    @Test
    fun sameCentreRebuildIsANoOp() {
        val session = GameSession(null)
        val ents = store()
        ents.baseX = 32
        ents.baseZ = 32
        ents.centreX = 10
        ents.centreZ = 10
        ents.localPlayer.teleport(true, 60, 60)
        session.entities = ents

        session.handle(ServerProt.REBUILD_NORMAL, rebuild(10, 10))

        assertEquals(32, ents.baseX)
        assertEquals(32, ents.baseZ)
        assertEquals(60, ents.localPlayer.routeX[0])
    }
}
