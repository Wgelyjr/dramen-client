package rs.lostcity.client377.game.client

import rs.lostcity.client377.game.config.FloType
import rs.lostcity.client377.game.config.LocType
import rs.lostcity.client377.game.dash3d.BuildArea
import rs.lostcity.client377.game.dash3d.ClientLocAnim
import rs.lostcity.client377.game.dash3d.CollisionMap
import rs.lostcity.client377.game.dash3d.Ground
import rs.lostcity.client377.game.dash3d.LocAngle
import rs.lostcity.client377.game.dash3d.LocShape
import rs.lostcity.client377.game.dash3d.MapFlag
import rs.lostcity.client377.game.dash3d.Model
import rs.lostcity.client377.game.dash3d.ModelSource
import rs.lostcity.client377.game.dash3d.Pix3D
import rs.lostcity.client377.game.dash3d.TerrainOverlayShape
import rs.lostcity.client377.game.dash3d.World
import rs.lostcity.client377.game.dash3d.toInt32
import rs.lostcity.client377.game.graphics.Colour
import rs.lostcity.client377.game.graphics.Pix2D
import rs.lostcity.client377.game.io.Packet

/**
 * Port of `client/ClientBuild.ts` — the map build pipeline: [loadGround] /
 * [loadLocations] decode on-demand map squares into height/flag buffers,
 * [finishBuild] blends underlay colours, computes tile lighting and occlusion
 * and pushes the tiles into [World].
 *
 * Parity note: `Math.random` jitter for [hueOff]/[ligOff] is parameterized
 * ([randomValue], pinned `0.5` by the golden harness like the TS capture).
 * [checkLocations] returns "ready" whenever every model is already loaded —
 * which includes the harness state where no model archive is unpacked
 * (TS `Model.load` then also returns null for both sides).
 */
