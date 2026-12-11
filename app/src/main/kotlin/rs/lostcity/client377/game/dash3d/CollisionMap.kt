package rs.lostcity.client377.game.dash3d

/**
 * Port of `dash3d/CollisionMap.ts` (+ `BuildArea` const enum).
 * A standard build area is 4×13×13 zones / 4×104×104 tiles.
 */
object BuildArea {
    const val LEVELS = 4
    const val SIZE = 13 shl 3
}

class CollisionMap {
    val startX: Int = 0
    val startZ: Int = 0
    val sizeX: Int = BuildArea.SIZE
    val sizeZ: Int = BuildArea.SIZE
    val flags = IntArray(sizeX * sizeZ)

    init {
        reset()
    }

    fun reset() {
        for (x in 0 until sizeX) {
            for (z in 0 until sizeZ) {
                val index = index(x, z)
                flags[index] = if (x == 0 || z == 0 || x == sizeX - 1 || z == sizeZ - 1) {
                    CollisionFlag._BOUNDS
                } else {
                    CollisionFlag._OPEN
                }
            }
        }
    }

    fun blockGround(tileX: Int, tileZ: Int) {
        flags[index(tileX - startX, tileZ - startZ)] = flags[index(tileX - startX, tileZ - startZ)] or CollisionFlag.WR_GRND
    }

    fun unblockGround(tileX: Int, tileZ: Int) {
        val i = index(tileX - startX, tileZ - startZ)
        flags[i] = flags[i] and CollisionFlag.WR_GRND.inv()
    }

    fun addLoc(tileX: Int, tileZ: Int, sizeX: Int, sizeZ: Int, angle: Int, blockrange: Boolean) {
        var flags = CollisionFlag.WALK_SCENERY
        if (blockrange) {
            flags = flags or CollisionFlag.VIS_SCENERY
        }

        val x = tileX - startX
        val z = tileZ - startZ

        var sx = sizeX
        var sz = sizeZ
        if (angle == LocAngle.NORTH || angle == LocAngle.SOUTH) {
            val tmp = sx
            sx = sz
            sz = tmp
        }

        for (tx in x until x + sx) {
            if (!(tx >= 0 && tx < this.sizeX)) {
                continue
            }
            for (tz in z until z + sz) {
                if (!(tz >= 0 && tz < this.sizeZ)) {
                    continue
                }
                addCMap(tx, tz, flags)
            }
        }
    }

    fun delLoc(tileX: Int, tileZ: Int, sizeX: Int, sizeZ: Int, angle: Int, blockrange: Boolean) {
        var flags = CollisionFlag.WALK_SCENERY
        if (blockrange) {
            flags = flags or CollisionFlag.VIS_SCENERY
        }

        val x = tileX - startX
        val z = tileZ - startZ

        var sx = sizeX
        var sz = sizeZ
        if (angle == LocAngle.NORTH || angle == LocAngle.SOUTH) {
            val tmp = sx
            sx = sz
            sz = tmp
        }

        for (tx in x until x + sx) {
            if (!(tx >= 0 && tx < this.sizeX)) {
                continue
            }
            for (tz in z until z + sz) {
                if (!(tz >= 0 && tz < this.sizeZ)) {
                    continue
                }
                remCMap(tx, tz, flags)
            }
        }
    }

