package rs.lostcity.client377.game.client

import rs.lostcity.client377.game.dash3d.BuildArea
import rs.lostcity.client377.game.dash3d.CollisionFlag
import rs.lostcity.client377.game.dash3d.CollisionMap
import rs.lostcity.client377.game.dash3d.EntityUpdates
import rs.lostcity.client377.game.dash3d.LocAngle
import rs.lostcity.client377.game.dash3d.LocShape
import rs.lostcity.client377.game.dash3d.MapFlag
import rs.lostcity.client377.game.dash3d.Pix3D
import rs.lostcity.client377.game.dash3d.World
import rs.lostcity.client377.game.config.LocType
import rs.lostcity.client377.game.graphics.Colour
import rs.lostcity.client377.game.graphics.Pix2D
import rs.lostcity.client377.game.graphics.Pix32
import rs.lostcity.client377.game.graphics.Pix8
import rs.lostcity.client377.game.io.JagFile
import kotlin.random.Random

/**
 * TS minimap pipeline (Client `minimapBuildBuffer` / `minimapDraw` /
 * `minimapDrawDot`, 5509-5760 + 11844-12025): a 512×512 top-down raster
 * rebuilt per zone, drawn through the rotating circular mask with the
 * compass, plus map dots for ground items (`mapdots` 1), map-flagged NPCs
 * (2) and players (3), and the `mapfunction` loc glyphs (banks, shops…).
 *
 * [draw] fills [frame] — a 171×156 ARGB window (the TS side-screen top
 * block: compass 0..33, map disc 25..171 × 5..156), transparent outside
 * the bezel so the shell can float it over the world.
 *
 * Not ported (their 289 features do not exist client-side yet): the
 * minimap walk flag dot (no MINIMAP_STATE/flag packets), friend-list dots
 * (no friend server), and off-disc hint arrows (needs `mapedge`).
 */
class MiniMap {
    var mapback: Pix8? = null
        private set
    private var compass: Pix32? = null
    private var mapdots1: Pix32? = null // ground items
    private var mapdots2: Pix32? = null // map-flagged npcs
    private var mapdots3: Pix32? = null // players
    private var mapdots4: Pix32? = null // friends/allies
    private val mapscenes = arrayOfNulls<Pix8>(100)
    private val mapfunctions = arrayOfNulls<Pix32>(100)

    private val buffer = Pix32(512, 512)
    private var builtLevel = -1
    private var builtBaseX = -1
    private var builtBaseZ = -1

    private val activeFn = arrayOfNulls<Pix32>(MAX_FN)
    private val activeFnX = IntArray(MAX_FN)
    private val activeFnZ = IntArray(MAX_FN)
    private var activeFnCount = 0

    private val mapMaskOffsets = IntArray(MAP_H)
    private val mapMaskLengths = IntArray(MAP_H)
    private val compassMaskOffsets = IntArray(33)
    private val compassMaskLengths = IntArray(33)
    private var ready = false

    /**
     * TS `areaMap` base (2089-2091): `cls()` + `mapback.plotSprite(0,0)` —
     * the stone bezel the compass + disc sit on. [draw] copies this in
     * before the rotating blits, exactly like `areaMap.setPixels()`.
     */
    private val base = IntArray(FRAME_W * FRAME_H)

    val frame = IntArray(FRAME_W * FRAME_H)
    private val alphaBase = IntArray(FRAME_W * FRAME_H)

    companion object {
        /** TS `areaMap` width (mapback sprite width, 172 — not 171). */
        const val FRAME_W = 172
        const val FRAME_H = 156
        private const val MAP_H = 151 // TS minimap disc window rows
        private const val MAX_FN = 512

        /** Compass square in frame coords (tap guard): x < 34 && y < 34. */
        const val COMPASS_MAX = 34
    }

    /** Load the minimap sprite groups (TS 1047-1114) and cut the masks. */
    fun load(media: JagFile) {
        runCatching { mapback = Pix8.depack(media, "mapback", 0) }
        runCatching { compass = Pix32.depack(media, "compass", 0) }
        runCatching { mapdots1 = Pix32.depack(media, "mapdots", 0) }
        runCatching { mapdots2 = Pix32.depack(media, "mapdots", 1) }
        runCatching { mapdots3 = Pix32.depack(media, "mapdots", 2) }
        runCatching { mapdots4 = Pix32.depack(media, "mapdots", 3) }
        for (i in mapscenes.indices) {
            runCatching { mapscenes[i] = Pix8.depack(media, "mapscene", i) }
        }
        for (i in mapfunctions.indices) {
            runCatching { mapfunctions[i] = Pix32.depack(media, "mapfunction", i) }
        }
        initMasks()
    }

