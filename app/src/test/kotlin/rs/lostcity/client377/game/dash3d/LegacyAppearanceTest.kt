package rs.lostcity.client377.game.dash3d

import org.junit.Assert.assertEquals
import org.junit.Test
import rs.lostcity.client377.game.datastruct.JString
import rs.lostcity.client377.game.io.Packet

/**
 * The 289 fork appearance blob carries ONE headicon byte (an icon index)
 * where 377 carries prayer+skull bytes (webclient ClientPlayer.setAppearance,
 * scape Dec 2026); a misparse overruns the blob and derails the whole
 * entity stream (the `pos:8 psize:58` login crash).
 */
class LegacyAppearanceTest {

    private fun build289(): ByteArray {
        val out = Packet(64)
        out.p1(0) // gender
        out.p1(2) // headicons (icon index)
        // 12 equip slots: bare legs/chest, boots, robe, staff, amulet, none...
        out.p2(0x200 + 9 + 1) // legs   (body)
        out.p2(0x200 + 5 + 1) // head
        out.p2(0x200 + 10 + 1)
        out.p2(0x200 + 22 + 1)
        out.p2(0x200 + 20 + 1)
        out.p1(0)
        out.p2(0x200 + 1)
        out.p1(0)
        out.p1(0)
        out.p1(0)
        out.p1(0)
        out.p1(0)
        for (i in 0 until 5) out.p1(i) // colours
        for (i in 0 until 7) out.p2(1426 + i) // anims
        val userhash = JString.toUserhash("ktdev")
        out.p4((userhash shr 32).toInt())
        out.p4(userhash.toInt())
        out.p1(3) // combat
        out.p2(50) // skill
        return out.data.copyOf(out.pos)
    }

    @Test
    fun legacyBlobParsesWithOneHeadiconByte() {
        legacyEntityWire = true
        try {
            val p = ClientPlayer()
            p.setAppearance(Packet(build289()))
            assertEquals(0, p.gender)
            assertEquals(2, p.headicons)
            assertEquals("Ktdev", p.name)
            assertEquals(3, p.combatLevel)
            assertEquals(50, p.skillLevel)
            assertEquals(1426, p.readyanim)
        } finally {
            legacyEntityWire = false
        }
    }
}
