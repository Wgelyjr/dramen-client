package rs.lostcity.client377.game.dash3d

/** Port of `dash3d/Ground.ts` (constructor geometry; render path is v0.15+). */
class Ground(
    x: Int, z: Int,
    shape: Int, rotation: Int,
    texture: Int,
    heightSW: Int, heightSE: Int, heightNE: Int, heightNW: Int,
    colourSW: Int, colourSE: Int, colourNE: Int, colourNW: Int,
    colour2SW: Int, colour2SE: Int, colour2NE: Int, colour2NW: Int,
    underlay: Int, overlay: Int,
) {
    val vertexX: IntArray
    val vertexY: IntArray
    val vertexZ: IntArray
    val faceColourA: IntArray
    val faceColourB: IntArray
    val faceColourC: IntArray
    val faceVertexA: IntArray
    val faceVertexB: IntArray
    val faceVertexC: IntArray
    val faceTexture: IntArray?
    val flat: Boolean
    val minimapOverlay: Int
    val minimapUnderlay: Int
    val overlayShape: Int
    val overlayRotation: Int

    init {
        flat = !(heightSW != heightSE || heightSW != heightNE || heightSW != heightNW)
        overlayShape = shape
        overlayRotation = rotation
        minimapUnderlay = underlay
        minimapOverlay = overlay

        val points = DEF_SHAPE_P[shape]
        val vertexCount = points.size
        vertexX = IntArray(vertexCount)
        vertexY = IntArray(vertexCount)
        vertexZ = IntArray(vertexCount)
        val primaryColours = IntArray(vertexCount)
        val secondaryColours = IntArray(vertexCount)

        val sceneX = x * FULL_SQUARE
        val sceneZ = z * FULL_SQUARE

        for (v in 0 until vertexCount) {
            var type = points[v].toInt()

            if (type and 0x1 == 0 && type <= 8) {
                type = ((type - rotation - rotation - 1) and 0x7) + 1
            }
            if (type > 8 && type <= 12) {
                type = ((type - rotation - 9) and 0x3) + 9
            }
            if (type > 12 && type <= 16) {
                type = ((type - rotation - 13) and 0x3) + 13
            }

            val px: Int
            val pz: Int
            var y: Int
            var colour1: Int
            var colour2: Int

            when (type) {
                1 -> {
                    px = sceneX; pz = sceneZ; y = heightSW
                    colour1 = colourSW; colour2 = colour2SW
                }
                2 -> {
                    px = sceneX + HALF_SQUARE; pz = sceneZ; y = (heightSW + heightSE) shr 1
                    colour1 = (colourSW + colourSE) shr 1; colour2 = (colour2SW + colour2SE) shr 1
                }
                3 -> {
                    px = sceneX + FULL_SQUARE; pz = sceneZ; y = heightSE
                    colour1 = colourSE; colour2 = colour2SE
                }
                4 -> {
                    px = sceneX + FULL_SQUARE; pz = sceneZ + HALF_SQUARE; y = (heightSE + heightNE) shr 1
                    colour1 = (colourSE + colourNE) shr 1; colour2 = (colour2SE + colour2NE) shr 1
                }
                5 -> {
                    px = sceneX + FULL_SQUARE; pz = sceneZ + FULL_SQUARE; y = heightNE
                    colour1 = colourNE; colour2 = colour2NE
                }
                6 -> {
                    px = sceneX + HALF_SQUARE; pz = sceneZ + FULL_SQUARE; y = (heightNE + heightNW) shr 1
                    colour1 = (colourNE + colourNW) shr 1; colour2 = (colour2NE + colour2NW) shr 1
                }
                7 -> {
                    px = sceneX; pz = sceneZ + FULL_SQUARE; y = heightNW
                    colour1 = colourNW; colour2 = colour2NW
                }
                8 -> {
                    px = sceneX; pz = sceneZ + HALF_SQUARE; y = (heightNW + heightSW) shr 1
                    colour1 = (colourNW + colourSW) shr 1; colour2 = (colour2NW + colour2SW) shr 1
                }
                9 -> {
                    px = sceneX + HALF_SQUARE; pz = sceneZ + CORNER_SMALL; y = (heightSW + heightSE) shr 1
                    colour1 = (colourSW + colourSE) shr 1; colour2 = (colour2SW + colour2SE) shr 1
                }
                10 -> {
                    px = sceneX + CORNER_BIG; pz = sceneZ + HALF_SQUARE; y = (heightSE + heightNE) shr 1
                    colour1 = (colourSE + colourNE) shr 1; colour2 = (colour2SE + colour2NE) shr 1
                }
                11 -> {
                    px = sceneX + HALF_SQUARE; pz = sceneZ + CORNER_BIG; y = (heightNE + heightNW) shr 1
                    colour1 = (colourNE + colourNW) shr 1; colour2 = (colour2NE + colour2NW) shr 1
                }
                12 -> {
                    px = sceneX + CORNER_SMALL; pz = sceneZ + HALF_SQUARE; y = (heightNW + heightSW) shr 1
                    colour1 = (colourNW + colourSW) shr 1; colour2 = (colour2NW + colour2SW) shr 1
                }
                13 -> {
                    px = sceneX + CORNER_SMALL; pz = sceneZ + CORNER_SMALL; y = heightSW
                    colour1 = colourSW; colour2 = colour2SW
                }
                14 -> {
                    px = sceneX + CORNER_BIG; pz = sceneZ + CORNER_SMALL; y = heightSE
                    colour1 = colourSE; colour2 = colour2SE
                }
                15 -> {
                    px = sceneX + CORNER_BIG; pz = sceneZ + CORNER_BIG; y = heightNE
                    colour1 = colourNE; colour2 = colour2NE
                }
                else -> {
                    px = sceneX + CORNER_SMALL; pz = sceneZ + CORNER_BIG; y = heightNW
                    colour1 = colourNW; colour2 = colour2NW
                }
            }

            vertexX[v] = px
            vertexY[v] = y
            vertexZ[v] = pz
            primaryColours[v] = colour1
            secondaryColours[v] = colour2
        }

        val paths = DEF_SHAPE_F[shape]
        val faceCount = paths.size / 4
        faceVertexA = IntArray(faceCount)
        faceVertexB = IntArray(faceCount)
        faceVertexC = IntArray(faceCount)
        faceColourA = IntArray(faceCount)
        faceColourB = IntArray(faceCount)
        faceColourC = IntArray(faceCount)
        faceTexture = if (texture != -1) IntArray(faceCount) else null

        var index = 0
        for (t in 0 until faceCount) {
            val colour = paths[index].toInt()
            var a = paths[index + 1].toInt()
            var b = paths[index + 2].toInt()
            var c = paths[index + 3].toInt()
            index += 4

            if (a < 4) a = (a - rotation) and 0x3
            if (b < 4) b = (b - rotation) and 0x3
            if (c < 4) c = (c - rotation) and 0x3

            faceVertexA[t] = a
            faceVertexB[t] = b
            faceVertexC[t] = c

            if (colour == 0) {
                faceColourA[t] = primaryColours[a]
                faceColourB[t] = primaryColours[b]
                faceColourC[t] = primaryColours[c]
                faceTexture?.set(t, -1)
            } else {
                faceColourA[t] = secondaryColours[a]
                faceColourB[t] = secondaryColours[b]
                faceColourC[t] = secondaryColours[c]
                faceTexture?.set(t, texture)
            }
        }
    }

    companion object {
        // TS `Ground.drawVertexX/Y`, `drawTextureVertexX/Y/Z`: scratch buffers
        // the tile renderer fills per-vertex before drawing faces.
        val drawVertexX = IntArray(6)
        val drawVertexY = IntArray(6)
        val drawTextureVertexX = IntArray(6)
        val drawTextureVertexY = IntArray(6)
        val drawTextureVertexZ = IntArray(6)

        private const val FULL_SQUARE = 128
        private const val HALF_SQUARE = 128 / 2
        private const val CORNER_SMALL = 128 / 4
        private const val CORNER_BIG = 128 * 3 / 4

        // shape points (defShapeP)
        private val DEF_SHAPE_P = arrayOf(
            byteArrayOf(1, 3, 5, 7),
            byteArrayOf(1, 3, 5, 7),
            byteArrayOf(1, 3, 5, 7),
            byteArrayOf(1, 3, 5, 7, 6),
            byteArrayOf(1, 3, 5, 7, 6),
            byteArrayOf(1, 3, 5, 7, 6),
            byteArrayOf(1, 3, 5, 7, 6),
            byteArrayOf(1, 3, 5, 7, 2, 6),
            byteArrayOf(1, 3, 5, 7, 2, 8),
            byteArrayOf(1, 3, 5, 7, 2, 8),
            byteArrayOf(1, 3, 5, 7, 11, 12),
            byteArrayOf(1, 3, 5, 7, 11, 12),
            byteArrayOf(1, 3, 5, 7, 13, 14),
        )

        // shape faces (defShapeF)
        private val DEF_SHAPE_F = arrayOf(
            byteArrayOf(0, 1, 2, 3, 0, 0, 1, 3),
            byteArrayOf(1, 1, 2, 3, 1, 0, 1, 3),
            byteArrayOf(0, 1, 2, 3, 1, 0, 1, 3),
            byteArrayOf(0, 0, 1, 2, 0, 0, 2, 4, 1, 0, 4, 3),
            byteArrayOf(0, 0, 1, 4, 0, 0, 4, 3, 1, 1, 2, 4),
            byteArrayOf(0, 0, 4, 3, 1, 0, 1, 2, 1, 0, 2, 4),
            byteArrayOf(0, 1, 2, 4, 1, 0, 1, 4, 1, 0, 4, 3),
            byteArrayOf(0, 4, 1, 2, 0, 4, 2, 5, 1, 0, 4, 5, 1, 0, 5, 3),
            byteArrayOf(0, 4, 1, 2, 0, 4, 2, 3, 0, 4, 3, 5, 1, 0, 4, 5),
            byteArrayOf(0, 0, 4, 5, 1, 4, 1, 2, 1, 4, 2, 3, 1, 4, 3, 5),
            byteArrayOf(0, 0, 1, 5, 0, 1, 4, 5, 0, 1, 2, 4, 1, 0, 5, 3, 1, 5, 4, 3, 1, 4, 2, 3),
            byteArrayOf(1, 0, 1, 5, 1, 1, 4, 5, 1, 1, 2, 4, 0, 0, 5, 3, 0, 5, 4, 3, 0, 4, 2, 3),
            byteArrayOf(1, 0, 5, 4, 1, 0, 1, 5, 0, 0, 4, 3, 0, 4, 5, 3, 0, 5, 2, 3, 0, 1, 2, 5),
        )
    }
}