    /** TS 1229-1267: per-row circle runs read off the `mapback` mask. */
    private fun initMasks() {
        val back = mapback ?: return
        for (y in 0 until 33) {
            var left = 999
            var right = 0
            for (x in 0 until 34) {
                if (back.data[x + y * back.wi] == 0.toByte()) {
                    if (left == 999) left = x
                } else if (left != 999) {
                    right = x
                    break
                }
            }
            compassMaskOffsets[y] = left
            compassMaskLengths[y] = right - left
        }
        for (y in 5 until 5 + MAP_H) {
            var left = 999
            var right = 0
            for (x in 25 until 172) {
                if (back.data[x + y * back.wi] == 0.toByte() && (x > 34 || y > 34)) {
                    if (left == 999) left = x
                } else if (left != 999) {
                    right = x
                    break
                }
            }
            mapMaskOffsets[y - 5] = left - 25
            mapMaskLengths[y - 5] = right - left
        }
        // opaque window = compass rows + map rows (everything else blits
        // transparent over the world)
        alphaBase.fill(0)
        for (y in 0 until 33) {
            val off = compassMaskOffsets[y].coerceAtLeast(0)
            for (x in off until (off + compassMaskLengths[y]).coerceAtMost(FRAME_W)) {
                alphaBase[x + y * FRAME_W] = -0x1000000
            }
        }
        for (r in 0 until MAP_H) {
            val off = (25 + mapMaskOffsets[r]).coerceAtLeast(0)
            for (x in off until (off + mapMaskLengths[r]).coerceAtMost(FRAME_W)) {
                alphaBase[x + (r + 5) * FRAME_W] = -0x1000000
            }
        }

        // TS `areaMap` init (2089-2091): cls() + mapback.plotSprite(0,0).
        // The stone bezel is what the 2003 compass square is drawn ON — the
        // float widget must keep it (the compass reads as a black void
        // without it) while still punching the sprite's own transparent
        // corners out.
        Pix2D.setPixels(base, FRAME_W, FRAME_H)
        Pix2D.resetClipping()
        Pix2D.cls()
        back.plotSprite(0, 0)
        for (i in base.indices) {
            if (base[i] != 0) alphaBase[i] = -0x1000000
        }
        ready = true
    }

    /** Rebuild the raster when the zone or level changed (TS 5326). */
    fun ensureBuilt(
        w: World,
        mapl: Array<Array<ByteArray>>,
        level: Int,
        baseX: Int,
        baseZ: Int,
        collision: Array<CollisionMap?>?,
    ) {
        if (builtLevel == level && builtBaseX == baseX && builtBaseZ == baseZ) return
        build(w, mapl, level, baseX, baseZ, collision)
    }

