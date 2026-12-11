package rs.lostcity.client377.game.client

import rs.lostcity.client377.game.dash3d.BuildArea
import rs.lostcity.client377.game.dash3d.CollisionFlag
import rs.lostcity.client377.game.dash3d.CollisionMap
import rs.lostcity.client377.game.dash3d.DirectionFlag
import rs.lostcity.client377.game.dash3d.LocShape

/**
 * Client-side walk routing (port of TS `Client.tryMove`): BFS over the
 * zone [CollisionMap] from the player tile to the clicked tile (or the
 * nearest approach to it), yielding the turn waypoints the `MOVE_GAMECLICK`
 * packet carries. [resultX]/[resultZ] are route[0]-ordered (destination
 * first), matching the TS buffers the movement encoder reads.
 */
class PlayerWalker {
    val resultX = IntArray(BUF)
    val resultZ = IntArray(BUF)
    var resultLength = 0
        private set

    /** TS `tryMoveNearest` — 1 when the route ends at a nearest-approach tile. */
    var tryMoveNearest = 0
        private set

    /**
     * TS `tryMove(srcX, srcZ, dx, dz, tryNearest, locWidth, locLength,
     * locAngle, locShape, forceapproach, type)` minus the packet emit (the
     * caller encodes). Returns false when no route (not even a nearest
     * approach) exists.
     */
    fun tryMove(
        collisionMap: CollisionMap,
        srcX: Int,
        srcZ: Int,
        dx: Int,
        dz: Int,
        tryNearest: Boolean,
        locWidth: Int,
        locLength: Int,
        locAngle: Int,
        locShape: Int,
        forceapproach: Int,
    ): Boolean {
        val sceneWidth = BuildArea.SIZE
        val sceneLength = BuildArea.SIZE
        for (x in 0 until sceneWidth) {
            for (z in 0 until sceneLength) {
                val index = CollisionMap.index(x, z)
                dirMap[index] = 0
                distMap[index] = 99999999
            }
        }

        var x = srcX
        var z = srcZ

        val srcIndex = CollisionMap.index(srcX, srcZ)
        dirMap[srcIndex] = 99
        distMap[srcIndex] = 0

        var steps = 0
        var length = 0

        queueX[steps] = srcX
        queueZ[steps++] = srcZ

        var arrived = false
        val bufferSize = queueX.size
        val flags = collisionMap.flags

        while (length != steps) {
            x = queueX[length]
            z = queueZ[length]
            length = (length + 1) % bufferSize

            if (x == dx && z == dz) {
                arrived = true
                break
            }

            if (locShape != LocShape.WALL_STRAIGHT) {
                if ((locShape < LocShape.WALLDECOR_STRAIGHT_OFFSET || locShape == LocShape.CENTREPIECE_STRAIGHT) &&
                    collisionMap.testWall(x, z, dx, dz, locShape - 1, locAngle)
                ) {
                    arrived = true
                    break
                }

                if (locShape < LocShape.CENTREPIECE_STRAIGHT &&
                    collisionMap.testWDecor(x, z, dx, dz, locShape - 1, locAngle)
                ) {
                    arrived = true
                    break
                }
            }

            if (locWidth != 0 && locLength != 0 &&
                collisionMap.testLoc(x, z, dx, dz, locWidth, locLength, forceapproach)
            ) {
                arrived = true
                break
            }

            val nextCost = distMap[CollisionMap.index(x, z)] + 1
            var index = CollisionMap.index(x - 1, z)
            if (x > 0 && dirMap[index] == 0 && flags[index] and CollisionFlag.PL_WALK_E == CollisionFlag._OPEN) {
                queueX[steps] = x - 1
                queueZ[steps] = z
                steps = (steps + 1) % bufferSize
                dirMap[index] = 2
                distMap[index] = nextCost
            }

            index = CollisionMap.index(x + 1, z)
            if (x < sceneWidth - 1 && dirMap[index] == 0 && flags[index] and CollisionFlag.PL_WALK_W == CollisionFlag._OPEN) {
                queueX[steps] = x + 1
                queueZ[steps] = z
                steps = (steps + 1) % bufferSize
                dirMap[index] = 8
                distMap[index] = nextCost
            }

            index = CollisionMap.index(x, z - 1)
            if (z > 0 && dirMap[index] == 0 && flags[index] and CollisionFlag.PL_WALK_N == CollisionFlag._OPEN) {
                queueX[steps] = x
                queueZ[steps] = z - 1
                steps = (steps + 1) % bufferSize
                dirMap[index] = 1
                distMap[index] = nextCost
            }

            index = CollisionMap.index(x, z + 1)
            if (z < sceneLength - 1 && dirMap[index] == 0 && flags[index] and CollisionFlag.PL_WALK_S == CollisionFlag._OPEN) {
                queueX[steps] = x
                queueZ[steps] = z + 1
                steps = (steps + 1) % bufferSize
                dirMap[index] = 4
                distMap[index] = nextCost
            }

            index = CollisionMap.index(x - 1, z - 1)
            if (x > 0 && z > 0 && dirMap[index] == 0 &&
                flags[index] and CollisionFlag.PL_WALK_NE == 0 &&
                flags[CollisionMap.index(x - 1, z)] and CollisionFlag.PL_WALK_E == CollisionFlag._OPEN &&
                flags[CollisionMap.index(x, z - 1)] and CollisionFlag.PL_WALK_N == CollisionFlag._OPEN
            ) {
                queueX[steps] = x - 1
                queueZ[steps] = z - 1
                steps = (steps + 1) % bufferSize
                dirMap[index] = 3
                distMap[index] = nextCost
            }

            index = CollisionMap.index(x + 1, z - 1)
            if (x < sceneWidth - 1 && z > 0 && dirMap[index] == 0 &&
                flags[index] and CollisionFlag.PL_WALK_NW == 0 &&
                flags[CollisionMap.index(x + 1, z)] and CollisionFlag.PL_WALK_W == CollisionFlag._OPEN &&
                flags[CollisionMap.index(x, z - 1)] and CollisionFlag.PL_WALK_N == CollisionFlag._OPEN
            ) {
                queueX[steps] = x + 1
                queueZ[steps] = z - 1
                steps = (steps + 1) % bufferSize
                dirMap[index] = 9
                distMap[index] = nextCost
            }

            index = CollisionMap.index(x - 1, z + 1)
            if (x > 0 && z < sceneLength - 1 && dirMap[index] == 0 &&
                flags[index] and CollisionFlag.PL_WALK_SE == 0 &&
                flags[CollisionMap.index(x - 1, z)] and CollisionFlag.PL_WALK_E == CollisionFlag._OPEN &&
                flags[CollisionMap.index(x, z + 1)] and CollisionFlag.PL_WALK_S == CollisionFlag._OPEN
            ) {
                queueX[steps] = x - 1
                queueZ[steps] = z + 1
                steps = (steps + 1) % bufferSize
                dirMap[index] = 6
                distMap[index] = nextCost
            }

            index = CollisionMap.index(x + 1, z + 1)
            if (x < sceneWidth - 1 && z < sceneLength - 1 && dirMap[index] == 0 &&
                flags[index] and CollisionFlag.PL_WALK_SW == 0 &&
                flags[CollisionMap.index(x + 1, z)] and CollisionFlag.PL_WALK_W == CollisionFlag._OPEN &&
                flags[CollisionMap.index(x, z + 1)] and CollisionFlag.PL_WALK_S == CollisionFlag._OPEN
            ) {
                queueX[steps] = x + 1
                queueZ[steps] = z + 1
                steps = (steps + 1) % bufferSize
                dirMap[index] = 12
                distMap[index] = nextCost
            }
        }

        tryMoveNearest = 0

        if (!arrived) {
            if (tryNearest) {
                var min = 100
                for (padding in 1 until 2) {
                    for (px in dx - padding..dx + padding) {
                        for (pz in dz - padding..dz + padding) {
                            val index = CollisionMap.index(px, pz)
                            if (px >= 0 && pz >= 0 && px < BuildArea.SIZE && pz < BuildArea.SIZE && distMap[index] < min) {
                                min = distMap[index]
                                x = px
                                z = pz
                                tryMoveNearest = 1
                                arrived = true
                            }
                        }
                    }

                    if (arrived) {
                        break
                    }
                }
            }

            if (!arrived) {
                return false
            }
        }

        length = 0
        resultX[length] = x
        resultZ[length++] = z

        var dir = dirMap[CollisionMap.index(x, z)]
        var next = dir
        while (x != srcX || z != srcZ) {
            if (next != dir) {
                dir = next
                resultX[length] = x
                resultZ[length++] = z
            }

            if (next and DirectionFlag.EAST != 0) {
                x++
            } else if (next and DirectionFlag.WEST != 0) {
                x--
            }

            if (next and DirectionFlag.NORTH != 0) {
                z++
            } else if (next and DirectionFlag.SOUTH != 0) {
                z--
            }

            next = dirMap[CollisionMap.index(x, z)]
        }

        resultLength = length
        return true
    }

    /** TS `routeX/routeZ/dirMap/distMap` scratch buffers (build-area sized). */
    private val queueX = IntArray(BUF)
    private val queueZ = IntArray(BUF)
    private val dirMap = IntArray(BuildArea.SIZE * BuildArea.SIZE)
    private val distMap = IntArray(BuildArea.SIZE * BuildArea.SIZE)

    companion object {
        /**
         * TS `Client.routeX` — the BFS ring + waypoint buffer (10-slot ring was
         * the first attempt and collapses: a zone BFS needs up to 10 400
         * enqueues).
         */
        const val BUF = 4000
    }
}