    fun addWall(tileX: Int, tileZ: Int, shape: Int, angle: Int, blockrange: Boolean) {
        val x = tileX - startX
        val z = tileZ - startZ

        val west = if (blockrange) CollisionFlag.V_W else CollisionFlag.W_W
        val east = if (blockrange) CollisionFlag.V_E else CollisionFlag.W_E
        val north = if (blockrange) CollisionFlag.V_N else CollisionFlag.W_N
        val south = if (blockrange) CollisionFlag.V_S else CollisionFlag.W_S
        val northWest = if (blockrange) CollisionFlag.V_NW else CollisionFlag.W_NW
        val southEast = if (blockrange) CollisionFlag.V_SE else CollisionFlag.W_SE
        val northEast = if (blockrange) CollisionFlag.V_NE else CollisionFlag.W_NE
        val southWest = if (blockrange) CollisionFlag.V_SW else CollisionFlag.W_SW

        when (shape) {
            LocShape.WALL_STRAIGHT ->
                when (angle) {
                    LocAngle.WEST -> {
                        addCMap(x, z, west)
                        addCMap(x - 1, z, east)
                    }
                    LocAngle.NORTH -> {
                        addCMap(x, z, north)
                        addCMap(x, z + 1, south)
                    }
                    LocAngle.EAST -> {
                        addCMap(x, z, east)
                        addCMap(x + 1, z, west)
                    }
                    LocAngle.SOUTH -> {
                        addCMap(x, z, south)
                        addCMap(x, z - 1, north)
                    }
                }
            LocShape.WALL_DIAGONAL_CORNER, LocShape.WALL_SQUARE_CORNER ->
                when (angle) {
                    LocAngle.WEST -> {
                        addCMap(x, z, northWest)
                        addCMap(x - 1, z + 1, southEast)
                    }
                    LocAngle.NORTH -> {
                        addCMap(x, z, northEast)
                        addCMap(x + 1, z + 1, southWest)
                    }
                    LocAngle.EAST -> {
                        addCMap(x, z, southEast)
                        addCMap(x + 1, z - 1, northWest)
                    }
                    LocAngle.SOUTH -> {
                        addCMap(x, z, southWest)
                        addCMap(x - 1, z - 1, northEast)
                    }
                }
            LocShape.WALL_L ->
                when (angle) {
                    LocAngle.WEST -> {
                        addCMap(x, z, north or west)
                        addCMap(x - 1, z, east)
                        addCMap(x, z + 1, south)
                    }
                    LocAngle.NORTH -> {
                        addCMap(x, z, north or east)
                        addCMap(x, z + 1, south)
                        addCMap(x + 1, z, west)
                    }
                    LocAngle.EAST -> {
                        addCMap(x, z, south or east)
                        addCMap(x + 1, z, west)
                        addCMap(x, z - 1, north)
                    }
                    LocAngle.SOUTH -> {
                        addCMap(x, z, south or west)
                        addCMap(x, z - 1, north)
                        addCMap(x - 1, z, east)
                    }
                }
        }
        if (blockrange) {
            addWall(tileX, tileZ, shape, angle, false)
        }
    }