    // TS minimapBuildBuffer (5509-5616) ----------------------------------
    @Suppress("LongMethod", "MagicNumber")
    private fun build(
        w: World,
        mapl: Array<Array<ByteArray>>,
        level: Int,
        baseX: Int,
        baseZ: Int,
        collision: Array<CollisionMap?>?,
    ) {
        val px = buffer.data
        px.fill(0)
        for (z in 1 until BuildArea.SIZE - 1) {
            var offset = (BuildArea.SIZE - 1 - z) * 512 * 4 + 24628
            for (x in 1 until BuildArea.SIZE - 1) {
                if (mapl[level][x][z].toInt() and 0xff and
                    (MapFlag.VisBelow or MapFlag.ForceHighDetail) == 0
                ) {
                    w.render2DGround(level, x, z, px, offset, 512)
                }
                if (level < 3 && mapl[level + 1][x][z].toInt() and 0xff and MapFlag.VisBelow != 0) {
                    w.render2DGround(level + 1, x, z, px, offset, 512)
                }
                offset += 4
            }
        }

        val rnd = Random(baseX * 31 + baseZ + level)
        val inactive = ((rnd.nextInt(20) + 228) shl 16) +
            ((rnd.nextInt(20) + 228) shl 8) + (rnd.nextInt(20) + 228)
        val active = (rnd.nextInt(20) + 228) shl 16

        // drawDetail: walls / scenes / ground decor as 4×4 blocks + sprites
        // (the Pix8 `mapscene` blits go through Pix2D — retarget it to the
        // minimap buffer for the build, TS 5538's `minimap.setPixels()`)
        Pix2D.setPixels(px, 512, 512)
        Pix2D.resetClipping()
        for (z in 1 until BuildArea.SIZE - 1) {
            for (x in 1 until BuildArea.SIZE - 1) {
                if (mapl[level][x][z].toInt() and 0xff and
                    (MapFlag.VisBelow or MapFlag.ForceHighDetail) == 0
                ) {
                    drawDetail(w, level, x, z, inactive, active, px)
                }
                if (level < 3 && mapl[level + 1][x][z].toInt() and 0xff and MapFlag.VisBelow != 0) {
                    drawDetail(w, level + 1, x, z, inactive, active, px)
                }
            }
        }

        // activeMapFunctions: loc glyphs (bank, shop…) with collision jitter
        activeFnCount = 0
        val flags = collision?.getOrNull(level)?.flags
        for (x in 0 until BuildArea.SIZE) {
            for (z in 0 until BuildArea.SIZE) {
                val typecode = w.gdType(level, x, z)
                if (typecode == 0) continue
                val func = LocType.list((typecode shr 14) and 0x7fff).mapfunction
                if (func < 0) continue

                var stx = x
                var stz = z
                if (func != 22 && func != 29 && func != 34 && func != 36 &&
                    func != 46 && func != 47 && func != 48 && flags != null
                ) {
                    for (i in 0 until 10) {
                        val r = rnd.nextInt(4)
                        if (r == 0 && stx > 0 && stx > x - 3 &&
                            flags[CollisionMap.index(stx - 1, stz)] and CollisionFlag.PL_WALK_E == CollisionFlag._OPEN
                        ) {
                            stx--
                        }
                        if (r == 1 && stx < BuildArea.SIZE - 1 && stx < x + 3 &&
                            flags[CollisionMap.index(stx + 1, stz)] and CollisionFlag.PL_WALK_W == CollisionFlag._OPEN
                        ) {
                            stx++
                        }
                        if (r == 2 && stz > 0 && stz > z - 3 &&
                            flags[CollisionMap.index(stx, stz - 1)] and CollisionFlag.PL_WALK_N == CollisionFlag._OPEN
                        ) {
                            stz--
                        }
                        if (r == 3 && stz < BuildArea.SIZE - 1 && stz < z + 3 &&
                            flags[CollisionMap.index(stx, stz + 1)] and CollisionFlag.PL_WALK_S == CollisionFlag._OPEN
                        ) {
                            stz++
                        }
                    }
                }
                if (activeFnCount < MAX_FN) {
                    activeFn[activeFnCount] = mapfunctions.getOrNull(func)
                    activeFnX[activeFnCount] = stx
                    activeFnZ[activeFnCount] = stz
                    activeFnCount++
                }
            }
        }

        builtLevel = level
        builtBaseX = baseX
        builtBaseZ = baseZ
    }