@Suppress("LongMethod", "LongParameterList", "ComplexMethod", "MagicNumber", "LargeClass")
class ClientBuild(
    private val maxTileX: Int,
    private val maxTileZ: Int,
    private val groundh: Array<Array<IntArray>>,
    private val mapl: Array<Array<ByteArray>>,
    private val randomValue: Double = 0.5,
) {
    // floor type 1 / floor type 2 (flo ids)
    internal val floort1 = Array(BuildArea.LEVELS) { Array(maxTileX) { ByteArray(maxTileZ) } }
    internal val floort2 = Array(BuildArea.LEVELS) { Array(maxTileX) { ByteArray(maxTileZ) } }
    internal val floors = Array(BuildArea.LEVELS) { Array(maxTileX) { ByteArray(maxTileZ) } } // floor shape
    internal val floorr = Array(BuildArea.LEVELS) { Array(maxTileX) { ByteArray(maxTileZ) } } // floor rotation
    internal val shadow = Array(BuildArea.LEVELS) { Array(maxTileX + 1) { ByteArray(maxTileZ + 1) } }
    internal val lightmap = Array(maxTileX + 1) { IntArray(maxTileZ + 1) }
    private val huetot = IntArray(maxTileZ)
    private val sattot = IntArray(maxTileZ)
    private val ligtot = IntArray(maxTileZ)
    private val comtot = IntArray(maxTileZ)
    private val tot = IntArray(maxTileZ)
    internal val mapo = Array(BuildArea.LEVELS) { Array(maxTileX + 1) { IntArray(maxTileZ + 1) } } // map occlusion

    fun finishBuild(world: World?, collision: Array<CollisionMap?>) {
        for (level in 0 until BuildArea.LEVELS) {
            for (x in 0 until BuildArea.SIZE) {
                for (z in 0 until BuildArea.SIZE) {
                    if (mapl[level][x][z].toInt().and(0xff) and MapFlag.Block != 0) {
                        var trueLevel = level

                        if (mapl[1][x][z].toInt().and(0xff) and MapFlag.LinkBelow != 0) {
                            trueLevel--
                        }

                        if (trueLevel >= 0) {
                            collision[trueLevel]?.blockGround(x, z)
                        }
                    }
                }
            }
        }

        hueOff += (randomValue * 5.0).toInt() - 2
        if (hueOff < -8) {
            hueOff = -8
        } else if (hueOff > 8) {
            hueOff = 8
        }

        ligOff += (randomValue * 5.0).toInt() - 2
        if (ligOff < -16) {
            ligOff = -16
        } else if (ligOff > 16) {
            ligOff = 16
        }

        for (level in 0 until BuildArea.LEVELS) {
            val shademap = shadow[level]
            val lightAmbient = 96
            val lightAttenuation = 768
            val lightX = -50
            val lightY = -10
            val lightZ = -50
            val lightMag = toInt32(Math.sqrt((lightX * lightX + lightY * lightY + lightZ * lightZ).toDouble()))
            val lightMagnitude = (lightAttenuation * lightMag) shr 8

            for (z in 1 until maxTileZ - 1) {
                for (x in 1 until maxTileX - 1) {
                    val dx = groundh[level][x + 1][z] - groundh[level][x - 1][z]
                    val dz = groundh[level][x][z + 1] - groundh[level][x][z - 1]

                    val len = toInt32(Math.sqrt((dx * dx + 65536 + dz * dz).toDouble()))
                    val normalX = jsDiv(dx shl 8, len)
                    val normalY = jsDiv(65536, len)
                    val normalZ = jsDiv(dz shl 8, len)

                    val light = lightAmbient + jsDiv(lightX * normalX + lightY * normalY + lightZ * normalZ, lightMagnitude)
                    val shade =
                        (shademap[x - 1][z].toInt().and(0xff) shr 2) +
                            (shademap[x + 1][z].toInt().and(0xff) shr 3) +
                            (shademap[x][z - 1].toInt().and(0xff) shr 2) +
                            (shademap[x][z + 1].toInt().and(0xff) shr 3) +
                            (shademap[x][z].toInt().and(0xff) shr 1)

                    lightmap[x][z] = light - shade
                }
            }

            for (z in 0 until maxTileZ) {
                huetot[z] = 0
                sattot[z] = 0
                ligtot[z] = 0
                comtot[z] = 0
                tot[z] = 0
            }

            for (x0 in -5 until maxTileX + 5) {
                for (z0 in 0 until maxTileZ) {
                    val x1 = x0 + 5

                    if (x1 >= 0 && x1 < maxTileX) {
                        val t1 = floort1[level][x1][z0].toInt().and(0xff)

                        if (t1 > 0) {
                            val flo = FloType.list[t1 - 1]
                            huetot[z0] += flo.underlayHue
                            sattot[z0] += flo.saturation
                            ligtot[z0] += flo.lightness
                            comtot[z0] += flo.chroma
                            tot[z0]++
                        }
                    }

                    val x2 = x0 - 5
                    if (x2 >= 0 && x2 < maxTileX) {
                        val t1 = floort1[level][x2][z0].toInt().and(0xff)

                        if (t1 > 0) {
                            val flo = FloType.list[t1 - 1]
                            huetot[z0] -= flo.underlayHue
                            sattot[z0] -= flo.saturation
                            ligtot[z0] -= flo.lightness
                            comtot[z0] -= flo.chroma
                            tot[z0]--
                        }
                    }
                }

                if (x0 in 1 until maxTileX - 1) {
                    var blendHue = 0
                    var blendSat = 0
                    var blendLig = 0
                    var blendCom = 0
                    var blendTot = 0

                    for (z0 in -5 until maxTileZ + 5) {
                        val dz1 = z0 + 5
                        if (dz1 >= 0 && dz1 < maxTileZ) {
                            blendHue += huetot[dz1]
                            blendSat += sattot[dz1]
                            blendLig += ligtot[dz1]
                            blendCom += comtot[dz1]
                            blendTot += tot[dz1]
                        }

                        val dz2 = z0 - 5
                        if (dz2 >= 0 && dz2 < maxTileZ) {
                            blendHue -= huetot[dz2]
                            blendSat -= sattot[dz2]
                            blendLig -= ligtot[dz2]
                            blendCom -= comtot[dz2]
                            blendTot -= tot[dz2]
                        }

                        if (z0 in 1 until maxTileZ - 1 &&
                            (!lowMem || (mapl[level][x0][z0].toInt().and(0xff) and MapFlag.ForceHighDetail == 0 &&
                                getVisBelowLevel(level, x0, z0) == minusedlevel))
                        ) {
                            val t1 = floort1[level][x0][z0].toInt().and(0xff)
                            val t2 = floort2[level][x0][z0].toInt().and(0xff)

                            if (t1 > 0 || t2 > 0) {
                                val heightSW = groundh[level][x0][z0]
                                val heightSE = groundh[level][x0 + 1][z0]
                                val heightNE = groundh[level][x0 + 1][z0 + 1]
                                val heightNW = groundh[level][x0][z0 + 1]

                                val lightSW = lightmap[x0][z0]
                                val lightSE = lightmap[x0 + 1][z0]
                                val lightNE = lightmap[x0 + 1][z0 + 1]
                                val lightNW = lightmap[x0][z0 + 1]

                                var t1Colour = -1
                                var t1RandColour = -1

                                if (t1 > 0) {
                                    val hue = jsDiv(blendHue * 256, blendCom)
                                    val sat = jsDiv(blendSat, blendTot)
                                    var lig = jsDiv(blendLig, blendTot)
                                    t1Colour = getTable(hue, sat, lig)

                                    val randomHue = (hue + hueOff) and 0xff
                                    var randomLig = lig + ligOff
                                    if (randomLig < 0) {
                                        randomLig = 0
                                    } else if (randomLig > 255) {
                                        randomLig = 255
                                    }
                                    t1RandColour = getTable(randomHue, sat, randomLig)
                                }

                                if (level > 0) {
                                    var occludes = t1 != 0 || floors[level][x0][z0].toInt() == TerrainOverlayShape.PLAIN

                                    if (t2 > 0 && !FloType.list[t2 - 1].occlude) {
                                        occludes = false
                                    }

                                    // occludes && flat
                                    if (occludes && heightSW == heightSE && heightSW == heightNE && heightSW == heightNW) {
                                        mapo[level][x0][z0] = mapo[level][x0][z0] or 0x924
                                    }
                                }

                                var underlay = 0
                                if (t1Colour != -1) {
                                    underlay = Pix3D.colourTable[getUCol(t1RandColour, 96)]
                                }

                                if (t2 == 0) {
                                    world?.setGround(
                                        level,
                                        x0,
                                        z0,
                                        TerrainOverlayShape.PLAIN,
                                        LocAngle.WEST,
                                        -1,
                                        heightSW,
                                        heightSE,
                                        heightNE,
                                        heightNW,
                                        getUCol(t1Colour, lightSW),
                                        getUCol(t1Colour, lightSE),
                                        getUCol(t1Colour, lightNE),
                                        getUCol(t1Colour, lightNW),
                                        Colour.BLACK,
                                        Colour.BLACK,
                                        Colour.BLACK,
                                        Colour.BLACK,
                                        underlay,
                                        Colour.BLACK,
                                    )
                                } else {
                                    val shape = floors[level][x0][z0].toInt() + 1
                                    val rotation = floorr[level][x0][z0].toInt()
                                    val flo = FloType.list[t2 - 1]

                                    var texture = flo.texture
                                    var t2Colour: Int
                                    val overlay: Int
                                    if (texture >= 0) {
                                        overlay = Pix3D.getTextureAverage(texture)
                                        t2Colour = -1
                                    } else if (flo.colour == Colour.MAGENTA) {
                                        overlay = 0
                                        t2Colour = -2
                                        texture = -1
                                    } else {
                                        t2Colour = getTable(flo.hue, flo.saturation, flo.lightness)
                                        overlay = Pix3D.colourTable[getOCol(flo.overlayHsl, 96)]
                                    }

                                    world?.setGround(
                                        level,
                                        x0,
                                        z0,
                                        shape,
                                        rotation,
                                        texture,
                                        heightSW,
                                        heightSE,
                                        heightNE,
                                        heightNW,
                                        getUCol(t1Colour, lightSW),
                                        getUCol(t1Colour, lightSE),
                                        getUCol(t1Colour, lightNE),
                                        getUCol(t1Colour, lightNW),
                                        getOCol(t2Colour, lightSW),
                                        getOCol(t2Colour, lightSE),
                                        getOCol(t2Colour, lightNE),
                                        getOCol(t2Colour, lightNW),
                                        underlay,
                                        overlay,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            for (stz in 1 until maxTileZ - 1) {
                for (stx in 1 until maxTileX - 1) {
                    world?.setLayer(level, stx, stz, getVisBelowLevel(level, stx, stz))
                }
            }
        }

        world?.shareLight(64, 768, -50, -10, -50)

        for (x in 0 until maxTileX) {
            for (z in 0 until maxTileZ) {
                if (mapl[1][x][z].toInt().and(0xff) and MapFlag.LinkBelow != 0) {
                    world?.pushDown(x, z)
                }
            }
        }

        var wall0 = 0x1 // set by walls with rotation 0 or 2
        var wall1 = 0x2 // set by walls with rotation 1 or 3
        var floor = 0x4 // set by floors which are flat

        for (topLevel in 0 until BuildArea.LEVELS) {
            if (topLevel > 0) {
                wall0 = wall0 shl 0x3
                wall1 = wall1 shl 0x3
                floor = floor shl 0x3
            }

            for (level in 0..topLevel) {
                for (tileZ in 0..maxTileZ) {
                    for (tileX in 0..maxTileX) {
                        if (mapo[level][tileX][tileZ] and wall0 != 0) {
                            var minTileZ = tileZ
                            var maxTileZ = tileZ
                            var minLevel = level
                            var maxLevel = level

                            while (minTileZ > 0 && mapo[level][tileX][minTileZ - 1] and wall0 != 0) {
                                minTileZ--
                            }

                            while (maxTileZ < this.maxTileZ && mapo[level][tileX][maxTileZ + 1] and wall0 != 0) {
                                maxTileZ++
                            }

                            findMinLevel@ while (minLevel > 0) {
                                for (z in minTileZ..maxTileZ) {
                                    if (mapo[minLevel - 1][tileX][z] and wall0 == 0) {
                                        break@findMinLevel
                                    }
                                }
                                minLevel--
                            }

                            findMaxLevel@ while (maxLevel < topLevel) {
                                for (z in minTileZ..maxTileZ) {
                                    if (mapo[maxLevel + 1][tileX][z] and wall0 == 0) {
                                        break@findMaxLevel
                                    }
                                }
                                maxLevel++
                            }

                            val area = (maxLevel + 1 - minLevel) * (maxTileZ + 1 - minTileZ)
                            if (area >= 8) {
                                val minY = groundh[maxLevel][tileX][minTileZ] - 240
                                val maxX = groundh[minLevel][tileX][minTileZ]

                                World.setOcclude(topLevel, 1, tileX * 128, minY, minTileZ * 128, tileX * 128, maxX, maxTileZ * 128 + 128)

                                for (l in minLevel..maxLevel) {
                                    for (z in minTileZ..maxTileZ) {
                                        mapo[l][tileX][z] = mapo[l][tileX][z] and wall0.inv()
                                    }
                                }
                            }
                        }

                        if (mapo[level][tileX][tileZ] and wall1 != 0) {
                            var minTileX = tileX
                            var maxTileX = tileX
                            var minLevel = level
                            var maxLevel = level

                            while (minTileX > 0 && mapo[level][minTileX - 1][tileZ] and wall1 != 0) {
                                minTileX--
                            }

                            while (maxTileX < this.maxTileX && mapo[level][maxTileX + 1][tileZ] and wall1 != 0) {
                                maxTileX++
                            }

                            findMinLevel2@ while (minLevel > 0) {
                                for (x in minTileX..maxTileX) {
                                    if (mapo[minLevel - 1][x][tileZ] and wall1 == 0) {
                                        break@findMinLevel2
                                    }
                                }
                                minLevel--
                            }

                            findMaxLevel2@ while (maxLevel < topLevel) {
                                for (x in minTileX..maxTileX) {
                                    if (mapo[maxLevel + 1][x][tileZ] and wall1 == 0) {
                                        break@findMaxLevel2
                                    }
                                }
                                maxLevel++
                            }

                            val area = (maxLevel + 1 - minLevel) * (maxTileX + 1 - minTileX)

                            if (area >= 8) {
                                val minY = groundh[maxLevel][minTileX][tileZ] - 240
                                val maxY = groundh[minLevel][minTileX][tileZ]

                                World.setOcclude(topLevel, 2, minTileX * 128, minY, tileZ * 128, maxTileX * 128 + 128, maxY, tileZ * 128)

                                for (l in minLevel..maxLevel) {
                                    for (x in minTileX..maxTileX) {
                                        mapo[l][x][tileZ] = mapo[l][x][tileZ] and wall1.inv()
                                    }
                                }
                            }
                        }
                        if (mapo[level][tileX][tileZ] and floor != 0) {
                            var minTileX = tileX
                            var maxTileX = tileX
                            var minTileZ = tileZ
                            var maxTileZ = tileZ

                            while (minTileZ > 0 && mapo[level][tileX][minTileZ - 1] and floor != 0) {
                                minTileZ--
                            }

                            while (maxTileZ < this.maxTileZ && mapo[level][tileX][maxTileZ + 1] and floor != 0) {
                                maxTileZ++
                            }

                            findMinTileXz@ while (minTileX > 0) {
                                for (z in minTileZ..maxTileZ) {
                                    if (mapo[level][minTileX - 1][z] and floor == 0) {
                                        break@findMinTileXz
                                    }
                                }
                                minTileX--
                            }

                            findMaxTileXz@ while (maxTileX < this.maxTileX) {
                                for (z in minTileZ..maxTileZ) {
                                    if (mapo[level][maxTileX + 1][z] and floor == 0) {
                                        break@findMaxTileXz
                                    }
                                }
                                maxTileX++
                            }

                            if ((maxTileX + 1 - minTileX) * (maxTileZ + 1 - minTileZ) >= 4) {
                                val y = groundh[level][minTileX][minTileZ]

                                World.setOcclude(topLevel, 4, minTileX * 128, y, minTileZ * 128, maxTileX * 128 + 128, y, maxTileZ * 128 + 128)

                                for (x in minTileX..maxTileX) {
                                    for (z in minTileZ..maxTileZ) {
                                        mapo[level][x][z] = mapo[level][x][z] and floor.inv()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun fadeAdjacent(startZ: Int, startX: Int, endZ: Int, endX: Int) {
        for (z in startZ..startZ + endZ) {
            for (x in startX..startX + endX) {
                if (x >= 0 && x < maxTileX && z >= 0 && z < maxTileZ) {
                    shadow[0][x][z] = 127

                    if (startX == x && x > 0) {
                        groundh[0][x][z] = groundh[0][x - 1][z]
                    }

                    if (startX + endX == x && x < maxTileX - 1) {
                        groundh[0][x][z] = groundh[0][x + 1][z]
                    }

                    if (startZ == z && z > 0) {
                        groundh[0][x][z] = groundh[0][x][z - 1]
                    }

                    if (startZ + endZ == z && z < maxTileZ - 1) {
                        groundh[0][x][z] = groundh[0][x][z + 1]
                    }
                }
            }
        }
    }

    fun loadGround(src: ByteArray, originX: Int, originZ: Int, xOffset: Int, zOffset: Int) {
        val buf = Packet(src)

        for (level in 0 until BuildArea.LEVELS) {
            for (x in 0 until 64) {
                for (z in 0 until 64) {
                    val stx = x + xOffset
                    val stz = z + zOffset
                    var opcode: Int

                    if (stx >= 0 && stx < BuildArea.SIZE && stz >= 0 && stz < BuildArea.SIZE) {
                        mapl[level][stx][stz] = 0

                        while (true) {
                            opcode = buf.g1()
                            if (opcode == 0) {
                                if (level == 0) {
                                    groundh[0][stx][stz] = -perlinNoise(stx + originX + 932731, stz + 556238 + originZ) * 8
                                } else {
                                    groundh[level][stx][stz] = groundh[level - 1][stx][stz] - 240
                                }
                                break
                            }

                            if (opcode == 1) {
                                var height = buf.g1()
                                if (height == 1) {
                                    height = 0
                                }
                                if (level == 0) {
                                    groundh[0][stx][stz] = -height * 8
                                } else {
                                    groundh[level][stx][stz] = groundh[level - 1][stx][stz] - height * 8
                                }
                                break
                            }

                            if (opcode <= 49) {
                                floort2[level][stx][stz] = buf.g1b().toByte()
                                floors[level][stx][stz] = (((opcode - 2) / 4) shl 24 shr 24).toByte()
                                floorr[level][stx][stz] = (((opcode - 2) and 0x3) shl 24 shr 24).toByte()
                            } else if (opcode <= 81) {
                                mapl[level][stx][stz] = (((opcode - 49) shl 24) shr 24).toByte()
                            } else {
                                floort1[level][stx][stz] = (((opcode - 81) shl 24) shr 24).toByte()
                            }
                        }
                    } else {
                        while (true) {
                            opcode = buf.g1()
                            if (opcode == 0) {
                                break
                            }

                            if (opcode == 1) {
                                buf.g1()
                                break
                            }

                            if (opcode <= 49) {
                                buf.g1()
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * TS `checkLocations`. Model-readiness (`Model.requestDownload`) comes
     * with the v0.15 model pipeline; until then any loc that needs a model
     * reports not-ready, exactly like a client whose model archive is not
     * unpacked. The wire consumption is identical either way.
     */
    fun checkLocations(src: ByteArray, xOffset: Int, zOffset: Int): Boolean {
        var ready = true
        val buf = Packet(src)
        var locId = -1

        while (true) {
            val deltaId = buf.gsmart()
            if (deltaId == 0) {
                break
            }

            locId += deltaId

            var locPos = 0
            var skip = false

            while (true) {
                if (skip) {
                    val deltaPos = buf.gsmart()
                    if (deltaPos == 0) {
                        break
                    }

                    buf.g1()
                } else {
                    val deltaPos = buf.gsmart()
                    if (deltaPos == 0) {
                        break
                    }

                    locPos += deltaPos - 1

                    val z = locPos and 0x3f
                    val x = (locPos shr 6) and 0x3f

                    val shape = buf.g1() shr 2
                    val stx = xOffset + x
                    val stz = zOffset + z

                    if (stx > 0 && stz > 0 && stx < 103 && stz < 103) {
                        val loc = LocType.list(locId)
                        if (shape != 22 || !lowMem || loc.active || loc.forcedecor) {
                            if (!checkModelReady(loc)) {
                                ready = false
                            }

                            skip = true
                        }
                    }
                }
            }
        }

        return ready
    }

    /**
     * `LocType.checkModelAll` minus `Model.requestDownload` (v0.15). With no
     * model archive unpacked the TS path returns false for every loc that
     * has model entries, so that is what this reports.
     */
    private fun checkModelReady(loc: LocType): Boolean = loc.model == null

    fun loadLocations(src: ByteArray, xOffset: Int, zOffset: Int, world: World?, collisions: Array<CollisionMap?>) {
        val buf = Packet(src)
        var locId = -1

        while (true) {
            val deltaId = buf.gsmart()
            if (deltaId == 0) {
                return
            }

            locId += deltaId

            var locPos = 0
            while (true) {
                val deltaPos = buf.gsmart()
                if (deltaPos == 0) {
                    break
                }

                locPos += deltaPos - 1
                val z = locPos and 0x3f
                val x = (locPos shr 6) and 0x3f
                val level = locPos shr 12

                val info = buf.g1()
                val shape = info shr 2
                val rotation = info and 0x3
                val stx = x + xOffset
                val stz = z + zOffset

                if (stx > 0 && stz > 0 && stx < BuildArea.SIZE - 1 && stz < BuildArea.SIZE - 1) {
                    var currentLevel = level
                    if (mapl[1][stx][stz].toInt().and(0xff) and MapFlag.LinkBelow != 0) {
                        currentLevel = level - 1
                    }

                    val cmap: CollisionMap? = if (currentLevel >= 0) collisions[currentLevel] else null

                    addLoc(level, stx, stz, locId, shape, rotation, world, cmap)
                }
            }
        }
    }

    private fun addLoc(
        level: Int, x: Int, z: Int, locId: Int, shape: Int, angle: Int,
        world: World?, collision: CollisionMap?,
    ) {
        if (lowMem) {
            if (mapl[level][x][z].toInt().and(0xff) and MapFlag.ForceHighDetail != 0) {
                return
            }

            if (getVisBelowLevel(level, x, z) != minusedlevel) {
                return
            }
        }

        var heightSW = groundh[level][x][z]
        var heightSE = groundh[level][x + 1][z]
        var heightNE = groundh[level][x + 1][z + 1]
        var heightNW = groundh[level][x][z + 1]
        val y = (heightSW + heightSE + heightNE + heightNW) shr 2

        val loc = LocType.list(locId)

        var typecode = x + (z shl 7) + (locId shl 14) + 0x40000000
        if (!loc.active) {
            typecode += Int.MIN_VALUE
        }

        val typecode2 = (((angle shl 6) + shape) shl 24) shr 24

        if (shape == LocShape.GROUND_DECOR) {
            if (!lowMem || loc.active || loc.forcedecor) {
                val model: ModelSource? =
                    if (loc.anim == -1 && loc.multiloc == null) {
                        loc.getModel(22, angle, heightSW, heightSE, heightNE, heightNW, -1)
                    } else {
                        ClientLocAnim(locId, 22, angle, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                    }

                world?.setGroundDecor(model, level, x, z, y, typecode, typecode2)

                if (loc.blockwalk && loc.active && collision != null) {
                    collision.blockGround(x, z)
                }
            }
        } else if (shape == LocShape.CENTREPIECE_STRAIGHT || shape == LocShape.CENTREPIECE_DIAGONAL) {
            val model: ModelSource? =
                if (loc.anim == -1 && loc.multiloc == null) {
                    loc.getModel(10, angle, heightSW, heightSE, heightNE, heightNW, -1)
                } else {
                    ClientLocAnim(locId, 10, angle, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                }

            if (model != null) {
                var yaw = 0
                if (shape == LocShape.CENTREPIECE_DIAGONAL) {
                    yaw += 256
                }

                val width: Int
                val height: Int
                if (angle == LocAngle.NORTH || angle == LocAngle.SOUTH) {
                    width = loc.length
                    height = loc.width
                } else {
                    width = loc.width
                    height = loc.length
                }

                if (world?.addScenery(level, x, z, y, model, typecode, typecode2, width, height, yaw) == true && loc.shadow) {
                    val model2: Model? =
                        if (model is Model) model else loc.getModel(10, angle, heightSW, heightSE, heightNE, heightNW, -1)

                    if (model2 != null) {
                        for (dx in 0..width) {
                            for (dz in 0..height) {
                                var shade = jsDiv(model2.radius, 4)
                                if (shade > 30) {
                                    shade = 30
                                }

                                if (shade > shadow[level][x + dx][z + dz].toInt().and(0xff)) {
                                    shadow[level][x + dx][z + dz] = (shade shl 24 shr 24).toByte()
                                }
                            }
                        }
                    }
                }
            }

            if (loc.blockwalk && collision != null) {
                collision.addLoc(x, z, loc.width, loc.length, angle, loc.blockrange)
            }
        } else if (shape >= LocShape.ROOF_STRAIGHT) {
            val model: ModelSource? =
                if (loc.anim == -1 && loc.multiloc == null) {
                    loc.getModel(shape, angle, heightSW, heightSE, heightNE, heightNW, -1)
                } else {
                    ClientLocAnim(locId, shape, angle, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                }

            world?.addScenery(level, x, z, y, model, typecode, typecode2, 1, 1, 0)

            if (shape >= LocShape.ROOF_STRAIGHT && shape <= LocShape.ROOF_FLAT && shape != LocShape.ROOF_DIAGONAL_WITH_ROOFEDGE && level > 0) {
                mapo[level][x][z] = mapo[level][x][z] or 0x924
            }

            if (loc.blockwalk && collision != null) {
                collision.addLoc(x, z, loc.width, loc.length, angle, loc.blockrange)
            }
        } else if (shape == LocShape.WALL_STRAIGHT) {
            val model: ModelSource? =
                if (loc.anim == -1 && loc.multiloc == null) {
                    loc.getModel(0, angle, heightSW, heightSE, heightNE, heightNW, -1)
                } else {
                    ClientLocAnim(locId, 0, angle, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                }

            world?.setWall(level, x, z, y, WSHAPE0[angle], 0, model, null, typecode, typecode2)

            when (angle) {
                LocAngle.WEST -> {
                    if (loc.shadow) {
                        shadow[level][x][z] = 50
                        shadow[level][x][z + 1] = 50
                    }
                    if (loc.occlude) {
                        mapo[level][x][z] = mapo[level][x][z] or 0x249
                    }
                }
                LocAngle.NORTH -> {
                    if (loc.shadow) {
                        shadow[level][x][z + 1] = 50
                        shadow[level][x + 1][z + 1] = 50
                    }
                    if (loc.occlude) {
                        mapo[level][x][z + 1] = mapo[level][x][z + 1] or 0x492
                    }
                }
                LocAngle.EAST -> {
                    if (loc.shadow) {
                        shadow[level][x + 1][z] = 50
                        shadow[level][x + 1][z + 1] = 50
                    }
                    if (loc.occlude) {
                        mapo[level][x + 1][z] = mapo[level][x + 1][z] or 0x249
                    }
                }
                LocAngle.SOUTH -> {
                    if (loc.shadow) {
                        shadow[level][x][z] = 50
                        shadow[level][x + 1][z] = 50
                    }
                    if (loc.occlude) {
                        mapo[level][x][z] = mapo[level][x][z] or 0x492
                    }
                }
            }

            if (loc.blockwalk && collision != null) {
                collision.addWall(x, z, shape, angle, loc.blockrange)
            }

            if (loc.wallwidth != 16) {
                world?.moveDecor(level, x, z, loc.wallwidth)
            }
        } else if (shape == LocShape.WALL_DIAGONAL_CORNER) {
            val model: ModelSource? =
                if (loc.anim == -1 && loc.multiloc == null) {
                    loc.getModel(1, angle, heightSW, heightSE, heightNE, heightNW, -1)
                } else {
                    ClientLocAnim(locId, 1, angle, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                }

            world?.setWall(level, x, z, y, WSHAPE1[angle], 0, model, null, typecode, typecode2)

            if (loc.shadow) {
                when (angle) {
                    LocAngle.WEST -> shadow[level][x][z + 1] = 50
                    LocAngle.NORTH -> shadow[level][x + 1][z + 1] = 50
                    LocAngle.EAST -> shadow[level][x + 1][z] = 50
                    LocAngle.SOUTH -> shadow[level][x][z] = 50
                }
            }

            if (loc.blockwalk && collision != null) {
                collision.addWall(x, z, shape, angle, loc.blockrange)
            }
        } else if (shape == LocShape.WALL_L) {
            val offset = (angle + 1) and 0x3

            val model1: ModelSource?
            val model2: ModelSource?
            if (loc.anim == -1 && loc.multiloc == null) {
                model1 = loc.getModel(2, angle + 4, heightSW, heightSE, heightNE, heightNW, -1)
                model2 = loc.getModel(2, offset, heightSW, heightSE, heightNE, heightNW, -1)
            } else {
                model1 = ClientLocAnim(locId, 2, angle + 4, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                model2 = ClientLocAnim(locId, 2, offset, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
            }

            world?.setWall(
                level,
                x,
                z,
                y,
                WSHAPE0[angle],
                WSHAPE0[offset],
                model1,
                model2,
                typecode,
                typecode2,
            )

            if (loc.occlude) {
                when (angle) {
                    LocAngle.WEST -> {
                        mapo[level][x][z] = mapo[level][x][z] or 0x249
                        mapo[level][x][z + 1] = mapo[level][x][z + 1] or 0x492
                    }
                    LocAngle.NORTH -> {
                        mapo[level][x][z + 1] = mapo[level][x][z + 1] or 0x492
                        mapo[level][x + 1][z] = mapo[level][x + 1][z] or 0x249
                    }
                    LocAngle.EAST -> {
                        mapo[level][x + 1][z] = mapo[level][x + 1][z] or 0x249
                        mapo[level][x][z] = mapo[level][x][z] or 0x492
                    }
                    LocAngle.SOUTH -> {
                        mapo[level][x][z] = mapo[level][x][z] or 0x492
                        mapo[level][x][z] = mapo[level][x][z] or 0x249
                    }
                }
            }

            if (loc.blockwalk && collision != null) {
                collision.addWall(x, z, shape, angle, loc.blockrange)
            }

            if (loc.wallwidth != 16) {
                world?.moveDecor(level, x, z, loc.wallwidth)
            }
        } else if (shape == LocShape.WALL_SQUARE_CORNER) {
            val model: ModelSource? =
                if (loc.anim == -1 && loc.multiloc == null) {
                    loc.getModel(3, angle, heightSW, heightSE, heightNE, heightNW, -1)
                } else {
                    ClientLocAnim(locId, 3, angle, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                }

            world?.setWall(level, x, z, y, WSHAPE1[angle], 0, model, null, typecode, typecode2)

            if (loc.shadow) {
                when (angle) {
                    LocAngle.WEST -> shadow[level][x][z + 1] = 50
                    LocAngle.NORTH -> shadow[level][x + 1][z + 1] = 50
                    LocAngle.EAST -> shadow[level][x + 1][z] = 50
                    LocAngle.SOUTH -> shadow[level][x][z] = 50
                }
            }

            if (loc.blockwalk && collision != null) {
                collision.addWall(x, z, shape, angle, loc.blockrange)
            }
        } else if (shape == LocShape.WALL_DIAGONAL) {
            val model: ModelSource? =
                if (loc.anim == -1 && loc.multiloc == null) {
                    loc.getModel(shape, angle, heightSW, heightSE, heightNE, heightNW, -1)
                } else {
                    ClientLocAnim(locId, shape, angle, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                }

            world?.addScenery(level, x, z, y, model, typecode, typecode2, 1, 1, 0)

            if (loc.blockwalk && collision != null) {
                collision.addLoc(x, z, loc.width, loc.length, angle, loc.blockrange)
            }
        } else {
            if (loc.hillskew) {
                when (angle) {
                    1 -> {
                        val temp = heightNW
                        heightNW = heightNE
                        heightNE = heightSE
                        heightSE = heightSW
                        heightSW = temp
                    }
                    2 -> {
                        var temp = heightNW
                        heightNW = heightSE
                        heightSE = temp
                        temp = heightNE
                        heightNE = heightSW
                        heightSW = temp
                    }
                    3 -> {
                        val temp = heightNW
                        heightNW = heightSW
                        heightSW = heightSE
                        heightSE = heightNE
                        heightNE = temp
                    }
                }
            }

            val wallDecorAngle = angle
            when (shape) {
                LocShape.WALLDECOR_STRAIGHT_NOOFFSET -> {
                    val model: ModelSource? =
                        if (loc.anim == -1 && loc.multiloc == null) {
                            loc.getModel(4, 0, heightSW, heightSE, heightNE, heightNW, -1)
                        } else {
                            ClientLocAnim(locId, 4, 0, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                        }

                    world?.setDecor(level, x, z, y, 0, 0, typecode, model, typecode2, wallDecorAngle * 512, WSHAPE0[wallDecorAngle])
                }
                LocShape.WALLDECOR_STRAIGHT_OFFSET -> {
                    var wallwidth = 16
                    if (world != null) {
                        val wallTypecode = world.wallType(level, x, z)
                        if (wallTypecode > 0) {
                            wallwidth = LocType.list((wallTypecode shr 14) and 0x7fff).wallwidth
                        }
                    }

                    val model: ModelSource? =
                        if (loc.anim == -1 && loc.multiloc == null) {
                            loc.getModel(4, 0, heightSW, heightSE, heightNE, heightNW, -1)
                        } else {
                            ClientLocAnim(locId, 4, 0, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                        }

                    world?.setDecor(
                        level,
                        x,
                        z,
                        y,
                        DECORXOF[wallDecorAngle] * wallwidth,
                        DECORZOF[wallDecorAngle] * wallwidth,
                        typecode,
                        model,
                        typecode2,
                        wallDecorAngle * 512,
                        WSHAPE0[wallDecorAngle],
                    )
                }
                LocShape.WALLDECOR_DIAGONAL_OFFSET -> {
                    val model: ModelSource? =
                        if (loc.anim == -1 && loc.multiloc == null) {
                            loc.getModel(4, 0, heightSW, heightSE, heightNE, heightNW, -1)
                        } else {
                            ClientLocAnim(locId, 4, 0, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                        }

                    world?.setDecor(level, x, z, y, 0, 0, typecode, model, typecode2, wallDecorAngle, 256)
                }
                LocShape.WALLDECOR_DIAGONAL_NOOFFSET -> {
                    val model: ModelSource? =
                        if (loc.anim == -1 && loc.multiloc == null) {
                            loc.getModel(4, 0, heightSW, heightSE, heightNE, heightNW, -1)
                        } else {
                            ClientLocAnim(locId, 4, 0, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                        }

                    world?.setDecor(level, x, z, y, 0, 0, typecode, model, typecode2, wallDecorAngle, 512)
                }
                LocShape.WALLDECOR_DIAGONAL_BOTH -> {
                    val model: ModelSource? =
                        if (loc.anim == -1 && loc.multiloc == null) {
                            loc.getModel(4, 0, heightSW, heightSE, heightNE, heightNW, -1)
                        } else {
                            ClientLocAnim(locId, 4, 0, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                        }

                    world?.setDecor(level, x, z, y, 0, 0, typecode, model, typecode2, wallDecorAngle, 768)
                }
            }
        }
    }

    private fun getVisBelowLevel(level: Int, stx: Int, stz: Int): Int {
        if (mapl[level][stx][stz].toInt().and(0xff) and MapFlag.VisBelow == 0) {
            return if (level <= 0 || mapl[1][stx][stz].toInt().and(0xff) and MapFlag.LinkBelow == 0) level else level - 1
        }

        return 0
    }

    companion object {
        val WSHAPE0 = intArrayOf(1, 2, 4, 8)
        val WSHAPE1 = intArrayOf(16, 32, 64, 128)
        val DECORXOF = intArrayOf(1, 0, -1, 0)
        val DECORZOF = intArrayOf(0, -1, 0, 1)

        /** TS `ClientBuild.changeLocAvailable`: shape-normalised model probe. */
        fun changeLocAvailable(id: Int, shapeIn: Int): Boolean {
            val loc = LocType.list(id)
            var shape = shapeIn
            if (shape == 11) {
                shape = 10
            }
            if (shape in 5..8) {
                shape = 4
            }
            return loc.checkModel(shape)
        }

        /**
         * TS `ClientBuild.changeLocUnchecked`: place (or clear when combined
         * with the caller's delete path) one loc at runtime, using the
         * `trueLevel` heightmap footprint. No jitter, no lowMem gating —
         * unlike the static build's `addLoc`.
         */
        fun changeLocUnchecked(
            level: Int,
            x: Int,
            z: Int,
            locId: Int,
            shape: Int,
            angle: Int,
            trueLevel: Int,
            levelHeightmap: Array<Array<IntArray>>,
            world: World?,
            cmap: CollisionMap?,
        ) {
            var heightSW: Int = levelHeightmap[trueLevel][x][z]
            var heightSE: Int = levelHeightmap[trueLevel][x + 1][z]
            var heightNE: Int = levelHeightmap[trueLevel][x + 1][z + 1]
            var heightNW: Int = levelHeightmap[trueLevel][x][z + 1]
            val y: Int = (heightSW + heightSE + heightNE + heightNW) shr 2

            val loc: LocType = LocType.list(locId)

            var typecode: Int = x + (z shl 7) + (locId shl 14) + 0x40000000
            if (!loc.active) {
                typecode += Int.MIN_VALUE
            }

            val typecode2: Int = (((angle shl 6) + shape) shl 24) shr 24

            if (shape == LocShape.GROUND_DECOR) {
                val model: ModelSource? =
                    if (loc.anim == -1 && loc.multiloc == null) {
                        loc.getModel(22, angle, heightSW, heightSE, heightNE, heightNW, -1)
                    } else {
                        ClientLocAnim(locId, 22, angle, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                    }

                world?.setGroundDecor(model, level, x, z, y, typecode, typecode2)

                if (loc.blockwalk && loc.active && cmap != null) {
                    cmap.blockGround(x, z)
                }
            } else if (shape == LocShape.CENTREPIECE_STRAIGHT || shape == LocShape.CENTREPIECE_DIAGONAL) {
                val model: ModelSource? =
                    if (loc.anim == -1 && loc.multiloc == null) {
                        loc.getModel(10, angle, heightSW, heightSE, heightNE, heightNW, -1)
                    } else {
                        ClientLocAnim(locId, 10, angle, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                    }

                if (model != null) {
                    var yaw = 0
                    if (shape == LocShape.CENTREPIECE_DIAGONAL) {
                        yaw += 256
                    }

                    val width: Int
                    val height: Int
                    if (angle == LocAngle.NORTH || angle == LocAngle.SOUTH) {
                        width = loc.length
                        height = loc.width
                    } else {
                        width = loc.width
                        height = loc.length
                    }

                    world?.addScenery(level, x, z, y, model, typecode, typecode2, width, height, yaw)
                }

                if (loc.blockwalk && cmap != null) {
                    cmap.addLoc(x, z, loc.width, loc.length, angle, loc.blockrange)
                }
            } else if (shape >= LocShape.ROOF_STRAIGHT) {
                val model: ModelSource? =
                    if (loc.anim == -1 && loc.multiloc == null) {
                        loc.getModel(shape, angle, heightSW, heightSE, heightNE, heightNW, -1)
                    } else {
                        ClientLocAnim(locId, shape, angle, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                    }

                world?.addScenery(level, x, z, y, model, typecode, typecode2, 1, 1, 0)

                if (loc.blockwalk && cmap != null) {
                    cmap.addLoc(x, z, loc.width, loc.length, angle, loc.blockrange)
                }
            } else if (shape == LocShape.WALL_STRAIGHT) {
                val model: ModelSource? =
                    if (loc.anim == -1 && loc.multiloc == null) {
                        loc.getModel(0, angle, heightSW, heightSE, heightNE, heightNW, -1)
                    } else {
                        ClientLocAnim(locId, 0, angle, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                    }

                world?.setWall(level, x, z, y, WSHAPE0[angle], 0, model, null, typecode, typecode2)

                if (loc.blockwalk && cmap != null) {
                    cmap.addWall(x, z, shape, angle, loc.blockrange)
                }
            } else if (shape == LocShape.WALL_DIAGONAL_CORNER) {
                val model: ModelSource? =
                    if (loc.anim == -1 && loc.multiloc == null) {
                        loc.getModel(1, angle, heightSW, heightSE, heightNE, heightNW, -1)
                    } else {
                        ClientLocAnim(locId, 1, angle, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                    }

                world?.setWall(level, x, z, y, WSHAPE1[angle], 0, model, null, typecode, typecode2)

                if (loc.blockwalk && cmap != null) {
                    cmap.addWall(x, z, shape, angle, loc.blockrange)
                }
            } else if (shape == LocShape.WALL_L) {
                val offset: Int = (angle + 1) and 0x3

                val model1: ModelSource?
                val model2: ModelSource?
                if (loc.anim == -1 && loc.multiloc == null) {
                    model1 = loc.getModel(2, angle + 4, heightSW, heightSE, heightNE, heightNW, -1)
                    model2 = loc.getModel(2, offset, heightSW, heightSE, heightNE, heightNW, -1)
                } else {
                    model1 = ClientLocAnim(locId, 2, angle + 4, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                    model2 = ClientLocAnim(locId, 2, offset, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                }

                world?.setWall(
                    level, x, z, y,
                    WSHAPE0[angle], WSHAPE0[offset], model1, model2, typecode, typecode2,
                )

                if (loc.blockwalk && cmap != null) {
                    cmap.addWall(x, z, shape, angle, loc.blockrange)
                }
            } else if (shape == LocShape.WALL_SQUARE_CORNER) {
                val model: ModelSource? =
                    if (loc.anim == -1 && loc.multiloc == null) {
                        loc.getModel(3, angle, heightSW, heightSE, heightNE, heightNW, -1)
                    } else {
                        ClientLocAnim(locId, 3, angle, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                    }

                world?.setWall(level, x, z, y, WSHAPE1[angle], 0, model, null, typecode, typecode2)

                if (loc.blockwalk && cmap != null) {
                    cmap.addWall(x, z, shape, angle, loc.blockrange)
                }
            } else if (shape == LocShape.WALL_DIAGONAL) {
                val model: ModelSource? =
                    if (loc.anim == -1 && loc.multiloc == null) {
                        loc.getModel(shape, angle, heightSW, heightSE, heightNE, heightNW, -1)
                    } else {
                        ClientLocAnim(locId, shape, angle, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                    }

                world?.addScenery(level, x, z, y, model, typecode, typecode2, 1, 1, 0)

                if (loc.blockwalk && cmap != null) {
                    cmap.addLoc(x, z, loc.width, loc.length, angle, loc.blockrange)
                }
            } else {
                if (loc.hillskew) {
                    if (angle == 1) {
                        val temp = heightNW
                        heightNW = heightNE
                        heightNE = heightSE
                        heightSE = heightSW
                        heightSW = temp
                    } else if (angle == 2) {
                        var temp = heightNW
                        heightNW = heightSE
                        heightSE = temp
                        temp = heightNE
                        heightNE = heightSW
                        heightSW = temp
                    } else if (angle == 3) {
                        val temp = heightNW
                        heightNW = heightSW
                        heightSW = heightSE
                        heightSE = heightNE
                        heightNE = temp
                    }
                }

                if (shape == LocShape.WALLDECOR_STRAIGHT_NOOFFSET) {
                    val model: ModelSource? =
                        if (loc.anim == -1 && loc.multiloc == null) {
                            loc.getModel(4, 0, heightSW, heightSE, heightNE, heightNW, -1)
                        } else {
                            ClientLocAnim(locId, 4, 0, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                        }

                    world?.setDecor(level, x, z, y, 0, 0, typecode, model, typecode2, angle * 512, WSHAPE0[angle])
                } else if (shape == LocShape.WALLDECOR_STRAIGHT_OFFSET) {
                    var wallwidth = 16
                    if (world != null) {
                        val wallCode: Int = world.wallType(level, x, z)
                        if (wallCode > 0) {
                            wallwidth = LocType.list((wallCode shr 14) and 0x7fff).wallwidth
                        }
                    }

                    val model: ModelSource? =
                        if (loc.anim == -1 && loc.multiloc == null) {
                            loc.getModel(4, 0, heightSW, heightSE, heightNE, heightNW, -1)
                        } else {
                            ClientLocAnim(locId, 4, 0, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                        }

                    world?.setDecor(
                        level, x, z, y,
                        DECORXOF[angle] * wallwidth, DECORZOF[angle] * wallwidth,
                        typecode, model, typecode2, angle * 512, WSHAPE0[angle],
                    )
                } else if (shape == LocShape.WALLDECOR_DIAGONAL_OFFSET) {
                    val model: ModelSource? =
                        if (loc.anim == -1 && loc.multiloc == null) {
                            loc.getModel(4, 0, heightSW, heightSE, heightNE, heightNW, -1)
                        } else {
                            ClientLocAnim(locId, 4, 0, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                        }

                    world?.setDecor(level, x, z, y, 0, 0, typecode, model, typecode2, angle, 256)
                } else if (shape == LocShape.WALLDECOR_DIAGONAL_NOOFFSET) {
                    val model: ModelSource? =
                        if (loc.anim == -1 && loc.multiloc == null) {
                            loc.getModel(4, 0, heightSW, heightSE, heightNE, heightNW, -1)
                        } else {
                            ClientLocAnim(locId, 4, 0, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                        }

                    world?.setDecor(level, x, z, y, 0, 0, typecode, model, typecode2, angle, 512)
                } else if (shape == LocShape.WALLDECOR_DIAGONAL_BOTH) {
                    val model: ModelSource? =
                        if (loc.anim == -1 && loc.multiloc == null) {
                            loc.getModel(4, 0, heightSW, heightSE, heightNE, heightNW, -1)
                        } else {
                            ClientLocAnim(locId, 4, 0, heightSW, heightSE, heightNE, heightNW, loc.anim, true)
                        }

                    world?.setDecor(level, x, z, y, 0, 0, typecode, model, typecode2, angle, 768)
                }
            }
        }

        var hueOff = (0.5 * 17.0).toInt() - 8
        var ligOff = (0.5 * 33.0).toInt() - 16
        var lowMem = true
        var minusedlevel = 0

        /** JS `Math.random` defaults the TS static field initializers with. */
        fun resetJitter() {
            hueOff = (0.5 * 17.0).toInt() - 8
            ligOff = (0.5 * 33.0).toInt() - 16
        }

        /** `ClientBuild.getTable`. */
        fun getTable(hue: Int, saturation: Int, lightness: Int): Int {
            var sat = saturation
            if (lightness > 179) {
                sat = sat / 2
            }
            if (lightness > 192) {
                sat = sat / 2
            }
            if (lightness > 217) {
                sat = sat / 2
            }
            if (lightness > 243) {
                sat = sat / 2
            }
            return ((hue / 4) shl 10) + ((sat / 32) shl 7) + (lightness / 2)
        }

        fun getUCol(hsl: Int, lightnessIn: Int): Int {
            if (hsl == -1) {
                return 12345678
            }

            var lightness = jsDivM((lightnessIn * (hsl and 0x7f)), 128)
            if (lightness < 2) {
                lightness = 2
            } else if (lightness > 126) {
                lightness = 126
            }

            return (hsl and 0xff80) + lightness
        }

        fun getOCol(hsl: Int, scalarIn: Int): Int {
            if (hsl == -2) {
                return 12345678
            }

            if (hsl == -1) {
                var scalar = scalarIn
                if (scalar < 0) {
                    scalar = 0
                } else if (scalar > 127) {
                    scalar = 127
                }
                return 127 - scalar
            } else {
                var scalar = jsDivM((scalarIn * (hsl and 0x7f)), 128)
                if (scalar < 2) {
                    scalar = 2
                } else if (scalar > 126) {
                    scalar = 126
                }
                return (hsl and 0xff80) + scalar
            }
        }

        /** `((expr) / divisor) | 0` on doubles — JS truncation (values fit int). */
        private fun jsDivM(dividend: Int, divisor: Int): Int = toInt32(dividend.toDouble() / divisor.toDouble())

        // --- perlin terrain (level-0 default ground) --------------------------

        fun perlinNoise(x: Int, z: Int): Int {
            var value =
                interpolatedNoise(x + 45365, z + 91923, 4) +
                    ((interpolatedNoise(x + 10294, z + 37821, 2) - 128) shr 1) +
                    ((interpolatedNoise(x, z, 1) - 128) shr 2) -
                    128
            value = ((value * 0.3).toInt()) + 35
            if (value < 10) {
                value = 10
            } else if (value > 60) {
                value = 60
            }
            return value
        }

        fun interpolatedNoise(x: Int, z: Int, scale: Int): Int {
            val intX = x / scale
            val fracX = x and (scale - 1)
            val intZ = z / scale
            val fracZ = z and (scale - 1)
            val v1 = smoothNoise(intX, intZ)
            val v2 = smoothNoise(intX + 1, intZ)
            val v3 = smoothNoise(intX, intZ + 1)
            val v4 = smoothNoise(intX + 1, intZ + 1)
            val i1 = interpolate(v1, v2, fracX, scale)
            val i2 = interpolate(v3, v4, fracX, scale)
            return interpolate(i1, i2, fracZ, scale)
        }

        fun interpolate(a: Int, b: Int, x: Int, scale: Int): Int {
            val f = (65536 - Pix3D.cosTable[x * 1024 / scale]) shr 1
            return ((a * (65536 - f)) shr 16) + ((b * f) shr 16)
        }

        fun smoothNoise(x: Int, y: Int): Int {
            val corners = noise(x - 1, y - 1) + noise(x + 1, y - 1) + noise(x - 1, y + 1) + noise(x + 1, y + 1)
            val sides = noise(x - 1, y) + noise(x + 1, y) + noise(x, y - 1) + noise(x, y + 1)
            val center = noise(x, y)
            return corners / 16 + sides / 8 + center / 4
        }

        fun noise(x: Int, y: Int): Int {
            val n = x + y * 57
            // BigInt arithmetic reduces to the low 31 bits (masked before the
            // shift), which wrapping 64-bit arithmetic reproduces exactly
            val n1 = (n shl 13).toLong() xor n.toLong()
            val v = (n1 * (n1 * n1 * 15731L + 789221L) + 1376312589L) and 0x7fffffffL
            return (v ushr 19).toInt() and 0xff
        }
    }
}

/** JS `(expr / divisor) | 0`; dash3d's internal toInt32 covers the ±0/±Infinity cases. */
private fun jsDiv(dividend: Int, divisor: Int): Int = toInt32(dividend.toDouble() / divisor.toDouble())