    fun delWall(tileX: Int, tileZ: Int, shape: Int, angle: Int, blockrange: Boolean) {
        val x = tileX - startX
        val z = tileZ - startZ

        val west = if (blockrange) CollisionFlag.V_W else CollisionFlag.W_W
        val east = if (blockrange) CollisionFlag.V_E else CollisionFlag.W_E
        val north = if (blockrange) CollisionFlag.V_N else CollisionFlag.W_N
        val south = if (blockrange) CollisionFlag.V_S else CollisionFlag.W_S
        val northWest = if (blockrange) CollisionFlag.V_NW else CollisionFlag.W_NW
        val southEast = if (blockrange) CollisionFlag.V_SE else CollisionFlag.W_SE
        val northEast = if (blockrange) CollisionFlag.V_NE else CollisionFlag.W_NE
        val southWest = if (blockrange) CollisionFlag.V_SW else CollisionFlag.W_SW

        when (shape) {
            LocShape.WALL_STRAIGHT ->
                when (angle) {
                    LocAngle.WEST -> {
                        remCMap(x, z, west)
                        remCMap(x - 1, z, east)
                    }
                    LocAngle.NORTH -> {
                        remCMap(x, z, north)
                        remCMap(x, z + 1, south)
                    }
                    LocAngle.EAST -> {
                        remCMap(x, z, east)
                        remCMap(x + 1, z, west)
                    }
                    LocAngle.SOUTH -> {
                        remCMap(x, z, south)
                        remCMap(x, z - 1, north)
                    }
                }
            LocShape.WALL_DIAGONAL_CORNER, LocShape.WALL_SQUARE_CORNER ->
                when (angle) {
                    LocAngle.WEST -> {
                        remCMap(x, z, northWest)
                        remCMap(x - 1, z + 1, southEast)
                    }
                    LocAngle.NORTH -> {
                        remCMap(x, z, northEast)
                        remCMap(x + 1, z + 1, southWest)
                    }
                    LocAngle.EAST -> {
                        remCMap(x, z, southEast)
                        remCMap(x + 1, z - 1, northWest)
                    }
                    LocAngle.SOUTH -> {
                        remCMap(x, z, southWest)
                        remCMap(x - 1, z - 1, northEast)
                    }
                }
            LocShape.WALL_L ->
                when (angle) {
                    LocAngle.WEST -> {
                        remCMap(x, z, north or west)
                        remCMap(x - 1, z, east)
                        remCMap(x, z + 1, south)
                    }
                    LocAngle.NORTH -> {
                        remCMap(x, z, north or east)
                        remCMap(x, z + 1, south)
                        remCMap(x + 1, z, west)
                    }
                    LocAngle.EAST -> {
                        remCMap(x, z, south or east)
                        remCMap(x + 1, z, west)
                        remCMap(x, z - 1, north)
                    }
                    LocAngle.SOUTH -> {
                        remCMap(x, z, south or west)
                        remCMap(x, z - 1, north)
                        remCMap(x - 1, z, east)
                    }
                }
        }
        if (blockrange) {
            delWall(tileX, tileZ, shape, angle, false)
        }
    }

    private fun addCMap(x: Int, z: Int, flags: Int) {
        val i = index(x, z)
        this.flags[i] = this.flags[i] or flags
    }

    private fun remCMap(x: Int, z: Int, flags: Int) {
        val i = index(x, z)
        this.flags[i] = this.flags[i] and (CollisionFlag._BOUNDS - flags)
    }