    // TS drawDetail (5622-5760) -------------------------------------------
    @Suppress("MagicNumber", "ComplexCondition")
    private fun drawDetail(
        w: World,
        level: Int,
        tileX: Int,
        tileZ: Int,
        inactiveRgb: Int,
        activeRgb: Int,
        px: IntArray,
    ) {
        val wallType = w.wallType(level, tileX, tileZ)
        if (wallType != 0) {
            val info = w.typeCode2(level, tileX, tileZ, wallType)
            val angle = (info shr 6) and 0x3
            val shape = info and 0x1f
            var rgb = inactiveRgb
            if (wallType > 0) rgb = activeRgb

            val offset = tileX * 4 + (103 - tileZ) * 512 * 4 + 24624
            val loc = LocType.list((wallType shr 14) and 0x7fff)
            val scene = loc.mapscene.takeIf { it != -1 }?.let { mapscenes.getOrNull(it) }
            if (scene != null) {
                val ox = (loc.width * 4 - scene.wi) / 2
                val oy = (loc.length * 4 - scene.hi) / 2
                scene.plotSprite(tileX * 4 + 48 + ox, (BuildArea.SIZE - tileZ - loc.length) * 4 + oy + 48)
            } else {
                if (shape == LocShape.WALL_STRAIGHT || shape == LocShape.WALL_L) {
                    if (angle == LocAngle.WEST) {
                        px[offset] = rgb; px[offset + 512] = rgb; px[offset + 1024] = rgb; px[offset + 1536] = rgb
                    } else if (angle == LocAngle.NORTH) {
                        px[offset] = rgb; px[offset + 1] = rgb; px[offset + 2] = rgb; px[offset + 3] = rgb
                    } else if (angle == LocAngle.EAST) {
                        px[offset + 3] = rgb; px[offset + 3 + 512] = rgb; px[offset + 3 + 1024] = rgb; px[offset + 3 + 1536] = rgb
                    } else if (angle == LocAngle.SOUTH) {
                        px[offset + 1536] = rgb; px[offset + 1536 + 1] = rgb; px[offset + 1536 + 2] = rgb; px[offset + 1536 + 3] = rgb
                    }
                }
                if (shape == LocShape.WALL_SQUARE_CORNER) {
                    if (angle == LocAngle.WEST) {
                        px[offset] = rgb
                    } else if (angle == LocAngle.NORTH) {
                        px[offset + 3] = rgb
                    } else if (angle == LocAngle.EAST) {
                        px[offset + 3 + 1536] = rgb
                    } else if (angle == LocAngle.SOUTH) {
                        px[offset + 1536] = rgb
                    }
                }
                if (shape == LocShape.WALL_L) {
                    if (angle == LocAngle.SOUTH) {
                        px[offset] = rgb; px[offset + 512] = rgb; px[offset + 1024] = rgb; px[offset + 1536] = rgb
                    } else if (angle == LocAngle.WEST) {
                        px[offset] = rgb; px[offset + 1] = rgb; px[offset + 2] = rgb; px[offset + 3] = rgb
                    } else if (angle == LocAngle.NORTH) {
                        px[offset + 3] = rgb; px[offset + 3 + 512] = rgb; px[offset + 3 + 1024] = rgb; px[offset + 3 + 1536] = rgb
                    } else if (angle == LocAngle.EAST) {
                        px[offset + 1536] = rgb; px[offset + 1536 + 1] = rgb; px[offset + 1536 + 2] = rgb; px[offset + 1536 + 3] = rgb
                    }
                }
            }
        }

        val sceneType = w.sceneType(level, tileX, tileZ)
        if (sceneType != 0) {
            val info = w.typeCode2(level, tileX, tileZ, sceneType)
            val angle = (info shr 6) and 0x3
            val shape = info and 0x1f
            val loc = LocType.list((sceneType shr 14) and 0x7fff)
            val scene = loc.mapscene.takeIf { it != -1 }?.let { mapscenes.getOrNull(it) }
            if (scene != null) {
                val ox = (loc.width * 4 - scene.wi) / 2
                val oy = (loc.length * 4 - scene.hi) / 2
                scene.plotSprite(tileX * 4 + 48 + ox, (BuildArea.SIZE - tileZ - loc.length) * 4 + oy + 48)
            } else if (shape == LocShape.WALL_DIAGONAL) {
                var rgb = 0xeeeeee
                if (sceneType > 0) rgb = 0xee0000
                val offset = tileX * 4 + (BuildArea.SIZE - 1 - tileZ) * 512 * 4 + 24624
                if (angle == LocAngle.WEST || angle == LocAngle.EAST) {
                    px[offset + 1536] = rgb; px[offset + 1024 + 1] = rgb
                    px[offset + 512 + 2] = rgb; px[offset + 3] = rgb
                } else {
                    px[offset] = rgb; px[offset + 512 + 1] = rgb
                    px[offset + 1024 + 2] = rgb; px[offset + 1536 + 3] = rgb
                }
            }
        }

        val gd = w.gdType(level, tileX, tileZ)
        if (gd != 0) {
            val loc = LocType.list((gd shr 14) and 0x7fff)
            val scene = loc.mapscene.takeIf { it != -1 }?.let { mapscenes.getOrNull(it) }
            if (scene != null) {
                val ox = (loc.width * 4 - scene.wi) / 2
                val oy = (loc.length * 4 - scene.hi) / 2
                scene.plotSprite(tileX * 4 + 48 + ox, (BuildArea.SIZE - tileZ - loc.length) * 4 + oy + 48)
            }
        }
    }

