package rs.lostcity.client377.game.constants

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The fork tables were extracted from the live 289 engine's
 * ServerGameProt/ServerGameZoneProt/ClientGameProt (scape, Dec 2026); pin
 * the collisions where raw numbers mean different packets per revision.
 */
class Legacy289Test {
    @Test
    fun serverOpRemap() {
        assertEquals(222, Legacy289.canon(219)) // REBUILD_NORMAL (377 222)
        assertEquals(4, Legacy289.LEGACY_SIZES[219])
        assertEquals(71, Legacy289.canon(65)) // NPC_INFO
        assertEquals(-2, Legacy289.LEGACY_SIZES[65])
        assertEquals(90, Legacy289.canon(188)) // PLAYER_INFO
        assertEquals(232, Legacy289.canon(59)) // IF_SETTEXT
        assertEquals(-2, Legacy289.LEGACY_SIZES[59])
        assertEquals(76, Legacy289.canon(253)) // LAST_LOGIN_INFO at len 10 (289)
        assertEquals(10, Legacy289.LEGACY_SIZES[253])
        assertEquals(249, Legacy289.canon(29)) // MIDI_JINGLE at len 4 (289)
        assertEquals(4, Legacy289.LEGACY_SIZES[29])
        assertEquals(-1, Legacy289.canon(157)) // fork never sends 377 SET_PLAYER_OP raw
    }

    @Test
    fun revisionCollisionRows() {
        // raw 21 is 377 IF_SETOBJECT but 289 SET_PLAYER_OP
        assertEquals(157, Legacy289.canon(21))
        // raw 18 is 377 IF_SETROTATION but 289 IF_SETOBJECT
        assertEquals(21, Legacy289.canon(18))
        // zone raw 106 is 377 OBJ_REVEAL but 289 LOC_ANIM
        assertEquals(142, Legacy289.zoneCanon(106))
        assertEquals(107, Legacy289.zoneCanon(60)) // OBJ_ADD
    }

    @Test
    fun outboundRemap() {
        assertEquals(234, Legacy289.outbound(ClientProt.MOVE_GAMECLICK))
        assertEquals(67, Legacy289.outbound(ClientProt.MOVE_OPCLICK))
        assertEquals(86, Legacy289.outbound(ClientProt.IF_BUTTON))
        assertEquals(181, Legacy289.outbound(ClientProt.NO_TIMEOUT))
        assertEquals(156, Legacy289.outbound(ClientProt.MESSAGE_PUBLIC))
        // 377-only packets must not go on the wire
        assertEquals(-1, Legacy289.outbound(ClientProt.RESUME_P_NAMEDIALOG))
    }
}
