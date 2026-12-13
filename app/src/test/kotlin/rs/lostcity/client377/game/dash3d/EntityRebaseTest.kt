package rs.lostcity.client377.game.dash3d

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Zone-rebase parity (v0.31.37 "sliding/teleporting"): TS mapBuild shifts
 * every entity's route and pixel position by the base delta so a walk
 * rebuild keeps the scene anchored (the engine sends no re-anchor teleport
 * on a walk rebuild).
 */
class EntityRebaseTest {

    private fun store(): EntityUpdates {
        val groundh = Array(4) { Array(16) { IntArray(16) } }
        val mapl = Array(4) { Array(16) { ByteArray(16) } }
        return EntityUpdates(World(groundh, 16, 4, 16), groundh, mapl)
    }

    @Test
    fun rebaseShiftsPlayerRouteAndPixels() {
        val ents = store()
        ents.baseX = 100
        ents.baseZ = 110
        val lp = ents.localPlayer
        lp.teleport(true, 40, 42)
        val x0 = lp.x
        val z0 = lp.z

        ents.rebase(108, 118)

        assertEquals(32, lp.routeX[0])
        assertEquals(34, lp.routeZ[0])
        assertEquals(x0 - 8 * 128, lp.x)
        assertEquals(z0 - 8 * 128, lp.z)
        assertEquals(108, ents.baseX)
        assertEquals(118, ents.baseZ)
    }

    @Test
    fun rebaseShiftsWholeRouteQueue() {
        val ents = store()
        ents.baseX = 0
        ents.baseZ = 0
        val lp = ents.localPlayer
        // queue a small walk route: three queued steps ahead of the head
        lp.teleport(true, 20, 20)
        lp.moveCode(false, 4) // +x
        lp.moveCode(false, 4)
        assertEquals(2, lp.routeLength)

        ents.rebase(8, 0)

        // moveCode prepends: head is the newest step (22), tail the origin
        assertEquals(14, lp.routeX[0])
        assertEquals(13, lp.routeX[1])
        assertEquals(12, lp.routeX[2])
        assertEquals(20, lp.routeZ[0])
    }

    @Test
    fun rebaseSameBaseIsANoOp() {
        val ents = store()
        ents.baseX = 64
        ents.baseZ = 72
        val lp = ents.localPlayer
        lp.teleport(true, 10, 12)
        ents.rebase(64, 72)
        assertEquals(10, lp.routeX[0])
        assertEquals(12, lp.routeZ[0])
    }
}
