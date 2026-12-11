package rs.lostcity.client377.game.client

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test
import rs.lostcity.client377.game.config.FloType
import rs.lostcity.client377.game.config.LocType
import rs.lostcity.client377.game.config.SeqType
import rs.lostcity.client377.game.dash3d.BuildArea
import rs.lostcity.client377.game.dash3d.CollisionMap
import rs.lostcity.client377.game.dash3d.Model
import rs.lostcity.client377.game.dash3d.OnDemandProvider
import rs.lostcity.client377.game.dash3d.Pix3D
import rs.lostcity.client377.game.dash3d.Square
import rs.lostcity.client377.game.dash3d.World
import rs.lostcity.client377.game.io.JagFile

/**
 * Replays the v0.14 map-build golden captured from the reference TS
 * `ClientBuild` + `World` (scripts/capture-clientbuild.ts) on the Lumbridge
 * 3×3 map squares in `testdata/mapfiles/`: the decode buffers, collision
 * flags, world tile state and occluders must hash byte-identical through
 * FNV-1a. Keep this harness in sync with the capture script (origins,
 * square order, digest encoding).
 */
class ClientBuildParityTest {

    @Suppress("MagicNumber")
    private class F {
        private var h = -2128831035 // 2166136261 unsigned
        fun b(v: Int) {
            h = h xor (v and 0xff)
            h *= 16777619
        }

        fun i(v: Int) {
            b(v)
            b(v ushr 8)
            b(v ushr 16)
            b(v ushr 24)
        }

        fun bool(v: Boolean) = b(if (v) 1 else 0)

        fun hex(): String = (h.toLong() and 0xffffffffL).toString(16)
    }

    private fun hashI32(arr: IntArray): String {
        val f = F()
        for (v in arr) f.i(v)
        return f.hex()
    }

    private fun hashRows3D(a: Array<out Array<*>>, rowHash: (Any, F) -> Unit): String {
        val f = F()
        for (plane in a) {
            for (row in plane) rowHash(requireNotNull(row), f)
        }
        return f.hex()
    }

    private fun i32(row: Any, f: F) {
        val r = row as IntArray
        for (v in r) f.i(v)
    }

    private fun u8(row: Any, f: F) {
        val r = row as ByteArray
        for (v in r) f.b(v.toInt() and 0xff)
    }

    private companion object {
        private const val SIZE = 104
        private const val LEVELS = 4
        private const val ORIGIN_X = (386 - 6) * 8
        private const val ORIGIN_Z = (388 - 6) * 8

        private lateinit var mapfiles: File
        private lateinit var golden: Map<String, String>

        @JvmStatic
        @BeforeClass
        fun setUp() {
            var dir = File(System.getProperty("user.dir"))
            while (!File(dir, "testdata/mapfiles").isDirectory) {
                dir = requireNotNull(dir.parentFile) { "testdata/mapfiles not found" }
            }
            mapfiles = File(dir, "testdata/mapfiles")

            golden = File(mapfiles, "golden.txt").readLines().mapNotNull { line ->
                val f = line.split('\t')
                when (f[0]) {
                    "CBJ" -> "CBJ" to "${f[1]}\t${f[2]}"
                    "CBM" -> "CBM" to "${f[1]}\t${f[2]}"
                    "CBR" -> "CBR\t${f[1]}" to f[2]
                    "CBC" -> "CBC\t${f[1]}" to f[2]
                    "CBW" -> "CBW\t${f[1]}" to f[2]
                    "CBO" -> "CBO\t${f[1]}" to f[2]
                    else -> null
                }
            }.toMap()
        }
    }

    // ---- world tile state digest (mirrors capture hashTile) ---------------

