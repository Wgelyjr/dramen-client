package rs.lostcity.client377.game.dash3d

/** Port of `dash3d/LocShape.ts` (enum members used by config decoding). */
object LocShape {
    const val WALL_STRAIGHT = 0
    const val WALL_DIAGONAL_CORNER = 1
    const val WALL_L = 2
    const val WALL_SQUARE_CORNER = 3
    const val WALLDECOR_STRAIGHT_NOOFFSET = 4
    const val WALLDECOR_STRAIGHT_OFFSET = 5
    const val WALLDECOR_DIAGONAL_OFFSET = 6
    const val WALLDECOR_DIAGONAL_NOOFFSET = 7
    const val WALLDECOR_DIAGONAL_BOTH = 8
    const val WALL_DIAGONAL = 9
    const val CENTREPIECE_STRAIGHT = 10
    const val CENTREPIECE_DIAGONAL = 11
    const val ROOF_STRAIGHT = 12
    const val ROOF_DIAGONAL_WITH_ROOFEDGE = 13
    const val ROOF_DIAGONAL = 14
    const val ROOF_L_CONCAVE = 15
    const val ROOF_L_CONVEX = 16
    const val ROOF_FLAT = 17
    const val ROOFEDGE_STRAIGHT = 18
    const val ROOFEDGE_DIAGONAL_CORNER = 19
    const val ROOFEDGE_L = 20
    const val ROOFEDGE_SQUARE_CORNER = 21
    const val GROUND_DECOR = 22
}

/** Port of `dash3d/LocAngle.ts`. */
object LocAngle {
    const val WEST = 0
    const val NORTH = 1
    const val EAST = 2
    const val SOUTH = 3
}

/** Port of `dash3d/LocShape.ts` `LOC_SHAPE_TO_LAYER`. */
val LOC_SHAPE_TO_LAYER = intArrayOf(
    LocLayer.WALL, LocLayer.WALL, LocLayer.WALL, LocLayer.WALL,

    LocLayer.WALL_DECOR, LocLayer.WALL_DECOR, LocLayer.WALL_DECOR, LocLayer.WALL_DECOR, LocLayer.WALL_DECOR,

    LocLayer.GROUND, LocLayer.GROUND, LocLayer.GROUND, LocLayer.GROUND, LocLayer.GROUND, LocLayer.GROUND,
    LocLayer.GROUND, LocLayer.GROUND, LocLayer.GROUND, LocLayer.GROUND, LocLayer.GROUND, LocLayer.GROUND,
    LocLayer.GROUND,

    LocLayer.GROUND_DECOR,
)