    /** TS `CollisionMap.testWall`: can the player reach a tile adjacent to this wall? */
    fun testWall(srcX: Int, srcZ: Int, dstX: Int, dstZ: Int, shape: Int, angle: Int): Boolean {
        if (srcX == dstX && srcZ == dstZ) {
            return true
        }

        val sx = srcX - startX
        val sz = srcZ - startZ
        val dx = dstX - startX
        val dz = dstZ - startZ
        val index = index(sx, sz)

        if (shape == LocShape.WALL_STRAIGHT) {
            when (angle) {
                LocAngle.WEST ->
                    if (sx == dx - 1 && sz == dz) {
                        return true
                    } else if (sx == dx && sz == dz + 1 && flags[index] and CollisionFlag.PL_WALK_S == CollisionFlag._OPEN) {
                        return true
                    } else if (sx == dx && sz == dz - 1 && flags[index] and CollisionFlag.PL_WALK_N == CollisionFlag._OPEN) {
                        return true
                    }
                LocAngle.NORTH ->
                    if (sx == dx && sz == dz + 1) {
                        return true
                    } else if (sx == dx - 1 && sz == dz && flags[index] and CollisionFlag.PL_WALK_E == CollisionFlag._OPEN) {
                        return true
                    } else if (sx == dx + 1 && sz == dz && flags[index] and CollisionFlag.PL_WALK_W == CollisionFlag._OPEN) {
                        return true
                    }
                LocAngle.EAST ->
                    if (sx == dx + 1 && sz == dz) {
                        return true
                    } else if (sx == dx && sz == dz + 1 && flags[index] and CollisionFlag.PL_WALK_S == CollisionFlag._OPEN) {
                        return true
                    } else if (sx == dx && sz == dz - 1 && flags[index] and CollisionFlag.PL_WALK_N == CollisionFlag._OPEN) {
                        return true
                    }
                LocAngle.SOUTH ->
                    if (sx == dx && sz == dz - 1) {
                        return true
                    } else if (sx == dx - 1 && sz == dz && flags[index] and CollisionFlag.PL_WALK_E == CollisionFlag._OPEN) {
                        return true
                    } else if (sx == dx + 1 && sz == dz && flags[index] and CollisionFlag.PL_WALK_W == CollisionFlag._OPEN) {
                        return true
                    }
            }
        } else if (shape == LocShape.WALL_L) {
            when (angle) {
                LocAngle.WEST ->
                    if (sx == dx - 1 && sz == dz) {
                        return true
                    } else if (sx == dx && sz == dz + 1) {
                        return true
                    } else if (sx == dx + 1 && sz == dz && flags[index] and CollisionFlag.PL_WALK_W == CollisionFlag._OPEN) {
                        return true
                    } else if (sx == dx && sz == dz - 1 && flags[index] and CollisionFlag.PL_WALK_N == CollisionFlag._OPEN) {
                        return true
                    }
                LocAngle.NORTH ->
                    if (sx == dx - 1 && sz == dz && flags[index] and CollisionFlag.PL_WALK_E == CollisionFlag._OPEN) {
                        return true
                    } else if (sx == dx && sz == dz + 1) {
                        return true
                    } else if (sx == dx + 1 && sz == dz) {
                        return true
                    } else if (sx == dx && sz == dz - 1 && flags[index] and CollisionFlag.PL_WALK_N == CollisionFlag._OPEN) {
                        return true
                    }
                LocAngle.EAST ->
                    if (sx == dx - 1 && sz == dz && flags[index] and CollisionFlag.PL_WALK_E == CollisionFlag._OPEN) {
                        return true
                    } else if (sx == dx && sz == dz + 1 && flags[index] and CollisionFlag.PL_WALK_S == CollisionFlag._OPEN) {
                        return true
                    } else if (sx == dx + 1 && sz == dz) {
                        return true
                    } else if (sx == dx && sz == dz - 1) {
                        return true
                    }
                LocAngle.SOUTH ->
                    if (sx == dx - 1 && sz == dz) {
                        return true
                    } else if (sx == dx && sz == dz + 1 && flags[index] and CollisionFlag.PL_WALK_S == CollisionFlag._OPEN) {
                        return true
                    } else if (sx == dx + 1 && sz == dz && flags[index] and CollisionFlag.PL_WALK_W == CollisionFlag._OPEN) {
                        return true
                    } else if (sx == dx && sz == dz - 1) {
                        return true
                    }
            }
        } else if (shape == LocShape.WALL_DIAGONAL) {
            if (sx == dx && sz == dz + 1 && flags[index] and CollisionFlag.W_S == CollisionFlag._OPEN) {
                return true
            } else if (sx == dx && sz == dz - 1 && flags[index] and CollisionFlag.W_N == CollisionFlag._OPEN) {
                return true
            } else if (sx == dx - 1 && sz == dz && flags[index] and CollisionFlag.W_E == CollisionFlag._OPEN) {
                return true
            } else if (sx == dx + 1 && sz == dz && flags[index] and CollisionFlag.W_W == CollisionFlag._OPEN) {
                return true
            }
        }
        return false
    }

