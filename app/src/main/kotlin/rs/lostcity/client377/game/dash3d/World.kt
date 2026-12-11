package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.datastruct.LinkList
import rs.lostcity.client377.game.graphics.Pix2D

/**
 * Port of the `dash3d/World.ts` **data half**: tile storage, setters and
 * occluder bookkeeping used by [ClientBuild] (`renderAll` and the picking /
 * visibility engine follow with v0.15 scene rendering).
 */
class World(
    private val groundh: Array<Array<IntArray>>,
    private val maxTileZ: Int,
    private val maxTileLevel: Int,
    private val maxTileX: Int,
) {
    internal val squares: Array<Array<Array<Square?>>> = Array(maxTileLevel) { Array(maxTileX) { arrayOfNulls<Square>(maxTileZ) } }
    private val occlusionCycle: Array<Array<IntArray>> = Array(maxTileLevel) { Array(maxTileX + 1) { IntArray(maxTileZ + 1) } }

    private var minLevel: Int = 0
    private var dynamicCount: Int = 0
    private val dynamicSprites = arrayOfNulls<Sprite>(5000)

    private var shareTic: Int = 0
    private val shareMap = IntArray(10000)
    private val shareMap2 = IntArray(10000)

    init {
        resetMap()
    }

    fun resetMap() {
        for (level in 0 until maxTileLevel) {
            for (x in 0 until maxTileX) {
                for (z in 0 until maxTileZ) {
                    squares[level][x][z] = null
                }
            }
        }

        for (l in 0 until OCCLUDER_LEVELS) {
            for (o in 0 until numOccluders[l]) {
                occluders[l][o] = null
            }
            numOccluders[l] = 0
        }

        for (i in 0 until dynamicCount) {
            dynamicSprites[i] = null
        }
        dynamicCount = 0
    }

    /** TS `World.removeSprites`: unlink all dynamic (entity) sprites from the tiles. */
    fun removeSprites() {
        for (i in 0 until dynamicCount) {
            dynamicSprites[i]?.let { delSprite(it) }
            dynamicSprites[i] = null
        }
        dynamicCount = 0
    }

    fun fillBaseLevel(level: Int) {
        minLevel = level

        for (stx in 0 until maxTileX) {
            for (stz in 0 until maxTileZ) {
                squares[level][stx][stz] = Square(level, stx, stz)
            }
        }
    }

    fun pushDown(stx: Int, stz: Int) {
        val below = squares[0][stx][stz]

        for (level in 0 until 3) {
            squares[level][stx][stz] = squares[level + 1][stx][stz]

            val tile = squares[level][stx][stz]
            if (tile != null) {
                tile.level--

                for (i in 0 until tile.spriteCount) {
                    val sprite = tile.sprites[i]
                    if (sprite != null && (sprite.typecode ushr 29 and 0x3) == 2 && sprite.minTileX == stx && sprite.minTileZ == stz) {
                        sprite.level--
                    }
                }
            }
        }

        if (squares[0][stx][stz] == null) {
            squares[0][stx][stz] = Square(0, stx, stz)
        }

        squares[0][stx][stz]?.linkedSquare = below
        squares[3][stx][stz] = null
    }

    fun setLayer(level: Int, stx: Int, stz: Int, drawLevel: Int) {
        val tile = squares[level][stx][stz] ?: return
        tile.drawLevel = drawLevel
    }

    @Suppress("LongParameterList")
    fun setGround(
        level: Int, x: Int, z: Int,
        shape: Int, rotation: Int,
        texture: Int,
        heightSW: Int, heightSE: Int, heightNE: Int, heightNW: Int,
        colourSW: Int, colourSE: Int, colourNE: Int, colourNW: Int,
        colour2SW: Int, colour2SE: Int, colour2NE: Int, colour2NW: Int,
        underlay: Int, overlay: Int,
    ) {
        for (l in level downTo 0) {
            if (squares[l][x][z] == null) {
                squares[l][x][z] = Square(l, x, z)
            }
        }

        val tile = squares[level][x][z] ?: return
        when (shape) {
            TerrainOverlayShape.PLAIN ->
                tile.quickGround = QuickGround(
                    colourSW, colourSE, colourNE, colourNW,
                    -1,
                    underlay,
                    false,
                )
            TerrainOverlayShape.DIAGONAL ->
                tile.quickGround = QuickGround(
                    colour2SW, colour2SE, colour2NE, colour2NW,
                    texture,
                    overlay,
                    heightSW == heightSE && heightSW == heightNE && heightSW == heightNW,
                )
            else ->
                tile.ground = Ground(
                    x, z,
                    shape, rotation,
                    texture,
                    heightSW, heightSE, heightNE, heightNW,
                    colourSW, colourSE, colourNE, colourNW,
                    colour2SW, colour2SE, colour2NE, colour2NW,
                    underlay, overlay,
                )
        }
    }

    fun setGroundDecor(model: ModelSource?, tileLevel: Int, tileX: Int, tileZ: Int, y: Int, typecode: Int, typecode2: Int) {
        if (model == null) {
            return
        }

        if (squares[tileLevel][tileX][tileZ] == null) {
            squares[tileLevel][tileX][tileZ] = Square(tileLevel, tileX, tileZ)
        }

        squares[tileLevel][tileX][tileZ]?.groundDecor =
            GroundDecor(y, tileX * 128 + 64, tileZ * 128 + 64, model, typecode, typecode2)
    }

    fun delGroundDecor(level: Int, x: Int, z: Int) {
        val tile = squares[level][x][z] ?: return
        tile.groundDecor = null
    }

    fun setObj(stx: Int, stz: Int, y: Int, level: Int, typecode: Int, topObj: ModelSource?, middleObj: ModelSource?, bottomObj: ModelSource?) {
        var stackOffset = 0

        val tile = squares[level][stx][stz]
        if (tile != null) {
            for (l in 0 until tile.spriteCount) {
                val sprite = tile.sprites[l]
                val model = sprite?.model as? Model ?: continue

                val height = model.objRaise
                if (height > stackOffset) {
                    stackOffset = height
                }
            }
        } else {
            squares[level][stx][stz] = Square(level, stx, stz)
        }

        squares[level][stx][stz]?.groundObject =
            GroundObject(y, stx * 128 + 64, stz * 128 + 64, topObj, middleObj, bottomObj, typecode, stackOffset)
    }

    fun delObj(level: Int, x: Int, z: Int) {
        val tile = squares[level][x][z] ?: return
        tile.groundObject = null
    }

    fun setWall(level: Int, tileX: Int, tileZ: Int, y: Int, angle1: Int, angle2: Int, model1: ModelSource?, model2: ModelSource?, typecode1: Int, typecode2: Int) {
        if (model1 == null && model2 == null) {
            return
        }

        for (l in level downTo 0) {
            if (squares[l][tileX][tileZ] == null) {
                squares[l][tileX][tileZ] = Square(l, tileX, tileZ)
            }
        }

        squares[level][tileX][tileZ]?.wall =
            Wall(y, tileX * 128 + 64, tileZ * 128 + 64, angle1, angle2, model1, model2, typecode1, typecode2)
    }

    fun delWall(level: Int, x: Int, z: Int) {
        val tile = squares[level][x][z] ?: return
        tile.wall = null
    }

    fun setDecor(level: Int, tileX: Int, tileZ: Int, y: Int, offsetX: Int, offsetZ: Int, typecode: Int, model: ModelSource?, info: Int, angle: Int, type: Int) {
        if (model == null) {
            return
        }

        for (l in level downTo 0) {
            if (squares[l][tileX][tileZ] == null) {
                squares[l][tileX][tileZ] = Square(l, tileX, tileZ)
            }
        }

        squares[level][tileX][tileZ]?.decor =
            Decor(y, tileX * 128 + offsetX + 64, tileZ * 128 + offsetZ + 64, type, angle, model, typecode, info)
    }

    fun delDecor(level: Int, x: Int, z: Int) {
        val tile = squares[level][x][z] ?: return
        tile.decor = null
    }

    fun moveDecor(level: Int, x: Int, z: Int, offset: Int) {
        val tile = squares[level][x][z] ?: return
        val decor = tile.decor ?: return

        val sx = x * 128 + 64
        val sz = z * 128 + 64
        decor.x = sx + (decor.x - sx) * offset / 16
        decor.z = sz + (decor.z - sz) * offset / 16
    }

    fun addScenery(level: Int, tileX: Int, tileZ: Int, y: Int, model: ModelSource?, typecode: Int, info: Int, width: Int, length: Int, yaw: Int): Boolean {
        if (model == null) {
            return true
        }

        val sceneX = tileX * 128 + width * 64
        val sceneZ = tileZ * 128 + length * 64
        return setSprite(sceneX, sceneZ, y, level, tileX, tileZ, width, length, model, typecode, info, yaw, false)
    }

    /** TS `World.addDynamic`: place a dynamic (entity) model at an exact position. */
    fun addDynamic(
        level: Int, x: Int, y: Int, z: Int,
        model: ModelSource?, typecode: Int, yaw: Int, padding: Int, forwardPadding: Boolean,
    ): Boolean {
        if (model == null) {
            return true
        }

        var x0 = x - padding
        var z0 = z - padding
        var x1 = x + padding
        var z1 = z + padding

        if (forwardPadding) {
            if (yaw > 640 && yaw < 1408) {
                z1 += 128
            }
            if (yaw > 1152 && yaw < 1920) {
                x1 += 128
            }
            if (yaw > 1664 || yaw < 384) {
                z0 -= 128
            }
            if (yaw > 128 && yaw < 896) {
                x0 -= 128
            }
        }

        x0 = x0 / 128
        z0 = z0 / 128
        x1 = x1 / 128
        z1 = z1 / 128

        return setSprite(x, z, y, level, x0, z0, x1 + 1 - x0, z1 - z0 + 1, model, typecode, 0, yaw, true)
    }

    /** TS `World.addDynamic2`: dynamic model spanning an explicit tile box. */
    fun addDynamic2(
        level: Int, x: Int, y: Int, z: Int,
        minTileX: Int, minTileZ: Int, maxTileX: Int, maxTileZ: Int,
        model: ModelSource?, typecode: Int, yaw: Int,
    ): Boolean {
        return model == null || setSprite(x, z, y, level, minTileX, minTileZ, maxTileX + 1 - minTileX, maxTileZ - minTileZ + 1, model, typecode, 0, yaw, true)
    }

    fun delLoc(level: Int, x: Int, z: Int) {
        val tile = squares[level][x][z] ?: return

        for (l in 0 until tile.spriteCount) {
            val loc = tile.sprites[l]
            if (loc != null && (loc.typecode ushr 29 and 0x3) == 2 && loc.minTileX == x && loc.minTileZ == z) {
                delSprite(loc)
                return
            }
        }
    }

    fun getWall(level: Int, x: Int, z: Int): Wall? {
        val tile = squares[level][x][z]
        return if (tile == null || tile.wall == null) null else tile.wall
    }

    fun getDecor(level: Int, z: Int, x: Int): Decor? {
        val tile = squares[level][x][z]
        return if (tile == null || tile.decor == null) null else tile.decor
    }

    fun getScene(level: Int, x: Int, z: Int): Sprite? {
        val tile = squares[level][x][z] ?: return null

        for (l in 0 until tile.spriteCount) {
            val sprite = tile.sprites[l]
            if (sprite != null && (sprite.typecode ushr 29 and 0x3) == 2 && sprite.minTileX == x && sprite.minTileZ == z) {
                return sprite
            }
        }
        return null
    }

    fun getGd(level: Int, x: Int, z: Int): GroundDecor? {
        val tile = squares[level][x][z]
        return if (tile == null || tile.groundDecor == null) null else tile.groundDecor
    }

    fun wallType(level: Int, x: Int, z: Int): Int {
        val tile = squares[level][x][z]
        return if (tile == null || tile.wall == null) 0 else tile.wall!!.typecode
    }

    fun decorType(level: Int, z: Int, x: Int): Int {
        val tile = squares[level][x][z]
        return if (tile == null || tile.decor == null) 0 else tile.decor!!.typecode
    }

    fun gdType(level: Int, x: Int, z: Int): Int {
        val tile = squares[level][x][z]
        return if (tile == null || tile.groundDecor == null) 0 else tile.groundDecor!!.typecode
    }

    /** TS `World.sceneType`: the ground-layer loc typecode anchored at x,z. */
    fun sceneType(level: Int, x: Int, z: Int): Int = getScene(level, x, z)?.typecode ?: 0

    /**
     * TS `World.render2DGround`: paint one tile's overlay/underlay into a
     * 4×4 minimap-res block inside [dst] (512-wide buffer), using the shape
     * masks from the TS `MINIMAP_SHAPE`/`MINIMAP_ROTATE` tables.
     */
    @Suppress("CyclomaticComplexMethod")
    fun render2DGround(
        level: Int,
        x: Int,
        z: Int,
        dst: IntArray,
        offsetIn: Int,
        step: Int,
    ) {
        val tile = squares[level][x][z] ?: return

        tile.quickGround?.let { quickGround ->
            val rgb = quickGround.minimapRgb
            if (rgb != 0) {
                var offset = offsetIn
                for (i in 0 until 4) {
                    dst[offset] = rgb
                    dst[offset + 1] = rgb
                    dst[offset + 2] = rgb
                    dst[offset + 3] = rgb
                    offset += step
                }
            }
            return
        }

        val ground = tile.ground ?: return
        val shape = ground.overlayShape
        val rotation = ground.overlayRotation
        val underlay = ground.minimapUnderlay
        val overlay = ground.minimapOverlay
        val minimapShape = MINIMAP_SHAPE[shape]
        val minimapRotation = MINIMAP_ROTATE[rotation]

        var off = 0
        var offset = offsetIn
        if (underlay != 0) {
            for (i in 0 until 4) {
                dst[offset] = if (minimapShape[minimapRotation[off++]] == 0) underlay else overlay
                dst[offset + 1] = if (minimapShape[minimapRotation[off++]] == 0) underlay else overlay
                dst[offset + 2] = if (minimapShape[minimapRotation[off++]] == 0) underlay else overlay
                dst[offset + 3] = if (minimapShape[minimapRotation[off++]] == 0) underlay else overlay
                offset += step
            }
            return
        }

        for (i in 0 until 4) {
            if (minimapShape[minimapRotation[off++]] != 0) dst[offset] = overlay
            if (minimapShape[minimapRotation[off++]] != 0) dst[offset + 1] = overlay
            if (minimapShape[minimapRotation[off++]] != 0) dst[offset + 2] = overlay
            if (minimapShape[minimapRotation[off++]] != 0) dst[offset + 3] = overlay
            offset += step
        }
    }

    fun typeCode2(level: Int, x: Int, z: Int, typecode: Int): Int {
        val tile = squares[level][x][z] ?: return -1

        if (tile.wall != null && tile.wall!!.typecode == typecode) {
            return tile.wall!!.typecode2 and 0xff
        } else if (tile.decor != null && tile.decor!!.typecode == typecode) {
            return tile.decor!!.typecode2 and 0xff
        } else if (tile.groundDecor != null && tile.groundDecor!!.typecode == typecode) {
            return tile.groundDecor!!.typecode2 and 0xff
        }
        for (i in 0 until tile.spriteCount) {
            val sprite = tile.sprites[i]
            if (sprite != null && sprite.typecode == typecode) {
                return sprite.typecode2 and 0xff
            }
        }
        return -1
    }

    /** TS `World.setOcclude` (static; occluders live per top-level view level). */
    companion object {
        const val OCCLUDER_LEVELS = 4

        // TS dash3d/World.ts MINIMAP_SHAPE / MINIMAP_ROTATE (overlay shape
        // masks for the 4×4 minimap block, indexed shape then rotation).
        @Suppress("MagicNumber")
        private val MINIMAP_SHAPE = arrayOf(
            IntArray(16),
            intArrayOf(1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1),
            intArrayOf(1, 0, 0, 0, 1, 1, 0, 0, 1, 1, 1, 0, 1, 1, 1, 1),
            intArrayOf(1, 1, 0, 0, 1, 1, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0),
            intArrayOf(0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 0, 1, 0, 0, 0, 1),
            intArrayOf(0, 1, 1, 1, 0, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1),
            intArrayOf(1, 1, 1, 0, 1, 1, 1, 0, 1, 1, 1, 1, 1, 1, 1, 1),
            intArrayOf(1, 1, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0),
            intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, 1, 0, 0),
            intArrayOf(1, 1, 1, 1, 1, 1, 1, 1, 0, 1, 1, 1, 0, 0, 1, 1),
            intArrayOf(1, 1, 1, 1, 1, 1, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0),
            intArrayOf(0, 0, 0, 0, 0, 0, 1, 1, 0, 1, 1, 1, 0, 1, 1, 1),
            intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 0, 1, 1, 1, 1),
        )

        @Suppress("MagicNumber")
        private val MINIMAP_ROTATE = arrayOf(
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15),
            intArrayOf(12, 8, 4, 0, 13, 9, 5, 1, 14, 10, 6, 2, 15, 11, 7, 3),
            intArrayOf(15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1, 0),
            intArrayOf(3, 7, 11, 15, 2, 6, 10, 14, 1, 5, 9, 13, 0, 4, 8, 12),
        )

        val numOccluders = IntArray(OCCLUDER_LEVELS)
        private val occluders = Array(OCCLUDER_LEVELS) { arrayOfNulls<Occlude>(500) }

        fun setOcclude(level: Int, type: Int, minX: Int, minY: Int, minZ: Int, maxX: Int, maxY: Int, maxZ: Int) {
            occluders[level][numOccluders[level]++] = Occlude(
                minX / 128, maxX / 128, minZ / 128, maxZ / 128,
                type, minX, maxX, minZ, maxZ, minY, maxY,
            )
        }

        fun occluderCount(level: Int): Int = numOccluders[level]
        fun occluder(level: Int, index: Int): Occlude? = occluders[level][index]

        // ---- render-time statics (TS `World.ts`) ----
        var lowMem: Boolean = true

        private var cameraSinX = 0
        private var cameraCosX = 0
        private var cameraSinY = 0
        private var cameraCosY = 0

        private var fillLeft = 0
        private val fillQueue = LinkList<Square>()

        var maxLevel = 0
        private var cycleNo = 0

        private var minX = 0
        private var maxX = 0
        private var minZ = 0
        private var maxZ = 0

        private var gx = 0
        private var gz = 0
        private var cx = 0
        private var cy = 0
        private var cz = 0

        private var click = false
        var clickX = 0
        var clickY = 0
        var groundX = -1
        var groundZ = -1

        /**
         * TS `updateMousePicking`: arm the ground click-pick; the next
         * `renderAll` pass records the hit tile in [groundX]/[groundZ]
         * (`insideTriangle` on the projected quads).
         */
        fun updateMousePicking(mouseX: Int, mouseY: Int) {
            click = true
            clickX = mouseX
            clickY = mouseY
            groundX = -1
            groundZ = -1
        }

        // qol: flat visibility table (pitch, yaw, tileX, tileZ), 14 pitch
        // levels (eyePitch 128..575) x 32 yaw levels x 101x101 tiles.
        // A @Volatile reference so a per-size table built in the background
        // can be swapped in atomically (v0.31.5, see GameLoop.setViewport).
        @Volatile private var visBacking = ByteArray(14 * 32 * 101 * 101)
        private var visBase = 0
        private var visDirty = false

        var numActiveOccluders = 0
        private val activeOccluders = arrayOfNulls<Occlude>(500)
        private val spriteBuffer = arrayOfNulls<Sprite>(100)

        /**
         * Snapshot/swap of the live visibility table, so `GameLoop` can keep
         * one per viewport size: a rebuild costs ~1.5 s, and with pinch zoom
         * cycling sizes the cache (plus background builds) keeps the frame
         * rate intact (v0.31.2 cache, v0.31.5 async).
         */
        fun visBackingSnapshot(): ByteArray = visBacking

        fun visBackingRestore(table: ByteArray) {
            visBacking = table
        }

        /** TS `World.visBackingDirty = visBacking.subarray(base)`. */
        private inline fun visAt(visIndex: Int): Boolean =
            visDirty && visBacking[visBase + visIndex].toInt() != 0

        /**
         * TS `World.resetVisCalc`: precompute tile visibility per
         * (pitch, yaw) from the viewport frustum, dilated 3x3.
         */
        fun resetVisCalc(
            pitchDistance: IntArray,
            frustumStart: Int,
            frustumEnd: Int,
            viewportWidth: Int,
            viewportHeight: Int,
        ) {
            visBacking = buildVisTable(
                pitchDistance, frustumStart, frustumEnd, viewportWidth, viewportHeight,
            )
        }

        /**
         * Side-effect-free `resetVisCalc`: builds one table for a viewport
         * size without touching the live camera/clip/visibility globals, so
         * `GameLoop` can prepare new zoom sizes on a background thread while
         * frames keep rendering (v0.31.5 — a synchronous build hitched the
         * whole client for ~1.5 s).
         */
        fun buildVisTable(
            pitchDistance: IntArray,
            frustumStart: Int,
            frustumEnd: Int,
            viewportWidth: Int,
            viewportHeight: Int,
        ): ByteArray {
            val xClip2 = viewportWidth
            val yClip2 = viewportHeight
            val xOrig = viewportWidth / 2
            val yOrig = viewportHeight / 2

            val backing = ByteArray(15 * 32 * 103 * 103)
            val local = 103 * 103
            var pitch = 128
            while (pitch <= 576) {
                var yaw = 0
                while (yaw < 2048) {
                    val sinX = Pix3D.sinTable[pitch]
                    val cosX = Pix3D.cosTable[pitch]
                    val sinY = Pix3D.sinTable[yaw]
                    val cosY = Pix3D.cosTable[yaw]

                    val pitchLevel = (pitch - 128) / 32
                    val yawLevel = yaw / 64
                    val base = (pitchLevel * 32 + yawLevel) * local
                    for (dx in -51..51) {
                        for (dz in -51..51) {
                            val x = dx * 128
                            val z = dz * 128

                            var visible = false
                            var y = -frustumStart
                            while (y <= frustumEnd) {
                                if (testPoint(
                                        x, z, pitchDistance[pitchLevel] + y,
                                        sinX, cosX, sinY, cosY, xOrig, yOrig, xClip2, yClip2,
                                    )
                                ) {
                                    visible = true
                                    break
                                }
                                y += 128
                            }
                            backing[base + (dx + 51) * 103 + (dz + 51)] = if (visible) 1 else 0
                        }
                    }
                    yaw += 64
                }
                pitch += 32
            }

            val out = ByteArray(14 * 32 * 101 * 101)
            for (pitchLevel in 0 until 14) {
                for (yawLevel in 0 until 32) {
                    val base = (pitchLevel * 32 + yawLevel) * local
                    val baseYaw = (pitchLevel * 32 + ((yawLevel + 1) % 31)) * local
                    val basePitch = ((pitchLevel + 1) * 32 + yawLevel) * local
                    val basePitchYaw = ((pitchLevel + 1) * 32 + ((yawLevel + 1) % 31)) * local
                    for (x in -50 until 50) {
                        for (z in -50 until 50) {
                            var visible = false
                            check_areas@ for (dx in -1..1) {
                                for (dz in -1..1) {
                                    val li = (x + dx + 51) * 103 + (z + dz + 51)
                                    if (backing[base + li].toInt() != 0 || backing[baseYaw + li].toInt() != 0 ||
                                        backing[basePitch + li].toInt() != 0 || backing[basePitchYaw + li].toInt() != 0
                                    ) {
                                        visible = true
                                        break@check_areas
                                    }
                                }
                            }
                            out[(pitchLevel * 32 + yawLevel) * 101 * 101 + (x + 50) * 101 + (z + 50)] =
                                if (visible) 1 else 0
                        }
                    }
                }
            }
            return out
        }

        private fun testPoint(
            x: Int, z: Int, y: Int,
            sinX: Int, cosX: Int, sinY: Int, cosY: Int,
            xOrig: Int, yOrig: Int, xClip2: Int, yClip2: Int,
        ): Boolean {
            val px = (z * sinY + x * cosY) shr 16
            val tmp = (z * cosY - x * sinY) shr 16
            val pz = (y * sinX + tmp * cosX) shr 16
            val py = (y * cosX - tmp * sinX) shr 16

            if (pz < 50 || pz > 3500) {
                return false
            }

            val viewportX = xOrig + ((px shl 9) / pz)
            val viewportY = yOrig + ((py shl 9) / pz)
            return viewportX >= 0 && viewportX <= xClip2 && viewportY >= 0 && viewportY <= yClip2
        }
    }

    private fun setSprite(
        x: Int, z: Int, y: Int, level: Int,
        tileX: Int, tileZ: Int, tileSizeX: Int, tileSizeZ: Int,
        model: ModelSource?, typecode: Int, info: Int, yaw: Int,
        dynamic: Boolean,
    ): Boolean {
        if (model == null) {
            return false
        }

        for (tx in tileX until tileX + tileSizeX) {
            for (tz in tileZ until tileZ + tileSizeZ) {
                if (tx < 0 || tz < 0 || tx >= maxTileX || tz >= maxTileZ) {
                    return false
                }

                val tile = squares[level][tx][tz]
                if (tile != null && tile.spriteCount >= 5) {
                    return false
                }
            }
        }

        val sprite = Sprite(level, y, x, z, model, yaw, tileX, tileX + tileSizeX - 1, tileZ, tileZ + tileSizeZ - 1, typecode, info)
        for (tx in tileX until tileX + tileSizeX) {
            for (tz in tileZ until tileZ + tileSizeZ) {
                var spans = 0
                if (tx > tileX) {
                    spans = spans or 0x1
                }
                if (tx < tileX + tileSizeX - 1) {
                    spans += 0x4
                }
                if (tz > tileZ) {
                    spans += 0x8
                }
                if (tz < tileZ + tileSizeZ - 1) {
                    spans += 0x2
                }

                for (l in level downTo 0) {
                    if (squares[l][tx][tz] == null) {
                        squares[l][tx][tz] = Square(l, tx, tz)
                    }
                }

                val tile = squares[level][tx][tz]
                if (tile != null) {
                    tile.sprites[tile.spriteCount] = sprite
                    tile.spriteSpan[tile.spriteCount] = spans
                    tile.spriteSpans = tile.spriteSpans or spans
                    tile.spriteCount++
                }
            }
        }

        if (dynamic) {
            dynamicSprites[dynamicCount++] = sprite
        }
        return true
    }

    private fun delSprite(sprite: Sprite) {
        for (tx in sprite.minTileX..sprite.maxTileX) {
            for (tz in sprite.minTileZ..sprite.maxTileZ) {
                val tile = squares[sprite.level][tx][tz] ?: continue

                for (i in 0 until tile.spriteCount) {
                    if (tile.sprites[i] === sprite) {
                        tile.spriteCount--
                        for (j in i until tile.spriteCount) {
                            tile.sprites[j] = tile.sprites[j + 1]
                            tile.spriteSpan[j] = tile.spriteSpan[j + 1]
                        }
                        tile.sprites[tile.spriteCount] = null
                        break
                    }
                }

                tile.spriteSpans = 0
                for (i in 0 until tile.spriteCount) {
                    tile.spriteSpans = tile.spriteSpans or tile.spriteSpan[i]
                }
            }
        }
    }

    // ---- shared lighting (ClientBuild.finishBuild) -----------------------

    fun shareLight(ambient: Int, contrast: Int, lightSrcX: Int, lightSrcY: Int, lightSrcZ: Int) {
        val lightMagnitude = toInt32(Math.sqrt((lightSrcX * lightSrcX + lightSrcY * lightSrcY + lightSrcZ * lightSrcZ).toDouble()))
        val attenuation = (contrast * lightMagnitude) shr 8

        for (level in 0 until maxTileLevel) {
            for (tileX in 0 until maxTileX) {
                for (tileZ in 0 until maxTileZ) {
                    val tile = squares[level][tileX][tileZ] ?: continue

                    val wall = tile.wall
                    val wallModel1 = wall?.model1 as? Model
                    if (wall != null && wallModel1 != null && wallModel1.pointNormal != null) {
                        shareLightLoc(level, tileX, tileZ, 1, 1, wallModel1)
                        val wallModel2 = wall.model2 as? Model
                        if (wallModel2 != null && wallModel2.pointNormal != null) {
                            shareLightLoc(level, tileX, tileZ, 1, 1, wallModel2)
                            modelShareLight(wallModel1, wallModel2, 0, 0, 0, false)
                            wallModel2.light(ambient, attenuation, lightSrcX, lightSrcY, lightSrcZ)
                        }
                        wallModel1.light(ambient, attenuation, lightSrcX, lightSrcY, lightSrcZ)
                    }

                    for (i in 0 until tile.spriteCount) {
                        val sprite = tile.sprites[i]
                        val spriteModel = sprite?.model as? Model
                        if (sprite != null && spriteModel != null && spriteModel.pointNormal != null) {
                            shareLightLoc(level, tileX, tileZ, sprite.maxTileX + 1 - sprite.minTileX, sprite.maxTileZ - sprite.minTileZ + 1, spriteModel)
                            spriteModel.light(ambient, attenuation, lightSrcX, lightSrcY, lightSrcZ)
                        }
                    }

                    val decor = tile.groundDecor
                    val gdModel = decor?.model as? Model
                    if (decor != null && gdModel != null && gdModel.pointNormal != null) {
                        shareLightGd(level, tileX, tileZ, gdModel)
                        gdModel.light(ambient, attenuation, lightSrcX, lightSrcY, lightSrcZ)
                    }
                }
            }
        }
    }

    private fun shareLightGd(level: Int, tileX: Int, tileZ: Int, model: Model) {
        if (tileX < maxTileX) {
            val gd = squares[level][tileX + 1][tileZ]?.groundDecor
            val m = gd?.model as? Model
            if (gd != null && m != null && m.pointNormal != null) {
                modelShareLight(model, m, 128, 0, 0, true)
            }
        }

        if (tileZ < maxTileX) {
            val gd = squares[level][tileX][tileZ + 1]?.groundDecor
            val m = gd?.model as? Model
            if (gd != null && m != null && m.pointNormal != null) {
                modelShareLight(model, m, 0, 0, 128, true)
            }
        }

        if (tileX < maxTileX && tileZ < maxTileZ) {
            val gd = squares[level][tileX + 1][tileZ + 1]?.groundDecor
            val m = gd?.model as? Model
            if (gd != null && m != null && m.pointNormal != null) {
                modelShareLight(model, m, 128, 0, 128, true)
            }
        }

        if (tileX < maxTileX && tileZ > 0) {
            val gd = squares[level][tileX + 1][tileZ - 1]?.groundDecor
            val m = gd?.model as? Model
            if (gd != null && m != null && m.pointNormal != null) {
                modelShareLight(model, m, 128, 0, -128, true)
            }
        }
    }

    private fun shareLightLoc(level: Int, tileX: Int, tileZ: Int, tileSizeX: Int, tileSizeZ: Int, model: Model) {
        var allowFaceRemoval = true

        var minTileX = tileX
        val maxTileX = tileX + tileSizeX
        val minTileZ = tileZ - 1
        val maxTileZ = tileZ + tileSizeZ

        for (l in level..level + 1) {
            if (l == maxTileLevel) {
                continue
            }

            for (x in minTileX..maxTileX) {
                if (x < 0 || x >= this.maxTileX) {
                    continue
                }

                for (z in minTileZ..maxTileZ) {
                    if (z < 0 || z >= this.maxTileZ || (allowFaceRemoval && x < maxTileX && z < maxTileZ && (z >= tileZ || x == tileX))) {
                        continue
                    }

                    val tile = squares[l][x][z] ?: continue

                    val offsetX = (x - tileX) * 128 + (1 - tileSizeX) * 64
                    val offsetZ = (z - tileZ) * 128 + (1 - tileSizeZ) * 64
                    val offsetY =
                        ((groundh[l][x][z] + groundh[l][x + 1][z] + groundh[l][x][z + 1] + groundh[l][x + 1][z + 1]) / 4) -
                            ((groundh[level][tileX][tileZ] + groundh[level][tileX + 1][tileZ] + groundh[level][tileX][tileZ + 1] + groundh[level][tileX + 1][tileZ + 1]) / 4)

                    val wall = tile.wall
                    val wallModel1 = wall?.model1 as? Model
                    if (wall != null && wallModel1 != null && wallModel1.pointNormal != null) {
                        modelShareLight(model, wallModel1, offsetX, offsetY, offsetZ, allowFaceRemoval)
                    }
                    val wallModel2 = wall?.model2 as? Model
                    if (wallModel2 != null && wallModel2.pointNormal != null) {
                        modelShareLight(model, wallModel2, offsetX, offsetY, offsetZ, allowFaceRemoval)
                    }

                    for (i in 0 until tile.spriteCount) {
                        val sprite = tile.sprites[i]
                        val spriteModel = sprite?.model as? Model
                        if (sprite == null || spriteModel == null || spriteModel.pointNormal == null) {
                            continue
                        }

                        val sizeX = sprite.maxTileX + 1 - sprite.minTileX
                        val sizeZ = sprite.maxTileZ + 1 - sprite.minTileZ
                        modelShareLight(
                            model, spriteModel,
                            (sprite.minTileX - tileX) * 128 + (sizeX - tileSizeX) * 64,
                            offsetY,
                            (sprite.minTileZ - tileZ) * 128 + (sizeZ - tileSizeZ) * 64,
                            allowFaceRemoval,
                        )
                    }
                }
            }

            minTileX--
            allowFaceRemoval = false
        }
    }

    private fun modelShareLight(modelA: Model, modelB: Model, offsetX: Int, offsetY: Int, offsetZ: Int, allowFaceRemoval: Boolean) {
        shareTic++

        var merged = 0
        val vertexX = modelB.pointX
        val vertexCountB = modelB.numPoints

        val aNormals = modelA.pointNormal
        val aShared = modelA.sharedPointNormal
        if (aNormals != null && aShared != null) {
            for (vertexA in 0 until modelA.numPoints) {
                val normalA = aNormals[vertexA]
                val originalNormalA = aShared[vertexA]

                if (originalNormalA != null && originalNormalA.w != 0) {
                    val y = modelA.pointY[vertexA] - offsetY
                    if (y > modelB.maxY) {
                        continue
                    }

                    val x = modelA.pointX[vertexA] - offsetX
                    if (x < modelB.minX || x > modelB.maxX) {
                        continue
                    }

                    val z = modelA.pointZ[vertexA] - offsetZ
                    if (z < modelB.minZ || z > modelB.maxZ) {
                        continue
                    }

                    val bNormals = modelB.pointNormal
                    val bShared = modelB.sharedPointNormal
                    if (bNormals != null && bShared != null) {
                        for (vertexB in 0 until vertexCountB) {
                            val normalB = bNormals[vertexB]
                            val originalNormalB = bShared[vertexB]
                            if (x != vertexX[vertexB] || z != modelB.pointZ[vertexB] || y != modelB.pointY[vertexB] || (originalNormalB != null && originalNormalB.w == 0)) {
                                continue
                            }

                            if (normalA != null && normalB != null && originalNormalB != null) {
                                normalA.x += originalNormalB.x
                                normalA.y += originalNormalB.y
                                normalA.z += originalNormalB.z
                                normalA.w += originalNormalB.w
                                normalB.x += originalNormalA.x
                                normalB.y += originalNormalA.y
                                normalB.z += originalNormalA.z
                                normalB.w += originalNormalA.w
                                merged++
                            }

                            shareMap[vertexA] = shareTic
                            shareMap2[vertexB] = shareTic
                        }
                    }
                }
            }
        }

        if (merged < 3 || !allowFaceRemoval) {
            return
        }

        modelA.faceRenderType?.let { rt ->
            for (i in 0 until modelA.numFaces) {
                if (shareMap[modelA.faceVertexA[i]] == shareTic && shareMap[modelA.faceVertexB[i]] == shareTic && shareMap[modelA.faceVertexC[i]] == shareTic) {
                    rt[i] = -1
                }
            }
        }

        modelB.faceRenderType?.let { rt ->
            for (i in 0 until modelB.numFaces) {
                if (shareMap2[modelB.faceVertexA[i]] == shareTic && shareMap2[modelB.faceVertexB[i]] == shareTic && shareMap2[modelB.faceVertexC[i]] == shareTic) {
                    rt[i] = -1
                }
            }
        }
    }

    // ---- render half (TS `World.renderAll` + helpers) ----------------------

    fun renderAll(eyeX: Int, eyeY: Int, eyeZ: Int, maxLevel: Int, eyeYaw: Int, eyePitch: Int) {
        var eyeX = eyeX
        var eyeZ = eyeZ
        if (eyeX < 0) {
            eyeX = 0
        } else if (eyeX >= maxTileX * 128) {
            eyeX = maxTileX * 128 - 1
        }
        if (eyeZ < 0) {
            eyeZ = 0
        } else if (eyeZ >= maxTileZ * 128) {
            eyeZ = maxTileZ * 128 - 1
        }

        cycleNo++
        cameraSinX = Pix3D.sinTable[eyePitch]
        cameraCosX = Pix3D.cosTable[eyePitch]
        cameraSinY = Pix3D.sinTable[eyeYaw]
        cameraCosY = Pix3D.cosTable[eyeYaw]

        val visPitchLevel = minOf(13, maxOf(0, (eyePitch - 128) / 32))
        val visYawLevel = eyeYaw / 64
        visBase = (visPitchLevel * 32 + visYawLevel) * 101 * 101
        visDirty = true
        cx = eyeX
        cy = eyeY
        cz = eyeZ
        gx = eyeX / 128
        gz = eyeZ / 128
        World.maxLevel = maxLevel

        minX = gx - 50
        if (minX < 0) {
            minX = 0
        }
        minZ = gz - 50
        if (minZ < 0) {
            minZ = 0
        }
        maxX = gx + 50
        if (maxX > maxTileX) {
            maxX = maxTileX
        }
        maxZ = gz + 50
        if (maxZ > maxTileZ) {
            maxZ = maxTileZ
        }

        calcOcclude()
        fillLeft = 0

        for (level in minLevel until maxTileLevel) {
            val tiles = squares[level]
            for (x in minX until maxX) {
                for (z in minZ until maxZ) {
                    val tile = tiles[x][z] ?: continue

                    if (tile.drawLevel <= maxLevel &&
                        (visAt((x + 50 - gx) * 101 + (z + 50 - gz)) || groundh[level][x][z] - eyeY >= 2000)
                    ) {
                        tile.drawFront = true
                        tile.drawBack = true
                        tile.drawSprites = tile.spriteCount > 0
                        fillLeft++
                    } else {
                        tile.drawFront = false
                        tile.drawBack = false
                        tile.cornerSides = 0
                    }
                }
            }
        }

        for (level in minLevel until maxTileLevel) {
            val tiles = squares[level]
            for (dx in -50..0) {
                val rightTileX = gx + dx
                val leftTileX = gx - dx

                if (rightTileX < minX && leftTileX >= maxX) {
                    continue
                }

                for (dz in -50..0) {
                    val forwardTileZ = gz + dz
                    val backwardTileZ = gz - dz
                    var tile: Square?

                    if (rightTileX >= minX) {
                        if (forwardTileZ >= minZ) {
                            tile = tiles[rightTileX][forwardTileZ]
                            if (tile != null && tile.drawFront) fill(tile, true)
                        }
                        if (backwardTileZ < maxZ) {
                            tile = tiles[rightTileX][backwardTileZ]
                            if (tile != null && tile.drawFront) fill(tile, true)
                        }
                    }

                    if (leftTileX < maxX) {
                        if (forwardTileZ >= minZ) {
                            tile = tiles[leftTileX][forwardTileZ]
                            if (tile != null && tile.drawFront) fill(tile, true)
                        }
                        if (backwardTileZ < maxZ) {
                            tile = tiles[leftTileX][backwardTileZ]
                            if (tile != null && tile.drawFront) fill(tile, true)
                        }
                    }

                    if (fillLeft == 0) {
                        click = false
                        return
                    }
                }
            }
        }

        for (level in minLevel until maxTileLevel) {
            val tiles = squares[level]
            for (dx in -50..0) {
                val rightTileX = gx + dx
                val leftTileX = gx - dx

                if (rightTileX < minX && leftTileX >= maxX) {
                    continue
                }

                for (dz in -50..0) {
                    val forwardTileZ = gz + dz
                    val backgroundTileZ = gz - dz
                    var tile: Square?

                    if (rightTileX >= minX) {
                        if (forwardTileZ >= minZ) {
                            tile = tiles[rightTileX][forwardTileZ]
                            if (tile != null && tile.drawFront) fill(tile, false)
                        }
                        if (backgroundTileZ < maxZ) {
                            tile = tiles[rightTileX][backgroundTileZ]
                            if (tile != null && tile.drawFront) fill(tile, false)
                        }
                    }

                    if (leftTileX < maxX) {
                        if (forwardTileZ >= minZ) {
                            tile = tiles[leftTileX][forwardTileZ]
                            if (tile != null && tile.drawFront) fill(tile, false)
                        }
                        if (backgroundTileZ < maxZ) {
                            tile = tiles[leftTileX][backgroundTileZ]
                            if (tile != null && tile.drawFront) fill(tile, false)
                        }
                    }

                    if (fillLeft == 0) {
                        click = false
                        return
                    }
                }
            }
        }

        click = false
    }

    private fun calcOcclude() {
        val count = numOccluders[maxLevel]
        var numActive = 0

        for (i in 0 until count) {
            val occluder = occluder(maxLevel, i) ?: continue

            if (occluder.type == 1) {
                val deltaMaxY = occluder.minTileX + 50 - gx
                if (deltaMaxY in 0..100) {
                    var deltaMinTileZ = occluder.minTileZ + 50 - gz
                    if (deltaMinTileZ < 0) deltaMinTileZ = 0
                    var deltaMaxTileZ = occluder.maxTileZ + 50 - gz
                    if (deltaMaxTileZ > 100) deltaMaxTileZ = 100

                    var ok = false
                    while (deltaMinTileZ <= deltaMaxTileZ) {
                        if (visAt(deltaMaxY * 101 + deltaMinTileZ++)) {
                            ok = true
                            break
                        }
                    }

                    if (ok) {
                        var deltaMaxTileX = cx - occluder.minX
                        if (deltaMaxTileX > 32) {
                            occluder.mode = 1
                        } else {
                            if (deltaMaxTileX >= -32) {
                                continue
                            }
                            occluder.mode = 2
                            deltaMaxTileX = -deltaMaxTileX
                        }

                        occluder.minDeltaZ = ((occluder.minZ - cz) shl 8) / deltaMaxTileX
                        occluder.maxDeltaZ = ((occluder.maxZ - cz) shl 8) / deltaMaxTileX
                        occluder.minDeltaY = ((occluder.minY - cy) shl 8) / deltaMaxTileX
                        occluder.maxDeltaY = ((occluder.maxY - cy) shl 8) / deltaMaxTileX
                        activeOccluders[numActive++] = occluder
                    }
                }
            } else if (occluder.type == 2) {
                val deltaMaxY = occluder.minTileZ + 50 - gz
                if (deltaMaxY in 0..100) {
                    var deltaMinTileZ = occluder.minTileX + 50 - gx
                    if (deltaMinTileZ < 0) deltaMinTileZ = 0
                    var deltaMaxTileZ = occluder.maxTileX + 50 - gx
                    if (deltaMaxTileZ > 100) deltaMaxTileZ = 100

                    var ok = false
                    while (deltaMinTileZ <= deltaMaxTileZ) {
                        if (visAt(deltaMinTileZ++ * 101 + deltaMaxY)) {
                            ok = true
                            break
                        }
                    }

                    if (ok) {
                        var deltaMaxTileX = cz - occluder.minZ
                        if (deltaMaxTileX > 32) {
                            occluder.mode = 3
                        } else {
                            if (deltaMaxTileX >= -32) {
                                continue
                            }
                            occluder.mode = 4
                            deltaMaxTileX = -deltaMaxTileX
                        }

                        occluder.minDeltaX = ((occluder.minX - cx) shl 8) / deltaMaxTileX
                        occluder.maxDeltaX = ((occluder.maxX - cx) shl 8) / deltaMaxTileX
                        occluder.minDeltaY = ((occluder.minY - cy) shl 8) / deltaMaxTileX
                        occluder.maxDeltaY = ((occluder.maxY - cy) shl 8) / deltaMaxTileX
                        activeOccluders[numActive++] = occluder
                    }
                }
            } else if (occluder.type == 4) {
                val deltaMaxY = occluder.minY - cy
                if (deltaMaxY > 128) {
                    var deltaMinTileZ = occluder.minTileZ + 50 - gz
                    if (deltaMinTileZ < 0) deltaMinTileZ = 0
                    var deltaMaxTileZ = occluder.maxTileZ + 50 - gz
                    if (deltaMaxTileZ > 100) deltaMaxTileZ = 100

                    if (deltaMinTileZ <= deltaMaxTileZ) {
                        var deltaMinTileX = occluder.minTileX + 50 - gx
                        if (deltaMinTileX < 0) deltaMinTileX = 0
                        var deltaMaxTileX = occluder.maxTileX + 50 - gx
                        if (deltaMaxTileX > 100) deltaMaxTileX = 100

                        var ok = false
                        find_visible_tile@ for (x in deltaMinTileX..deltaMaxTileX) {
                            for (z in deltaMinTileZ..deltaMaxTileZ) {
                                if (visAt(x * 101 + z)) {
                                    ok = true
                                    break@find_visible_tile
                                }
                            }
                        }

                        if (ok) {
                            occluder.mode = 5
                            occluder.minDeltaX = ((occluder.minX - cx) shl 8) / deltaMaxY
                            occluder.maxDeltaX = ((occluder.maxX - cx) shl 8) / deltaMaxY
                            occluder.minDeltaZ = ((occluder.minZ - cz) shl 8) / deltaMaxY
                            occluder.maxDeltaZ = ((occluder.maxZ - cz) shl 8) / deltaMaxY
                            activeOccluders[numActive++] = occluder
                        }
                    }
                }
            }
        }
        numActiveOccluders = numActive
    }


    private fun fill(next: Square, checkAdjacentIn: Boolean) {
        var checkAdjacent = checkAdjacentIn
        fillQueue.push(next)

        while (true) {
            var tile: Square?
            do {
                tile = fillQueue.popFront() ?: return
            } while (!tile!!.drawBack)
            tile = tile!!

            val tileX = tile.x
            val tileZ = tile.z
            val level = tile.level
            val originalLevel = tile.originalLevel
            val tiles = squares[level]

            if (tile.drawFront) {
                if (checkAdjacent) {
                    if (level > 0) {
                        val above = squares[level - 1][tileX][tileZ]
                        if (above != null && above.drawBack) {
                            continue
                        }
                    }

                    if (tileX <= gx && tileX > minX) {
                        val adjacent = tiles[tileX - 1][tileZ]
                        if (adjacent != null && adjacent.drawBack && (adjacent.drawFront || tile.spriteSpans and 0x1 == 0)) {
                            continue
                        }
                    }
                    if (tileX >= gx && tileX < maxX - 1) {
                        val adjacent = tiles[tileX + 1][tileZ]
                        if (adjacent != null && adjacent.drawBack && (adjacent.drawFront || tile.spriteSpans and 0x4 == 0)) {
                            continue
                        }
                    }
                    if (tileZ <= gz && tileZ > minZ) {
                        val adjacent = tiles[tileX][tileZ - 1]
                        if (adjacent != null && adjacent.drawBack && (adjacent.drawFront || tile.spriteSpans and 0x8 == 0)) {
                            continue
                        }
                    }
                    if (tileZ >= gz && tileZ < maxZ - 1) {
                        val adjacent = tiles[tileX][tileZ + 1]
                        if (adjacent != null && adjacent.drawBack && (adjacent.drawFront || tile.spriteSpans and 0x2 == 0)) {
                            continue
                        }
                    }
                } else {
                    checkAdjacent = true
                }

                tile.drawFront = false

                val linkedSquare = tile.linkedSquare
                if (linkedSquare != null) {
                    val linkedGround = linkedSquare.ground
                    val linkedQuick = linkedSquare.quickGround
                    if (linkedQuick == null) {
                        if (linkedGround != null && !groundOccluded(0, tileX, tileZ)) {
                            renderGround(tileX, tileZ, linkedGround, cameraSinX, cameraCosX, cameraSinY, cameraCosY)
                        }
                    } else if (!groundOccluded(0, tileX, tileZ)) {
                        renderQuickGround(linkedQuick, 0, tileX, tileZ, cameraSinX, cameraCosX, cameraSinY, cameraCosY)
                    }

                    linkedSquare.wall?.let { wall ->
                        wall.model1?.worldRender(0, cameraSinX, cameraCosX, cameraSinY, cameraCosY, wall.x - cx, wall.y - cy, wall.z - cz, wall.typecode)
                    }

                    for (i in 0 until linkedSquare.spriteCount) {
                        linkedSquare.sprites[i]?.let { sprite ->
                            sprite.model?.worldRender(sprite.yaw, cameraSinX, cameraCosX, cameraSinY, cameraCosY, sprite.x - cx, sprite.y - cy, sprite.z - cz, sprite.typecode)
                        }
                    }
                }

                var tileDrawn = false
                val tileGround = tile.ground
                val tileQuick = tile.quickGround
                if (tileQuick == null) {
                    if (tileGround != null && !groundOccluded(originalLevel, tileX, tileZ)) {
                        tileDrawn = true
                        renderGround(tileX, tileZ, tileGround, cameraSinX, cameraCosX, cameraSinY, cameraCosY)
                    }
                } else if (!groundOccluded(originalLevel, tileX, tileZ)) {
                    tileDrawn = true
                    renderQuickGround(tileQuick, originalLevel, tileX, tileZ, cameraSinX, cameraCosX, cameraSinY, cameraCosY)
                }

                var direction = 0
                var frontWallTypes = 0

                val wall = tile.wall
                val decor = tile.decor

                if (wall != null || decor != null) {
                    if (gx == tileX) {
                        direction += 1
                    } else if (gx < tileX) {
                        direction += 2
                    }

                    if (gz == tileZ) {
                        direction += 3
                    } else if (gz > tileZ) {
                        direction += 6
                    }

                    frontWallTypes = PRETAB[direction]
                    tile.backWallTypes = POSTTAB[direction]
                }

                if (wall != null) {
                    if (wall.angle1 and MIDTAB[direction] == 0) {
                        tile.cornerSides = 0
                    } else if (wall.angle1 == 16) {
                        tile.cornerSides = 3
                        tile.sidesBeforeCorner = MIDDEP_16[direction]
                        tile.sidesAfterCorner = 3 - tile.sidesBeforeCorner
                    } else if (wall.angle1 == 32) {
                        tile.cornerSides = 6
                        tile.sidesBeforeCorner = MIDDEP_32[direction]
                        tile.sidesAfterCorner = 6 - tile.sidesBeforeCorner
                    } else if (wall.angle1 == 64) {
                        tile.cornerSides = 12
                        tile.sidesBeforeCorner = MIDDEP_64[direction]
                        tile.sidesAfterCorner = 12 - tile.sidesBeforeCorner
                    } else {
                        tile.cornerSides = 9
                        tile.sidesBeforeCorner = MIDDEP_128[direction]
                        tile.sidesAfterCorner = 9 - tile.sidesBeforeCorner
                    }

                    if (wall.angle1 and frontWallTypes != 0 && !wallOccluded(originalLevel, tileX, tileZ, wall.angle1)) {
                        wall.model1?.worldRender(0, cameraSinX, cameraCosX, cameraSinY, cameraCosY, wall.x - cx, wall.y - cy, wall.z - cz, wall.typecode)
                    }

                    if (wall.angle2 and frontWallTypes != 0 && !wallOccluded(originalLevel, tileX, tileZ, wall.angle2)) {
                        wall.model2?.worldRender(0, cameraSinX, cameraCosX, cameraSinY, cameraCosY, wall.x - cx, wall.y - cy, wall.z - cz, wall.typecode)
                    }
                }

                if (decor != null && !spriteOccluded(originalLevel, tileX, tileZ, decor.model.minY)) {
                    if (decor.wshape and frontWallTypes != 0) {
                        decor.model.worldRender(decor.angle, cameraSinX, cameraCosX, cameraSinY, cameraCosY, decor.x - cx, decor.y - cy, decor.z - cz, decor.typecode)
                    } else if (decor.wshape and 0x300 != 0) {
                        val x = decor.x - cx
                        val y = decor.y - cy
                        val z = decor.z - cz
                        val angle = decor.angle

                        val nearestX = if (angle == LocAngle.NORTH || angle == LocAngle.EAST) -x else x
                        val nearestZ = if (angle == LocAngle.EAST || angle == LocAngle.SOUTH) -z else z

                        if (decor.wshape and 0x100 != 0 && nearestZ < nearestX) {
                            val drawX = x + DECORXOF[angle]
                            val drawZ = z + DECORZOF[angle]
                            decor.model.worldRender(angle * 512 + 256, cameraSinX, cameraCosX, cameraSinY, cameraCosY, drawX, y, drawZ, decor.typecode)
                        }

                        if (decor.wshape and 0x200 != 0 && nearestZ > nearestX) {
                            val drawX = x + DECORXOF2[angle]
                            val drawZ = z + DECORZOF2[angle]
                            decor.model.worldRender((angle * 512 + 1280) and 0x7ff, cameraSinX, cameraCosX, cameraSinY, cameraCosY, drawX, y, drawZ, decor.typecode)
                        }
                    }
                }

                if (tileDrawn) {
                    tile.groundDecor?.let { gd ->
                        gd.model?.worldRender(0, cameraSinX, cameraCosX, cameraSinY, cameraCosY, gd.x - cx, gd.y - cy, gd.z - cz, gd.typecode)
                    }

                    val objs = tile.groundObject
                    if (objs != null && objs.height == 0) {
                        objs.bottomObj?.worldRender(0, cameraSinX, cameraCosX, cameraSinY, cameraCosY, objs.x - cx, objs.y - cy, objs.z - cz, objs.typecode)
                        objs.middleObj?.worldRender(0, cameraSinX, cameraCosX, cameraSinY, cameraCosY, objs.x - cx, objs.y - cy, objs.z - cz, objs.typecode)
                        objs.topObj?.worldRender(0, cameraSinX, cameraCosX, cameraSinY, cameraCosY, objs.x - cx, objs.y - cy, objs.z - cz, objs.typecode)
                    }
                }

                val spans = tile.spriteSpans

                if (spans != 0) {
                    if (tileX < gx && spans and 0x4 != 0) {
                        val adjacent = tiles[tileX + 1][tileZ]
                        if (adjacent != null && adjacent.drawBack) fillQueue.push(adjacent)
                    }
                    if (tileZ < gz && spans and 0x2 != 0) {
                        val adjacent = tiles[tileX][tileZ + 1]
                        if (adjacent != null && adjacent.drawBack) fillQueue.push(adjacent)
                    }
                    if (tileX > gx && spans and 0x1 != 0) {
                        val adjacent = tiles[tileX - 1][tileZ]
                        if (adjacent != null && adjacent.drawBack) fillQueue.push(adjacent)
                    }
                    if (tileZ > gz && spans and 0x8 != 0) {
                        val adjacent = tiles[tileX][tileZ - 1]
                        if (adjacent != null && adjacent.drawBack) fillQueue.push(adjacent)
                    }
                }
            }

            if (tile.cornerSides != 0) {
                var draw = true
                for (i in 0 until tile.spriteCount) {
                    val sprite = tile.sprites[i] ?: continue
                    if (sprite.cycle != cycleNo && tile.spriteSpan[i] and tile.cornerSides == tile.sidesBeforeCorner) {
                        draw = false
                        break
                    }
                }

                if (draw) {
                    val wall = tile.wall
                    if (wall != null && !wallOccluded(originalLevel, tileX, tileZ, wall.angle1)) {
                        wall.model1?.worldRender(0, cameraSinX, cameraCosX, cameraSinY, cameraCosY, wall.x - cx, wall.y - cy, wall.z - cz, wall.typecode)
                    }
                    tile.cornerSides = 0
                }
            }

            if (tile.drawSprites) {
                try {
                    val spriteCount = tile.spriteCount
                    tile.drawSprites = false
                    var spriteBufferSize = 0

                    iterate_sprites@ for (i in 0 until spriteCount) {
                        val sprite = tile.sprites[i]
                        if (sprite == null || sprite.cycle == cycleNo) {
                            continue
                        }

                        for (x in sprite.minTileX..sprite.maxTileX) {
                            for (z in sprite.minTileZ..sprite.maxTileZ) {
                                val other = tiles[x][z]!!

                                if (other.drawFront) {
                                    tile.drawSprites = true
                                    continue@iterate_sprites
                                }

                                if (other.cornerSides == 0) {
                                    continue
                                }

                                var spans = 0
                                if (x > sprite.minTileX) spans += 1
                                if (x < sprite.maxTileX) spans += 4
                                if (z > sprite.minTileZ) spans += 8
                                if (z < sprite.maxTileZ) spans += 2

                                if (spans and other.cornerSides == tile.sidesAfterCorner) {
                                    tile.drawSprites = true
                                    continue@iterate_sprites
                                }
                            }
                        }

                        spriteBuffer[spriteBufferSize++] = sprite

                        var minTileDistanceX = gx - sprite.minTileX
                        val maxTileDistanceX = sprite.maxTileX - gx
                        if (maxTileDistanceX > minTileDistanceX) {
                            minTileDistanceX = maxTileDistanceX
                        }

                        val minTileDistanceZ = gz - sprite.minTileZ
                        val maxTileDistanceZ = sprite.maxTileZ - gz
                        if (maxTileDistanceZ > minTileDistanceZ) {
                            sprite.distance = minTileDistanceX + maxTileDistanceZ
                        } else {
                            sprite.distance = minTileDistanceX + minTileDistanceZ
                        }
                    }

                    while (spriteBufferSize > 0) {
                        var farthestDistance = -50
                        var farthestIndex = -1

                        for (index in 0 until spriteBufferSize) {
                            val sprite = spriteBuffer[index] ?: continue
                            if (sprite.cycle != cycleNo) {
                                if (sprite.distance > farthestDistance) {
                                    farthestDistance = sprite.distance
                                    farthestIndex = index
                                } else if (sprite.distance == farthestDistance) {
                                    val farthest = spriteBuffer[farthestIndex]
                                    if (farthest != null) {
                                        val dx = sprite.x - cx
                                        val dz = sprite.z - cz
                                        val fdx = farthest.x - cx
                                        val fdz = farthest.z - cz
                                        if (dx * dx + dz * dz > fdx * fdx + fdz * fdz) {
                                            farthestIndex = index
                                        }
                                    }
                                }
                            }
                        }

                        if (farthestIndex == -1) {
                            break
                        }

                        val farthest = spriteBuffer[farthestIndex]
                        if (farthest != null) {
                            farthest.cycle = cycleNo
                            if (!spriteOccluded2(originalLevel, farthest.minTileX, farthest.maxTileX, farthest.minTileZ, farthest.maxTileZ, farthest.model?.minY ?: 0)) {
                                farthest.model?.worldRender(farthest.yaw, cameraSinX, cameraCosX, cameraSinY, cameraCosY, farthest.x - cx, farthest.y - cy, farthest.z - cz, farthest.typecode)
                            }

                            for (x in farthest.minTileX..farthest.maxTileX) {
                                for (z in farthest.minTileZ..farthest.maxTileZ) {
                                    val occupied = tiles[x][z]!!
                                    if (occupied.cornerSides != 0) {
                                        fillQueue.push(occupied)
                                    } else if ((x != tileX || z != tileZ) && occupied.drawBack) {
                                        fillQueue.push(occupied)
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    tile.drawSprites = false
                }

                if (tile.drawSprites) {
                    continue
                }
            }

            if (!tile.drawBack || tile.cornerSides != 0) {
                continue
            }

            if (tileX <= gx && tileX > minX) {
                val adjacent = tiles[tileX - 1][tileZ]
                if (adjacent != null && adjacent.drawBack) continue
            }
            if (tileX >= gx && tileX < maxX - 1) {
                val adjacent = tiles[tileX + 1][tileZ]
                if (adjacent != null && adjacent.drawBack) continue
            }
            if (tileZ <= gz && tileZ > minZ) {
                val adjacent = tiles[tileX][tileZ - 1]
                if (adjacent != null && adjacent.drawBack) continue
            }
            if (tileZ >= gz && tileZ < maxZ - 1) {
                val adjacent = tiles[tileX][tileZ + 1]
                if (adjacent != null && adjacent.drawBack) continue
            }

            tile.drawBack = false
            fillLeft--

            val objs = tile.groundObject
            if (objs != null && objs.height != 0) {
                objs.bottomObj?.worldRender(0, cameraSinX, cameraCosX, cameraSinY, cameraCosY, objs.x - cx, objs.y - cy - objs.height, objs.z - cz, objs.typecode)
                objs.middleObj?.worldRender(0, cameraSinX, cameraCosX, cameraSinY, cameraCosY, objs.x - cx, objs.y - cy - objs.height, objs.z - cz, objs.typecode)
                objs.topObj?.worldRender(0, cameraSinX, cameraCosX, cameraSinY, cameraCosY, objs.x - cx, objs.y - cy - objs.height, objs.z - cz, objs.typecode)
            }

            if (tile.backWallTypes != 0) {
                val decor = tile.decor
                if (decor != null && !spriteOccluded(originalLevel, tileX, tileZ, decor.model.minY)) {
                    if (decor.wshape and tile.backWallTypes != 0) {
                        decor.model.worldRender(decor.angle, cameraSinX, cameraCosX, cameraSinY, cameraCosY, decor.x - cx, decor.y - cy, decor.z - cz, decor.typecode)
                    } else if (decor.wshape and 0x300 != 0) {
                        val x = decor.x - cx
                        val y = decor.y - cy
                        val z = decor.z - cz
                        val angle = decor.angle

                        val nearestX = if (angle == LocAngle.NORTH || angle == LocAngle.EAST) -x else x
                        val nearestZ = if (angle == LocAngle.EAST || angle == LocAngle.SOUTH) -z else z

                        if (decor.wshape and 0x100 != 0 && nearestZ >= nearestX) {
                            val drawX = x + DECORXOF[angle]
                            val drawZ = z + DECORZOF[angle]
                            decor.model.worldRender(angle * 512 + 256, cameraSinX, cameraCosX, cameraSinY, cameraCosY, drawX, y, drawZ, decor.typecode)
                        }

                        if (decor.wshape and 0x200 != 0 && nearestZ <= nearestX) {
                            val drawX = x + DECORXOF2[angle]
                            val drawZ = z + DECORZOF2[angle]
                            decor.model.worldRender((angle * 512 + 1280) and 0x7ff, cameraSinX, cameraCosX, cameraSinY, cameraCosY, drawX, y, drawZ, decor.typecode)
                        }
                    }
                }

                val wall = tile.wall
                if (wall != null) {
                    if (wall.angle2 and tile.backWallTypes != 0 && !wallOccluded(originalLevel, tileX, tileZ, wall.angle2)) {
                        wall.model2?.worldRender(0, cameraSinX, cameraCosX, cameraSinY, cameraCosY, wall.x - cx, wall.y - cy, wall.z - cz, wall.typecode)
                    }
                    if (wall.angle1 and tile.backWallTypes != 0 && !wallOccluded(originalLevel, tileX, tileZ, wall.angle1)) {
                        wall.model1?.worldRender(0, cameraSinX, cameraCosX, cameraSinY, cameraCosY, wall.x - cx, wall.y - cy, wall.z - cz, wall.typecode)
                    }
                }
            }

            if (level < maxTileLevel - 1) {
                val above = squares[level + 1][tileX][tileZ]
                if (above != null && above.drawBack) fillQueue.push(above)
            }
            if (tileX < gx) {
                val adjacent = tiles[tileX + 1][tileZ]
                if (adjacent != null && adjacent.drawBack) fillQueue.push(adjacent)
            }
            if (tileZ < gz) {
                val adjacent = tiles[tileX][tileZ + 1]
                if (adjacent != null && adjacent.drawBack) fillQueue.push(adjacent)
            }
            if (tileX > gx) {
                val adjacent = tiles[tileX - 1][tileZ]
                if (adjacent != null && adjacent.drawBack) fillQueue.push(adjacent)
            }
            if (tileZ > gz) {
                val adjacent = tiles[tileX][tileZ - 1]
                if (adjacent != null && adjacent.drawBack) fillQueue.push(adjacent)
            }
        }
    }


    private fun renderQuickGround(
        ground: QuickGround, level: Int, tileX: Int, tileZ: Int,
        sinEyePitch: Int, cosEyePitch: Int, sinEyeYaw: Int, cosEyeYaw: Int,
    ) {
        var x0: Int
        var z0: Int
        var x1: Int
        var z1: Int
        var x2: Int
        var z2: Int
        var x3: Int
        var z3: Int

        x3 = (tileX shl 7) - cx
        x0 = x3
        z1 = (tileZ shl 7) - cz
        z0 = z1
        x2 = x0 + 128
        x1 = x2
        z3 = z0 + 128
        z2 = z3

        var y0 = groundh[level][tileX][tileZ] - cy
        var y1 = groundh[level][tileX + 1][tileZ] - cy
        var y2 = groundh[level][tileX + 1][tileZ + 1] - cy
        var y3 = groundh[level][tileX][tileZ + 1] - cy

        var tmp = (z0 * sinEyeYaw + x0 * cosEyeYaw) shr 16
        z0 = (z0 * cosEyeYaw - x0 * sinEyeYaw) shr 16
        x0 = tmp

        tmp = (y0 * cosEyePitch - z0 * sinEyePitch) shr 16
        z0 = (y0 * sinEyePitch + z0 * cosEyePitch) shr 16
        y0 = tmp
        if (z0 < 50) return

        tmp = (z1 * sinEyeYaw + x1 * cosEyeYaw) shr 16
        z1 = (z1 * cosEyeYaw - x1 * sinEyeYaw) shr 16
        x1 = tmp

        tmp = (y1 * cosEyePitch - z1 * sinEyePitch) shr 16
        z1 = (y1 * sinEyePitch + z1 * cosEyePitch) shr 16
        y1 = tmp
        if (z1 < 50) return

        tmp = (z2 * sinEyeYaw + x2 * cosEyeYaw) shr 16
        z2 = (z2 * cosEyeYaw - x2 * sinEyeYaw) shr 16
        x2 = tmp

        tmp = (y2 * cosEyePitch - z2 * sinEyePitch) shr 16
        z2 = (y2 * sinEyePitch + z2 * cosEyePitch) shr 16
        y2 = tmp
        if (z2 < 50) return

        tmp = (z3 * sinEyeYaw + x3 * cosEyeYaw) shr 16
        z3 = (z3 * cosEyeYaw - x3 * sinEyeYaw) shr 16
        x3 = tmp

        tmp = (y3 * cosEyePitch - z3 * sinEyePitch) shr 16
        z3 = (y3 * sinEyePitch + z3 * cosEyePitch) shr 16
        y3 = tmp
        if (z3 < 50) return

        val px0 = Pix3D.originX + ((x0 shl 9) / z0)
        val py0 = Pix3D.originY + ((y0 shl 9) / z0)
        val pz0 = Pix3D.originX + ((x1 shl 9) / z1)
        val px1 = Pix3D.originY + ((y1 shl 9) / z1)
        val py1 = Pix3D.originX + ((x2 shl 9) / z2)
        val pz1 = Pix3D.originY + ((y2 shl 9) / z2)
        val px3 = Pix3D.originX + ((x3 shl 9) / z3)
        val py3 = Pix3D.originY + ((y3 shl 9) / z3)

        Pix3D.trans = 0

        if ((py1 - px3) * (px1 - py3) - (pz1 - py3) * (pz0 - px3) > 0) {
            Pix3D.hclip = py1 < 0 || px3 < 0 || pz0 < 0 || py1 > Pix2D.sizeX ||
                px3 > Pix2D.sizeX || pz0 > Pix2D.sizeX

            if (click && insideTriangle(clickX, clickY, pz1, py3, px1, py1, px3, pz0)) {
                groundX = tileX
                groundZ = tileZ
            }

            if (ground.texture != -1) {
                if (!lowMem) {
                    if (ground.flat) {
                        Pix3D.textureTriangle(
                            py1, px3, pz0,
                            pz1, py3, px1,
                            ground.colourNE, ground.colourNW, ground.colourSE,
                            x0, y0, z0,
                            x1, x3,
                            y1, y3,
                            z1, z3,
                            ground.texture,
                        )
                    } else {
                        Pix3D.textureTriangle(
                            py1, px3, pz0,
                            pz1, py3, px1,
                            ground.colourNE, ground.colourNW, ground.colourSE,
                            x2, y2, z2,
                            x3, x1,
                            y3, y1,
                            z3, z1,
                            ground.texture,
                        )
                    }
                } else {
                    val textureAverage = TEXTURE_AVERAGE[ground.texture]
                    Pix3D.gouraudTriangle(
                        py1, px3, pz0,
                        pz1, py3, px1,
                        getTable(textureAverage, ground.colourNE), getTable(textureAverage, ground.colourNW), getTable(textureAverage, ground.colourSE),
                    )
                }
            } else if (ground.colourNE != 12345678) {
                Pix3D.gouraudTriangle(
                    py1, px3, pz0,
                    pz1, py3, px1,
                    ground.colourNE, ground.colourNW, ground.colourSE,
                )
            }
        }

        if ((px0 - pz0) * (py3 - px1) - (py0 - px1) * (px3 - pz0) > 0) {
            Pix3D.hclip = px0 < 0 || pz0 < 0 || px3 < 0 || px0 > Pix2D.sizeX ||
                pz0 > Pix2D.sizeX || px3 > Pix2D.sizeX

            if (click && insideTriangle(clickX, clickY, py0, px1, py3, px0, pz0, px3)) {
                groundX = tileX
                groundZ = tileZ
            }

            if (ground.texture != -1) {
                if (!lowMem) {
                    Pix3D.textureTriangle(
                        px0, pz0, px3,
                        py0, px1, py3,
                        ground.colourSW, ground.colourSE, ground.colourNW,
                        x0, y0, z0,
                        x1, x3,
                        y1, y3,
                        z1, z3,
                        ground.texture,
                    )
                } else {
                    val textureAverage = TEXTURE_AVERAGE[ground.texture]
                    Pix3D.gouraudTriangle(
                        px0, pz0, px3,
                        py0, px1, py3,
                        getTable(textureAverage, ground.colourSW), getTable(textureAverage, ground.colourSE), getTable(textureAverage, ground.colourNW),
                    )
                }
            } else if (ground.colourSW != 12345678) {
                Pix3D.gouraudTriangle(
                    px0, pz0, px3,
                    py0, px1, py3,
                    ground.colourSW, ground.colourSE, ground.colourNW,
                )
            }
        }
    }

    private fun renderGround(
        tileX: Int, tileZ: Int, ground: Ground,
        sinEyePitch: Int, cosEyePitch: Int, sinEyeYaw: Int, cosEyeYaw: Int,
    ) {
        var vertexCount = ground.vertexX.size
        val faceTexture = ground.faceTexture

        for (i in 0 until vertexCount) {
            var x = ground.vertexX[i] - cx
            var y = ground.vertexY[i] - cy
            var z = ground.vertexZ[i] - cz

            var tmp = (z * sinEyeYaw + x * cosEyeYaw) shr 16
            z = (z * cosEyeYaw - x * sinEyeYaw) shr 16
            x = tmp

            tmp = (y * cosEyePitch - z * sinEyePitch) shr 16
            z = (y * sinEyePitch + z * cosEyePitch) shr 16
            y = tmp

            if (z < 50) {
                return
            }

            if (faceTexture != null) {
                Ground.drawTextureVertexX[i] = x
                Ground.drawTextureVertexY[i] = y
                Ground.drawTextureVertexZ[i] = z
            }

            Ground.drawVertexX[i] = Pix3D.originX + ((x shl 9) / z)
            Ground.drawVertexY[i] = Pix3D.originY + ((y shl 9) / z)
        }

        Pix3D.trans = 0

        vertexCount = ground.faceVertexA.size
        for (v in 0 until vertexCount) {
            val a = ground.faceVertexA[v]
            val b = ground.faceVertexB[v]
            val c = ground.faceVertexC[v]

            val x0 = Ground.drawVertexX[a]
            val x1 = Ground.drawVertexX[b]
            val x2 = Ground.drawVertexX[c]

            val y0 = Ground.drawVertexY[a]
            val y1 = Ground.drawVertexY[b]
            val y2 = Ground.drawVertexY[c]

            if ((x0 - x1) * (y2 - y1) - (y0 - y1) * (x2 - x1) > 0) {
                Pix3D.hclip = x0 < 0 || x1 < 0 || x2 < 0 ||
                    x0 > Pix2D.sizeX || x1 > Pix2D.sizeX ||
                    x2 > Pix2D.sizeX

                if (click && insideTriangle(clickX, clickY, y0, y1, y2, x0, x1, x2)) {
                    groundX = tileX
                    groundZ = tileZ
                }

                if (faceTexture != null && faceTexture[v] != -1) {
                    if (!lowMem) {
                        if (ground.flat) {
                            Pix3D.textureTriangle(
                                x0, x1, x2,
                                y0, y1, y2,
                                ground.faceColourA[v], ground.faceColourB[v], ground.faceColourC[v],
                                Ground.drawTextureVertexX[0], Ground.drawTextureVertexY[0], Ground.drawTextureVertexZ[0],
                                Ground.drawTextureVertexX[1], Ground.drawTextureVertexX[3],
                                Ground.drawTextureVertexY[1], Ground.drawTextureVertexY[3],
                                Ground.drawTextureVertexZ[1], Ground.drawTextureVertexZ[3],
                                faceTexture[v],
                            )
                        } else {
                            Pix3D.textureTriangle(
                                x0, x1, x2,
                                y0, y1, y2,
                                ground.faceColourA[v], ground.faceColourB[v], ground.faceColourC[v],
                                Ground.drawTextureVertexX[a], Ground.drawTextureVertexY[a], Ground.drawTextureVertexZ[a],
                                Ground.drawTextureVertexX[b], Ground.drawTextureVertexX[c],
                                Ground.drawTextureVertexY[b], Ground.drawTextureVertexY[c],
                                Ground.drawTextureVertexZ[b], Ground.drawTextureVertexZ[c],
                                faceTexture[v],
                            )
                        }
                    } else {
                        val textureAverage = TEXTURE_AVERAGE[faceTexture[v]]
                        Pix3D.gouraudTriangle(
                            x0, x1, x2,
                            y0, y1, y2,
                            getTable(textureAverage, ground.faceColourA[v]), getTable(textureAverage, ground.faceColourB[v]), getTable(textureAverage, ground.faceColourC[v]),
                        )
                    }
                } else if (ground.faceColourA[v] != 12345678) {
                    Pix3D.gouraudTriangle(
                        x0, x1, x2,
                        y0, y1, y2,
                        ground.faceColourA[v], ground.faceColourB[v], ground.faceColourC[v],
                    )
                }
            }
        }
    }

    private fun groundOccluded(level: Int, x: Int, z: Int): Boolean {
        val cycle = occlusionCycle[level][x][z]
        return if (cycle == -cycleNo) {
            false
        } else if (cycle == cycleNo) {
            true
        } else {
            val sx = x shl 7
            val sz = z shl 7
            if (
                occluded(sx + 1, groundh[level][x][z], sz + 1) &&
                occluded(sx + 128 - 1, groundh[level][x + 1][z], sz + 1) &&
                occluded(sx + 128 - 1, groundh[level][x + 1][z + 1], sz + 128 - 1) &&
                occluded(sx + 1, groundh[level][x][z + 1], sz + 128 - 1)
            ) {
                occlusionCycle[level][x][z] = cycleNo
                true
            } else {
                occlusionCycle[level][x][z] = -cycleNo
                false
            }
        }
    }

    private fun wallOccluded(level: Int, x: Int, z: Int, type: Int): Boolean {
        if (!groundOccluded(level, x, z)) {
            return false
        }

        val sceneX = x shl 7
        val sceneZ = z shl 7
        val sceneY = groundh[level][x][z] - 1
        val y0 = sceneY - 120
        val y1 = sceneY - 230
        val y2 = sceneY - 238
        if (type < 16) {
            if (type == 1) {
                if (sceneX > cx) {
                    if (!occluded(sceneX, sceneY, sceneZ)) return false
                    if (!occluded(sceneX, sceneY, sceneZ + 128)) return false
                }
                if (level > 0) {
                    if (!occluded(sceneX, y0, sceneZ)) return false
                    if (!occluded(sceneX, y0, sceneZ + 128)) return false
                }
                if (!occluded(sceneX, y1, sceneZ)) return false
                return occluded(sceneX, y1, sceneZ + 128)
            }
            if (type == 2) {
                if (sceneZ < cz) {
                    if (!occluded(sceneX, sceneY, sceneZ + 128)) return false
                    if (!occluded(sceneX + 128, sceneY, sceneZ + 128)) return false
                }
                if (level > 0) {
                    if (!occluded(sceneX, y0, sceneZ + 128)) return false
                    if (!occluded(sceneX + 128, y0, sceneZ + 128)) return false
                }
                if (!occluded(sceneX, y1, sceneZ + 128)) return false
                return occluded(sceneX + 128, y1, sceneZ + 128)
            }
            if (type == 4) {
                if (sceneX < cx) {
                    if (!occluded(sceneX + 128, sceneY, sceneZ)) return false
                    if (!occluded(sceneX + 128, sceneY, sceneZ + 128)) return false
                }
                if (level > 0) {
                    if (!occluded(sceneX + 128, y0, sceneZ)) return false
                    if (!occluded(sceneX + 128, y0, sceneZ + 128)) return false
                }
                if (!occluded(sceneX + 128, y1, sceneZ)) return false
                return occluded(sceneX + 128, y1, sceneZ + 128)
            }
            if (type == 8) {
                if (sceneZ > cz) {
                    if (!occluded(sceneX, sceneY, sceneZ)) return false
                    if (!occluded(sceneX + 128, sceneY, sceneZ)) return false
                }
                if (level > 0) {
                    if (!occluded(sceneX, y0, sceneZ)) return false
                    if (!occluded(sceneX + 128, y0, sceneZ)) return false
                }
                if (!occluded(sceneX, y1, sceneZ)) return false
                return occluded(sceneX + 128, y1, sceneZ)
            }
        }

        if (!occluded(sceneX + 64, y2, sceneZ + 64)) {
            return false
        } else if (type == 16) {
            return occluded(sceneX, y1, sceneZ + 128)
        } else if (type == 32) {
            return occluded(sceneX + 128, y1, sceneZ + 128)
        } else if (type == 64) {
            return occluded(sceneX + 128, y1, sceneZ)
        } else if (type == 128) {
            return occluded(sceneX, y1, sceneZ)
        }

        // TS: console.warn('Warning unsupported wall type')
        return true
    }

    private fun spriteOccluded(level: Int, tileX: Int, tileZ: Int, y: Int): Boolean {
        if (groundOccluded(level, tileX, tileZ)) {
            val x = tileX shl 7
            val z = tileZ shl 7
            return (
                occluded(x + 1, groundh[level][tileX][tileZ] - y, z + 1) &&
                    occluded(x + 128 - 1, groundh[level][tileX + 1][tileZ] - y, z + 1) &&
                    occluded(x + 128 - 1, groundh[level][tileX + 1][tileZ + 1] - y, z + 128 - 1) &&
                    occluded(x + 1, groundh[level][tileX][tileZ + 1] - y, z + 128 - 1)
                )
        }
        return false
    }

    private fun spriteOccluded2(level: Int, minX: Int, maxX: Int, minZ: Int, maxZ: Int, y: Int): Boolean {
        var x: Int
        var z: Int
        if (minX != maxX || minZ != maxZ) {
            for (tx in minX..maxX) {
                for (tz in minZ..maxZ) {
                    if (occlusionCycle[level][tx][tz] == -cycleNo) {
                        return false
                    }
                }
            }

            z = (minX shl 7) + 1
            val z0 = (minZ shl 7) + 2
            val y0 = groundh[level][minX][minZ] - y
            if (!occluded(z, y0, z0)) return false

            val x1 = (maxX shl 7) - 1
            if (!occluded(x1, y0, z0)) return false

            val z1 = (maxZ shl 7) - 1
            if (!occluded(z, y0, z1)) {
                return false
            } else if (occluded(x1, y0, z1)) {
                return true
            } else {
                return false
            }
        } else if (groundOccluded(level, minX, minZ)) {
            x = minX shl 7
            z = minZ shl 7
            return (
                occluded(x + 1, groundh[level][minX][minZ] - y, z + 1) &&
                    occluded(x + 128 - 1, groundh[level][minX + 1][minZ] - y, z + 1) &&
                    occluded(x + 128 - 1, groundh[level][minX + 1][minZ + 1] - y, z + 128 - 1) &&
                    occluded(x + 1, groundh[level][minX][minZ + 1] - y, z + 128 - 1)
                )
        }
        return false
    }

    private fun occluded(x: Int, y: Int, z: Int): Boolean {
        for (i in 0 until numActiveOccluders) {
            val occluder = activeOccluders[i] ?: continue

            if (occluder.mode == 1) {
                val dx = occluder.minX - x
                if (dx > 0) {
                    val minZ = occluder.minZ + ((occluder.minDeltaZ * dx) shr 8)
                    val maxZ = occluder.maxZ + ((occluder.maxDeltaZ * dx) shr 8)
                    val minY = occluder.minY + ((occluder.minDeltaY * dx) shr 8)
                    val maxY = occluder.maxY + ((occluder.maxDeltaY * dx) shr 8)
                    if (z >= minZ && z <= maxZ && y >= minY && y <= maxY) return true
                }
            } else if (occluder.mode == 2) {
                val dx = x - occluder.minX
                if (dx > 0) {
                    val minZ = occluder.minZ + ((occluder.minDeltaZ * dx) shr 8)
                    val maxZ = occluder.maxZ + ((occluder.maxDeltaZ * dx) shr 8)
                    val minY = occluder.minY + ((occluder.minDeltaY * dx) shr 8)
                    val maxY = occluder.maxY + ((occluder.maxDeltaY * dx) shr 8)
                    if (z >= minZ && z <= maxZ && y >= minY && y <= maxY) return true
                }
            } else if (occluder.mode == 3) {
                val dz = occluder.minZ - z
                if (dz > 0) {
                    val minX = occluder.minX + ((occluder.minDeltaX * dz) shr 8)
                    val maxX = occluder.maxX + ((occluder.maxDeltaX * dz) shr 8)
                    val minY = occluder.minY + ((occluder.minDeltaY * dz) shr 8)
                    val maxY = occluder.maxY + ((occluder.maxDeltaY * dz) shr 8)
                    if (x >= minX && x <= maxX && y >= minY && y <= maxY) return true
                }
            } else if (occluder.mode == 4) {
                val dz = z - occluder.minZ
                if (dz > 0) {
                    val minX = occluder.minX + ((occluder.minDeltaX * dz) shr 8)
                    val maxX = occluder.maxX + ((occluder.maxDeltaX * dz) shr 8)
                    val minY = occluder.minY + ((occluder.minDeltaY * dz) shr 8)
                    val maxY = occluder.maxY + ((occluder.maxDeltaY * dz) shr 8)
                    if (x >= minX && x <= maxX && y >= minY && y <= maxY) return true
                }
            } else if (occluder.mode == 5) {
                val dy = y - occluder.minY
                if (dy > 0) {
                    val minX = occluder.minX + ((occluder.minDeltaX * dy) shr 8)
                    val maxX = occluder.maxX + ((occluder.maxDeltaX * dy) shr 8)
                    val minZ = occluder.minZ + ((occluder.minDeltaZ * dy) shr 8)
                    val maxZ = occluder.maxZ + ((occluder.maxDeltaZ * dy) shr 8)
                    if (x >= minX && x <= maxX && z >= minZ && z <= maxZ) return true
                }
            }
        }
        return false
    }

    private fun insideTriangle(x: Int, y: Int, y0: Int, y1: Int, y2: Int, x0: Int, x1: Int, x2: Int): Boolean {
        if (y < y0 && y < y1 && y < y2) {
            return false
        } else if (y > y0 && y > y1 && y > y2) {
            return false
        } else if (x < x0 && x < x1 && x < x2) {
            return false
        } else if (x > x0 && x > x1 && x > x2) {
            return false
        }

        val crossProduct_01 = (y - y0) * (x1 - x0) - (x - x0) * (y1 - y0)
        val crossProduct_20 = (y - y2) * (x0 - x2) - (x - x2) * (y0 - y2)
        val crossProduct_12 = (y - y1) * (x2 - x1) - (x - x1) * (y2 - y1)
        return crossProduct_01 * crossProduct_12 > 0 && crossProduct_12 * crossProduct_20 > 0
    }

    private fun getTable(hsl: Int, lightness: Int): Int {
        val invLightness = 127 - lightness
        var l = (invLightness * (hsl and 0x7f)) / 160
        if (l < 2) {
            l = 2
        } else if (l > 126) {
            l = 126
        }
        return (hsl and 0xff80.toInt()) + l
    }
}

// ---- TS World.ts module tables ---------------------------------------------
private val PRETAB = intArrayOf(19, 55, 38, 155, 255, 110, 137, 205, 76)
private val MIDTAB = intArrayOf(160, 192, 80, 96, 0, 144, 80, 48, 160)
private val POSTTAB = intArrayOf(76, 8, 137, 4, 0, 1, 38, 2, 19)

private val MIDDEP_16 = intArrayOf(0, 0, 2, 0, 0, 2, 1, 1, 0)
private val MIDDEP_32 = intArrayOf(2, 0, 0, 2, 0, 0, 0, 4, 4)
private val MIDDEP_64 = intArrayOf(0, 4, 4, 8, 0, 0, 8, 0, 0)
private val MIDDEP_128 = intArrayOf(1, 1, 0, 0, 0, 8, 0, 0, 8)

private val DECORXOF = intArrayOf(53, -53, -53, 53)
private val DECORZOF = intArrayOf(-53, -53, 53, 53)
private val DECORXOF2 = intArrayOf(-45, 45, 45, -45)
private val DECORZOF2 = intArrayOf(45, 45, -45, -45)

// texture averages (Pix8 unpack palette average, pinned from the reference;
// 41 = the shared fallback for textures without a recorded average)
private val TEXTURE_AVERAGE = intArrayOf(
    41,
    39248, // water
    41,
    4643, // planks
    41, 41, 41, 41, 41, 41, 41, 41, 41, 41, 41,
    43086, // marble
    41, 41, 41, 41, 41, 41, 41,
    8602, // mossybricks
    41,
    28992, // gungywater
    41, 41, 41, 41, 41,
    5056, // lava
    41, 41, 41, 41, 41, 41, 41, 41, 41, 41, 41, 41, 41, 41,
    3131, // pebblefloor
    41, 41, 41,
)
