package rs.lostcity.client377.game.dash3d

/**
 * Port of the remaining dash3d const enums (`LocLayer/MapFlag/
 * TerrainOverlayShape/CollisionFlag/DirectionFlag.ts`); `LocAngle` and
 * `LocShape` live in `LocShape.kt`.
 */
object LocLayer {
    const val WALL = 0
    const val WALL_DECOR = 1
    const val GROUND = 2
    const val GROUND_DECOR = 3
}

object MapFlag {
    const val Block = 0x1
    const val LinkBelow = 0x2
    const val RemoveRoof = 0x4
    const val VisBelow = 0x8
    const val ForceHighDetail = 0x10
}

object TerrainOverlayShape {
    const val PLAIN = 0
    const val DIAGONAL = 1
    const val LEFT_SEMI_DIAGONAL_SMALL = 2
    const val RIGHT_SEMI_DIAGONAL_SMALL = 3
    const val LEFT_SEMI_DIAGONAL_BIG = 4
    const val RIGHT_SEMI_DIAGONAL_BIG = 5
    const val HALF_SQUARE = 6
    const val CORNER_SMALL = 7
    const val CORNER_BIG = 8
    const val FAN_SMALL = 9
    const val FAN_BIG = 10
    const val TRAPEZIUM = 11
}

object CollisionFlag {
    const val _OPEN = 0

    const val W_NW = 0x1
    const val W_N = 0x2
    const val W_NE = 0x4
    const val W_E = 0x8
    const val W_SE = 0x10
    const val W_S = 0x20
    const val W_SW = 0x40
    const val W_W = 0x80
    const val WALK_BLOCK_FLAGS = 0xFF
    const val WALK_SCENERY = 0x100

    const val V_NW = 0x200
    const val V_N = 0x400
    const val V_NE = 0x800
    const val V_E = 0x1000
    const val V_SE = 0x2000
    const val V_S = 0x4000
    const val V_SW = 0x8000
    const val V_W = 0x10000
    const val VIS_BLOCK_FLAGS = 0x1FE00
    const val VIS_SCENERY = 0x20000

    const val WR_GROUND_DECOR = 0x40000
    const val BLOCK_NPCS_AND_PLAYERS = 0x80000
    const val ROOF = 0x100000
    const val WR_GRND = 0x200000

    const val SQ_BLOCKED = 0x280100
    const val PL_WALK_N = 0x280102
    const val PL_WALK_E = 0x280108
    const val PL_WALK_NE = 0x28010E
    const val PL_WALK_S = 0x280120
    const val PL_WALK_SE = 0x280138
    const val PL_WALK_W = 0x280180
    const val PL_WALK_NW = 0x280183
    const val PL_WALK_SW = 0x2801E0

    const val MULTIWAY = 0x400000
    const val FREEMAP = 0x800000
    const val UNLOADED = 0x1000000
    const val NPCS_OR_PLAYERS = 0x2000000

    const val _BOUNDS = 0xFFFFFF
}

object DirectionFlag {
    const val NORTH = 0x1
    const val EAST = 0x2
    const val SOUTH = 0x4
    const val WEST = 0x8
}
