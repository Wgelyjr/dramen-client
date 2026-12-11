package rs.lostcity.client377.game.net

import org.junit.Assert.assertEquals
import org.junit.Test
import rs.lostcity.client377.game.constants.ServerProt
import rs.lostcity.client377.game.io.Packet

/** Offline unit coverage for [GameSession.handle] wire formats (v0.13). */
class GameSessionHandleTest {

    @Test
    fun xpTableMatchesReferenceFormula() {
        // TS static block: acc=(level + 2^(level/7)*300)|0, table=acc/4
        assertEquals(83, GameSession.LEVEL_EXPERIENCE[0])
        assertEquals(174, GameSession.LEVEL_EXPERIENCE[1])
        assertEquals(13034431, GameSession.LEVEL_EXPERIENCE[97])
    }

    @Test
    fun handlersDecodeWireFormats() {
        val session = GameSession(null) // handle() is pure
        val s = session.snapshot

        // REBUILD_NORMAL: p2(zoneZ)=45, p2_alt3(zoneX)=51 (b1<<8 | (b0+128))
        session.handle(ServerProt.REBUILD_NORMAL, Packet(byteArrayOf(0x00, 45, (51 - 128).toByte(), 0)))
        assertEquals(45, s.zoneZ)
        assertEquals(51, s.zoneX)
        assertEquals(1, s.sceneState)

        // UPDATE_STAT: g1_alt2(stat)=4, g1(effective)=10, g4(xp)=1142
        session.handle(ServerProt.UPDATE_STAT, Packet(byteArrayOf((0 - 4).toByte(), 10, 0, 0, 0x04, 0x76)))
        assertEquals(10, s.statEffective[4])
        assertEquals(1142, s.statXp[4])
        var base = 1
        for (i in 0 until 98) {
            if (1142 >= GameSession.LEVEL_EXPERIENCE[i]) {
                base = i + 2
            }
        }
        assertEquals(base, s.statBase[4])
        assertEquals(1, s.statsReceived)

        // UPDATE_RUNENERGY / UPDATE_RUNWEIGHT / UPDATE_REBOOT_TIMER
        session.handle(ServerProt.UPDATE_RUNENERGY, Packet(byteArrayOf(72)))
        assertEquals(72, s.runEnergy)

        session.handle(ServerProt.UPDATE_RUNWEIGHT, Packet(byteArrayOf(0x12, 0x34)))
        assertEquals(0x1234, s.runWeight)

        session.handle(ServerProt.UPDATE_REBOOT_TIMER, Packet(byteArrayOf(0x39, 0x05)))
        assertEquals(0x0539 * 30, s.rebootTimer)

        // MESSAGE_GAME: gjstr text
        session.handle(ServerProt.MESSAGE_GAME, Packet("welcome to 377".toByteArray() + byteArrayOf(10)))
        assertEquals(listOf("game: welcome to 377"), s.messages.toList())

        assertEquals(6, s.messageCount)
        assertEquals(1, s.opcodeCounts["UPDATE_RUNENERGY"])
    }
}