    private fun hashTile(f: F, tile: Square?) {
        if (tile == null) {
            f.b(0)
            return
        }
        f.b(1)
        f.i(tile.level)
        f.i(tile.originalLevel)
        f.i(tile.drawLevel)
        f.i(tile.spriteCount)
        f.i(tile.spriteSpans)
        f.i(tile.cornerSides)
        f.i(tile.sidesBeforeCorner)
        f.i(tile.sidesAfterCorner)
        f.i(tile.backWallTypes)
        f.bool(tile.drawFront)
        f.bool(tile.drawBack)
        f.bool(tile.drawSprites)

        val wall = tile.wall
        if (wall != null) {
            f.b(1)
            f.i(wall.y)
            f.i(wall.x)
            f.i(wall.z)
            f.i(wall.angle1)
            f.i(wall.angle2)
            f.i(wall.typecode)
            f.i(wall.typecode2)
            f.b(if (wall.model1 == null) 0 else 1)
            f.b(if (wall.model2 == null) 0 else 1)
        } else {
            f.b(0)
        }

        val decor = tile.decor
        if (decor != null) {
            f.b(1)
            f.i(decor.y)
            f.i(decor.x)
            f.i(decor.z)
            f.i(decor.wshape)
            f.i(decor.angle)
            f.i(decor.typecode)
            f.i(decor.typecode2)
            f.b(if (decor.model == null) 0 else 1)
        } else {
            f.b(0)
        }

        val gd = tile.groundDecor
        if (gd != null) {
            f.b(1)
            f.i(gd.y)
            f.i(gd.x)
            f.i(gd.z)
            f.i(gd.typecode)
            f.i(gd.typecode2)
            f.b(if (gd.model == null) 0 else 1)
        } else {
            f.b(0)
        }

        val obj = tile.groundObject
        if (obj != null) {
            f.b(1)
            f.i(obj.y)
            f.i(obj.x)
            f.i(obj.z)
            f.i(obj.typecode)
            f.i(obj.height)
            f.b(if (obj.topObj == null) 0 else 1)
            f.b(if (obj.middleObj == null) 0 else 1)
            f.b(if (obj.bottomObj == null) 0 else 1)
        } else {
            f.b(0)
        }

        f.b(if (tile.linkedSquare != null) 1 else 0)

        for (i in 0 until tile.spriteCount) {
            val s = tile.sprites[i]!!
            f.b(1)
            f.i(s.level)
            f.i(s.y)
            f.i(s.x)
            f.i(s.z)
            f.i(s.yaw)
            f.i(s.minTileX)
            f.i(s.maxTileX)
            f.i(s.minTileZ)
            f.i(s.maxTileZ)
            f.i(s.typecode)
            f.i(s.typecode2)
            f.i(tile.spriteSpan[i])
            f.b(if (s.model == null) 0 else 1)
        }
        f.b(2)

        val qg = tile.quickGround
        val gr = tile.ground
        when {
            qg != null -> {
                f.b(1)
                f.i(qg.colourSW)
                f.i(qg.colourSE)
                f.i(qg.colourNE)
                f.i(qg.colourNW)
                f.i(qg.texture)
                f.i(qg.minimapRgb)
                f.bool(qg.flat)
            }
            gr != null -> {
                f.b(2)
                f.bool(gr.flat)
                f.i(gr.minimapOverlay)
                f.i(gr.minimapUnderlay)
                f.i(gr.overlayShape)
                f.i(gr.overlayRotation)
                val n = gr.vertexX.size
                f.i(n)
                for (i in 0 until n) {
                    f.i(gr.vertexX[i])
                    f.i(gr.vertexY[i])
                    f.i(gr.vertexZ[i])
                }
                val m = gr.faceVertexA.size
                f.i(m)
                for (i in 0 until m) {
                    f.i(gr.faceVertexA[i])
                    f.i(gr.faceVertexB[i])
                    f.i(gr.faceVertexC[i])
                    f.i(gr.faceColourA[i])
                    f.i(gr.faceColourB[i])
                    f.i(gr.faceColourC[i])
                    f.i(gr.faceTexture?.get(i) ?: -1)
                }
            }
            else -> f.b(0)
        }
    }