    // TS minimapDraw + minimapDrawDot (11844-12025) -------------------------
    fun draw(
        ents: EntityUpdates,
        yaw: Int,
    ) {
        if (!ready || builtLevel < 0) return

        Pix2D.setPixels(frame, FRAME_W, FRAME_H)
        Pix2D.resetClipping()
        // TS `areaMap.setPixels()`: restore the bezel base, then the rotating
        // blits land in the punched hole above it (cls() here would drop the
        // stone frame and make the compass a floating black square).
        base.copyInto(frame)

        val angle = yaw and 0x7ff
        val lpx = ents.localPlayer.x / 32
        val lpz = ents.localPlayer.z / 32
        buffer.scanlineRotatePlotSprite(25, 5, 146, 151, lpx + 48, 464 - lpz, angle, 256, mapMaskOffsets, mapMaskLengths)
        compass?.scanlineRotatePlotSprite(0, 0, 33, 33, 25, 25, angle, 256, compassMaskOffsets, compassMaskLengths)

        for (i in 0 until activeFnCount) {
            drawDot(
                activeFnZ[i] * 4 + 2 - lpz,
                activeFn[i],
                activeFnX[i] * 4 + 2 - lpx,
                angle,
            )
        }

        val objs = ents.groundObj[ents.minusedlevel]
        for (ltx in 0 until BuildArea.SIZE) {
            for (ltz in 0 until BuildArea.SIZE) {
                if (objs[ltx][ltz] != null) {
                    drawDot(ltz * 4 + 2 - lpz, mapdots1, ltx * 4 + 2 - lpx, angle)
                }
            }
        }

        for (i in 0 until ents.npcCount) {
            val npc = ents.npc[ents.npcIds[i]] ?: continue
            if (npc.isReady() && npc.type?.minimap == true) {
                drawDot((npc.z / 32) - lpz, mapdots2, (npc.x / 32) - lpx, angle)
            }
        }
        val myTeam = ents.localPlayer.team
        for (i in 0 until ents.playerCount) {
            val player = ents.players[ents.playerIds[i]] ?: continue
            if (!player.isReady()) continue
            // friend dots (mapdots4) wait on the friend server; same-team
            // players still read as allies (TS team check).
            val ally = myTeam != 0 && player.team != 0 && myTeam == player.team
            drawDot(
                (player.z / 32) - lpz,
                if (ally) mapdots4 else mapdots3,
                (player.x / 32) - lpx,
                angle,
            )
        }

        Pix2D.fillRect(97, 78, 3, 3, Colour.WHITE)

        // circle-window alpha (transparent bezel exterior)
        for (i in frame.indices) {
            frame[i] = (frame[i] and 0xFFFFFF) or alphaBase[i]
        }
    }

    /** TS `minimapDrawDot`: rotate a tile-relative offset into disc px. */
    private fun drawDot(
        dy: Int,
        image: Pix32?,
        dx: Int,
        angle: Int,
    ) {
        val img = image ?: return
        val distance = dx * dx + dy * dy
        if (distance > 6400) return

        // macroMinimapZoom is always 0 here, so the /256 scale is identity —
        // kept written as TS so a future zoom port stays a one-liner.
        val sinAngle = (Pix3D.sinTable[angle] * 256) / 256
        val cosAngle = (Pix3D.cosTable[angle] * 256) / 256

        val x = (dy * sinAngle + dx * cosAngle) shr 16
        val y = (dy * cosAngle - dx * sinAngle) shr 16

        val back = mapback
        if (distance > 2500 && back != null) {
            img.scanlinePlotSprite(back, x + 94 - (img.owi / 2) + 4, 83 - y - (img.ohi / 2) - 4)
        } else {
            img.plotSprite(x + 94 - (img.owi / 2) + 4, 83 - y - (img.ohi / 2) - 4)
        }
    }
}
