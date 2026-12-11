package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.datastruct.Linkable

/**
 * Port of the `dash3d` world-tile entity records (`Square/Wall/Decor/
 * GroundDecor/GroundObject/Sprite/QuickGround/Occlude.ts`) — data-only
 * classes written by [World] setters during `ClientBuild` and read by the
 * renderer.
 */

class Square(val level0: Int, val x: Int, val z: Int) : Linkable() {
    var level: Int = level0
    val originalLevel: Int = level0

    val sprites = arrayOfNulls<Sprite>(5)
    val spriteSpan = IntArray(5)

    var quickGround: QuickGround? = null
    var ground: Ground? = null
    var wall: Wall? = null
    var decor: Decor? = null
    var groundDecor: GroundDecor? = null
    var groundObject: GroundObject? = null
    var linkedSquare: Square? = null
    var spriteCount: Int = 0
    var spriteSpans: Int = 0
    var drawLevel: Int = 0
    var drawFront: Boolean = false
    var drawBack: Boolean = false
    var drawSprites: Boolean = false
    var cornerSides: Int = 0
    var sidesBeforeCorner: Int = 0
    var sidesAfterCorner: Int = 0
    var backWallTypes: Int = 0
}

class Wall(
    val y: Int, val x: Int, val z: Int,
    val angle1: Int, val angle2: Int,
    var model1: ModelSource?, var model2: ModelSource?,
    val typecode: Int, val typecode2: Int,
)

class Decor(
    val y: Int, var x: Int, var z: Int,
    val wshape: Int, val angle: Int,
    var model: ModelSource,
    val typecode: Int, val typecode2: Int,
)

class GroundDecor(
    val y: Int, val x: Int, val z: Int,
    var model: ModelSource?,
    val typecode: Int, val typecode2: Int,
)

class GroundObject(
    val y: Int, val x: Int, val z: Int,
    val topObj: ModelSource?, val middleObj: ModelSource?, val bottomObj: ModelSource?,
    val typecode: Int, val height: Int,
)

class Sprite(
    var level: Int,
    val y: Int, val x: Int, val z: Int,
    var model: ModelSource?,
    val yaw: Int,
    val minTileX: Int, val maxTileX: Int,
    val minTileZ: Int, val maxTileZ: Int,
    val typecode: Int, val typecode2: Int,
) {
    var distance: Int = 0
    var cycle: Int = 0
}

class QuickGround(
    val colourSW: Int, val colourSE: Int, val colourNE: Int, val colourNW: Int,
    val texture: Int,
    val minimapRgb: Int,
    val flat: Boolean,
)

class Occlude(
    val minTileX: Int, val maxTileX: Int,
    val minTileZ: Int, val maxTileZ: Int,
    val type: Int,
    val minX: Int, val maxX: Int,
    val minZ: Int, val maxZ: Int,
    val minY: Int, val maxY: Int,
) {
    var mode: Int = 0
    var minDeltaX: Int = 0
    var maxDeltaX: Int = 0
    var minDeltaZ: Int = 0
    var maxDeltaZ: Int = 0
    var minDeltaY: Int = 0
    var maxDeltaY: Int = 0
}