    /** TS `CollisionMap.testWDecor`: approach test for wall decorations. */
    fun testWDecor(srcX: Int, srcZ: Int, dstX: Int, dstZ: Int, shape: Int, angle: Int): Boolean {
        if (srcX == dstX && srcZ == dstZ) {
            return true
        }

        val sx = srcX - startX
        val sz = srcZ - startZ
        val dx = dstX - startX
        val dz = dstZ - startZ
        val index = index(sx, sz)

        var angle1 = angle
        if (shape == LocShape.WALLDECOR_DIAGONAL_OFFSET || shape == LocShape.WALLDECOR_DIAGONAL_NOOFFSET) {
            if (shape == LocShape.WALLDECOR_DIAGONAL_NOOFFSET) {
                angle1 = (angle1 + 2) and 0x3
            }

            when (angle1) {
                LocAngle.WEST ->
                    if (sx == dx + 1 && sz == dz && flags[index] and CollisionFlag.W_W == CollisionFlag._OPEN) {
                        return true
                    } else if (sx == dx && sz == dz - 1 && flags[index] and CollisionFlag.W_N == CollisionFlag._OPEN) {
                        return true
                    }
                LocAngle.NORTH ->
                    if (sx == dx - 1 && sz == dz && flags[index] and CollisionFlag.W_E == CollisionFlag._OPEN) {
                        return true
                    } else if (sx == dx && sz == dz - 1 && flags[index] and CollisionFlag.W_N == CollisionFlag._OPEN) {
                        return true
                    }
                LocAngle.EAST ->
                    if (sx == dx - 1 && sz == dz && flags[index] and CollisionFlag.W_E == CollisionFlag._OPEN) {
                        return true
                    } else if (sx == dx && sz == dz + 1 && flags[index] and CollisionFlag.W_S == CollisionFlag._OPEN) {
                        return true
                    }
                LocAngle.SOUTH ->
                    if (sx == dx + 1 && sz == dz && flags[index] and CollisionFlag.W_W == CollisionFlag._OPEN) {
                        return true
                    } else if (sx == dx && sz == dz + 1 && flags[index] and CollisionFlag.W_S == CollisionFlag._OPEN) {
                        return true
                    }
            }
        } else if (shape == LocShape.WALLDECOR_DIAGONAL_BOTH) {
            if (sx == dx && sz == dz + 1 && flags[index] and CollisionFlag.W_S == CollisionFlag._OPEN) {
                return true
            } else if (sx == dx && sz == dz - 1 && flags[index] and CollisionFlag.W_N == CollisionFlag._OPEN) {
                return true
            } else if (sx == dx - 1 && sz == dz && flags[index] and CollisionFlag.W_E == CollisionFlag._OPEN) {
                return true
            } else if (sx == dx + 1 && sz == dz && flags[index] and CollisionFlag.W_W == CollisionFlag._OPEN) {
                return true
            }
        }
        return false
    }

    /** TS `CollisionMap.testLoc`: approach test for a multi-tile loc footprint. */
    fun testLoc(srcX: Int, srcZ: Int, dstX: Int, dstZ: Int, dstSizeX: Int, dstSizeZ: Int, forceapproach: Int): Boolean {
        val maxX = dstX + dstSizeX - 1
        val maxZ = dstZ + dstSizeZ - 1
        val index = index(srcX - startX, srcZ - startZ)

        if (srcX >= dstX && srcX <= maxX && srcZ >= dstZ && srcZ <= maxZ) {
            return true
        } else if (srcX == dstX - 1 && srcZ >= dstZ && srcZ <= maxZ && flags[index] and CollisionFlag.W_E == CollisionFlag._OPEN && forceapproach and DirectionFlag.WEST == CollisionFlag._OPEN) {
            return true
        } else if (srcX == maxX + 1 && srcZ >= dstZ && srcZ <= maxZ && flags[index] and CollisionFlag.W_W == CollisionFlag._OPEN && forceapproach and DirectionFlag.EAST == CollisionFlag._OPEN) {
            return true
        } else if (srcZ == dstZ - 1 && srcX >= dstX && srcX <= maxX && flags[index] and CollisionFlag.W_N == CollisionFlag._OPEN && forceapproach and DirectionFlag.SOUTH == CollisionFlag._OPEN) {
            return true
        } else if (srcZ == maxZ + 1 && srcX >= dstX && srcX <= maxX && flags[index] and CollisionFlag.W_S == CollisionFlag._OPEN && forceapproach and DirectionFlag.NORTH == CollisionFlag._OPEN) {
            return true
        }
        return false
    }

    companion object {
        fun index(x: Int, z: Int): Int = x * BuildArea.SIZE + z
    }
}