    @Test
    fun lumbridgeBuildMatchesTsReference() {
        // config + renderer tables (capture: Math.random pinned to 0.5)
        val config = File(mapfiles.parentFile, "config/config.jag")
        val jag = JagFile(config.readBytes())
        SeqType.init(jag)
        LocType.init(jag)
        FloType.init(jag)
        Pix3D.initColourTable(1.0)
        // capture process runs with no textures unpacked; clear any left by
        // other tests sharing this JVM (getTextureAverage must return 0)
        Pix3D.textures = arrayOfNulls(50)
        Pix3D.texAverage = IntArray(50)
        Pix3D.texPal = arrayOfNulls(50)
        Pix3D.numTextures = 0
        ClientBuild.resetJitter()

        // capture runs with no model archive: record every id the build asks
        // the provider for (golden CBM pins the set + order-insensitive hash)
        val requested = sortedSetOf<Int>()
        Model.meta = arrayOfNulls(0) // capture process never unpacked any model
        LocType.mc1.clear() // capture process had fresh model caches
        LocType.mc2.clear()
        Model.provider = object : OnDemandProvider {
            override fun requestModel(id: Int) {
                requested += id
            }
        }

        val groundh = Array(LEVELS) { Array(SIZE + 1) { IntArray(SIZE + 1) } }
        val mapl = Array(LEVELS) { Array(SIZE) { ByteArray(SIZE) } }
        val build = ClientBuild(SIZE, SIZE, groundh, mapl)
        val world = World(groundh, SIZE, LEVELS, SIZE)
        val collision = Array<CollisionMap?>(LEVELS) { CollisionMap() }

        ClientBuild.lowMem = true
        ClientBuild.minusedlevel = 0
        world.resetMap() // clear static occluders any earlier test may have left
        world.fillBaseLevel(0)

        for (x in 47..49) {
            for (z in 47..49) {
                val data = File(mapfiles, "land-$x-$z.bin").readBytes()
                build.loadGround(data, ORIGIN_X, ORIGIN_Z, x * 64 - ORIGIN_X, z * 64 - ORIGIN_Z)
            }
        }
        for (x in 47..49) {
            for (z in 47..49) {
                val data = File(mapfiles, "loc-$x-$z.bin").readBytes()
                build.loadLocations(data, x * 64 - ORIGIN_X, z * 64 - ORIGIN_Z, world, collision)
            }
        }
        build.finishBuild(world, collision)

        assertEquals("hues/jitter", golden["CBJ"], "${ClientBuild.hueOff}\t${ClientBuild.ligOff}")

        run {
            val f = F()
            for (id in requested) f.i(id)
            val cbm = "${requested.size}\t${f.hex()}"
            assertEquals("model request set", golden["CBM"], cbm)
            Model.provider = null
        }

        assertEquals("groundh", golden["CBR\tgroundh"], hashRows3D(groundh) { row, f -> i32(row, f) })
        assertEquals("mapl", golden["CBR\tmapl"], hashRows3D(mapl) { row, f -> u8(row, f) })
        assertEquals("floort1", golden["CBR\tfloort1"], hashRows3D(build.floort1) { row, f -> u8(row, f) })
        assertEquals("floort2", golden["CBR\tfloort2"], hashRows3D(build.floort2) { row, f -> u8(row, f) })
        assertEquals("floors", golden["CBR\tfloors"], hashRows3D(build.floors) { row, f -> u8(row, f) })
        assertEquals("floorr", golden["CBR\tfloorr"], hashRows3D(build.floorr) { row, f -> u8(row, f) })
        assertEquals("shadow", golden["CBR\tshadow"], hashRows3D(build.shadow) { row, f -> u8(row, f) })
        assertEquals("mapo", golden["CBR\tmapo"], hashRows3D(build.mapo) { row, f -> i32(row, f) })
        run {
            val f = F()
            for (row in build.lightmap) i32(row, f)
            assertEquals("lightmap", golden["CBR\tlightmap"], f.hex())
        }

        for (level in 0 until LEVELS) {
            assertEquals("collision $level", golden["CBC\t$level"], hashI32(collision[level]!!.flags))
        }

        for (level in 0 until LEVELS) {
            val f = F()
            for (x in 0 until SIZE) {
                for (z in 0 until SIZE) {
                    hashTile(f, world.squares[level][x][z])
                }
            }
            assertEquals("world tiles level $level", golden["CBW\t$level"], f.hex())
        }

        for (level in 0 until LEVELS) {
            val f = F()
            val n = World.occluderCount(level)
            f.i(n)
            for (i in 0 until n) {
                val o = World.occluder(level, i)!!
                f.i(o.minTileX)
                f.i(o.maxTileX)
                f.i(o.minTileZ)
                f.i(o.maxTileZ)
                f.i(o.type)
                f.i(o.minX)
                f.i(o.maxX)
                f.i(o.minZ)
                f.i(o.maxZ)
                f.i(o.minY)
                f.i(o.maxY)
            }
            assertEquals("occluders level $level", golden["CBO\t$level"], f.hex())
        }
    }
}
