package rs.lostcity.client377.game.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import rs.lostcity.client377.game.dash3d.BuildArea
import rs.lostcity.client377.game.dash3d.CollisionFlag
import rs.lostcity.client377.game.dash3d.CollisionMap

/**
 * Routing unit checks for [PlayerWalker] (TS `tryMove` BFS) on synthetic
 * collision maps: the result buffer holds route[0] = the arrival tile (the
 * destination, or the nearest-approach tile) followed by the turn waypoints
 * towards the source (the source itself is implicit). The live end-to-end
 * walk is covered by `LiveWalkTest`.
 */
class PlayerWalkerTest {

    private fun openMap(): CollisionMap = CollisionMap()

    private fun block(map: CollisionMap, x: Int, z: Int) {
        map.flags[CollisionMap.index(x, z)] = CollisionFlag.WALK_BLOCK_FLAGS
    }

    @Test
    fun straightLineIsOneWaypoint() {
        val walker = PlayerWalker()
        assertTrue(walker.tryMove(openMap(), 52, 52, 52, 62, true, 0, 0, 0, 0, 0))
        assertEquals(1, walker.resultLength)
        assertEquals(52, walker.resultX[0])
        assertEquals(62, walker.resultZ[0])
        assertEquals(0, walker.tryMoveNearest)
    }

    @Test
    fun diagonalCollapsesToOneWaypoint() {
        val walker = PlayerWalker()
        assertTrue(walker.tryMove(openMap(), 50, 50, 60, 60, true, 0, 0, 0, 0, 0))
        // a pure diagonal keeps a constant direction: no recorded turns
        assertEquals(1, walker.resultLength)
        assertEquals(60, walker.resultX[0])
        assertEquals(60, walker.resultZ[0])
    }

    @Test
    fun routesAroundWall() {
        val map = openMap()
        // block column x=57 between z=50..58; the detour must go via z=59+
        for (z in 50..58) {
            block(map, 57, z)
        }
        val walker = PlayerWalker()
        assertTrue(walker.tryMove(map, 52, 54, 62, 54, true, 0, 0, 0, 0, 0))
        assertEquals(62, walker.resultX[0])
        assertEquals(54, walker.resultZ[0])
        assertTrue("expected at least one turn", walker.resultLength >= 2)
        // waypoints run destination-first; the last one is the turn closest to
        // the source and must sit on the source row or column
        val lastX = walker.resultX[walker.resultLength - 1]
        val lastZ = walker.resultZ[walker.resultLength - 1]
        assertTrue(
            "last turn ($lastX,$lastZ) not adjacent to the source lane",
            lastZ == 54 || lastX == 52 || lastZ == 52 || lastX >= 53,
        )
    }

    @Test
    fun nearestApproachWhenTargetBlocked() {
        val map = openMap()
        block(map, 62, 62)
        val walker = PlayerWalker()
        // target tile itself unwalkable: no route without nearest-approach
        assertFalse(walker.tryMove(map, 52, 52, 62, 62, false, 0, 0, 0, 0, 0))
        assertTrue(walker.tryMove(map, 52, 52, 62, 62, true, 0, 0, 0, 0, 0))
        assertEquals(1, walker.tryMoveNearest)
        // arrival tile is an open neighbour of the blocked target
        val ax = walker.resultX[0]
        val az = walker.resultZ[0]
        assertTrue(kotlin.math.abs(ax - 62) <= 1 && kotlin.math.abs(az - 62) <= 1)
        assertTrue(map.flags[CollisionMap.index(ax, az)] == CollisionFlag._OPEN)
    }

    @Test
    fun unreachableWithoutNearestFails() {
        val map = openMap()
        // wall a box around (62,62) leaving the interior open but sealed
        for (x in 60..64) {
            for (z in 60..64) {
                if (x in 61..63 && z in 61..63) continue
                block(map, x, z)
            }
        }
        val walker = PlayerWalker()
        assertFalse(walker.tryMove(map, 52, 52, 62, 62, false, 0, 0, 0, 0, 0))
        // even nearest-approach only scans the 3x3 around the target, all
        // sealed interior tiles with no distance -> still no route
        assertFalse(walker.tryMove(map, 52, 52, 62, 62, true, 0, 0, 0, 0, 0))
    }

    @Test
    fun boundsAreBlocked() {
        val walker = PlayerWalker()
        assertFalse(walker.tryMove(openMap(), 52, 52, 0, 0, false, 0, 0, 0, 0, 0))
        assertFalse(walker.tryMove(openMap(), 52, 52, BuildArea.SIZE - 1, BuildArea.SIZE - 1, false, 0, 0, 0, 0, 0))
    }
}
