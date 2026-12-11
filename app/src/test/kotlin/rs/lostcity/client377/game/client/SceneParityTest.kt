package rs.lostcity.client377.game.client

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import rs.lostcity.client377.game.config.FloType
import rs.lostcity.client377.game.config.LocType
import rs.lostcity.client377.game.config.SeqType
import rs.lostcity.client377.game.dash3d.BuildArea
import rs.lostcity.client377.game.dash3d.CollisionMap
import rs.lostcity.client377.game.dash3d.Model
import rs.lostcity.client377.game.dash3d.OnDemandProvider
import rs.lostcity.client377.game.dash3d.Pix3D
import rs.lostcity.client377.game.dash3d.World
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.graphics.Pix2D

/**
 * Golden parity for the ported `World.renderAll` scene renderer (v0.17):
 * replays the exact frame captured by `webclient289/scripts/capture-scene.ts`
 * (model-less Lumbridge 3×3, 512x334 viewport, fixed camera: eye tile 52,
 * maxLevel 3, yaw 0, pitch 128) and pins the
 * full pixel buffer with FNV-1a plus the non-zero pixel count. Keep the
 * harness constants in sync with the capture script.
 */
class SceneParityTest {

    @Test
    fun renderAllMatchesTypeScriptPixelForPixel() {
        val testdata = testdataDir()
        val mapfiles = File(testdata, "mapfiles")

        // harness constants (capture-scene.ts)
        val size = BuildArea.SIZE
        val levels = BuildArea.LEVELS
        val originX = (386 - 6) * 8
        val originZ = (388 - 6) * 8
        val viewW = 512
        val viewH = 334
        val eyeTile = 52
        val eyeHeight = 50
        val maxLevel = 3
        val camYaw = 0
        val camPitch = 128

        val jag = JagFile(File(testdata, "config/config.jag").readBytes())
        SeqType.init(jag)
        LocType.init(jag)
        FloType.init(jag)
        Pix3D.initColourTable(1.0)

        val pixels = IntArray(viewW * viewH)
        Pix2D.pixels = pixels
        Pix2D.width = viewW
        Pix2D.height = viewH
        Pix2D.setClipping(0, 0, viewW, viewH)
        Pix3D.setRenderClipping()

        // pin the lowmem render mode *before* building the world: loadLocations
        // and finishBuild branch on it (ForceHighDetail locs, ground decor).
        // Other suites flip these shared statics (live boot runs highmem) and
        // load the texture pack, and JUnit gives no ordering guarantee.
        World.lowMem = true
        ClientBuild.lowMem = true
        Pix3D.numTextures = 0
        Pix3D.texPal.fill(null)
        Pix3D.texAverage.fill(0)
        Pix3D.texelPool = null // golden renders flat: no texel pool (live boot allocates one)
        Pix3D.initColourTable(1.0) // this golden renders with the identity table
        ClientBuild.minusedlevel = 0

        // model-less: recording provider, fresh model meta + loc caches, no
        // textures loaded — mirrors the capture process exactly
        Model.meta = arrayOfNulls(0)
        Model.provider = object : OnDemandProvider {
            override fun requestModel(id: Int) {}
        }
        LocType.mc1.clear()
        LocType.mc2.clear()

        val groundh = Array(levels) { Array(size + 1) { IntArray(size + 1) } }
        val mapl = Array(levels) { Array(size) { ByteArray(size) } }
        val build = ClientBuild(size, size, groundh, mapl)
        val world = World(groundh, size, levels, size)
        val collision = Array<CollisionMap?>(levels) { CollisionMap() }

        world.fillBaseLevel(0)

        for (x in 47..49) {
            for (z in 47..49) {
                val xo = x * 64 - originX
                val zo = z * 64 - originZ
                build.loadGround(File(mapfiles, "land-$x-$z.bin").readBytes(), originX, originZ, xo, zo)
            }
        }
        for (x in 47..49) {
            for (z in 47..49) {
                val xo = x * 64 - originX
                val zo = z * 64 - originZ
                build.loadLocations(File(mapfiles, "loc-$x-$z.bin").readBytes(), xo, zo, world, collision)
            }
        }
        build.finishBuild(world, collision)

        val distance = IntArray(15)
        for (x in 0 until 15) {
            val angle = x * 32 + 128 + 15
            val offset = angle * 3 + 600
            val sin = Pix3D.sinTable[angle]
            distance[x] = (offset * sin) shr 16
        }
        World.resetVisCalc(distance, 500, 800, viewW, viewH)

        val camX = eyeTile * 128 + 64
        val camZ = eyeTile * 128 + 64
        val camY = groundh[0][eyeTile][eyeTile] - eyeHeight

        Pix2D.cls()
        world.renderAll(camX, camY, camZ, maxLevel, camYaw, camPitch)

        var h = -2128831035 // 2166136261 unsigned
        var nonZero = 0
        for (p in pixels) {
            h = (h xor (p and 0xff)) * 16777619
            h = (h xor ((p ushr 8) and 0xff)) * 16777619
            h = (h xor ((p ushr 16) and 0xff)) * 16777619
            h = (h xor ((p ushr 24) and 0xff)) * 16777619
            if (p != 0) nonZero++
        }
        val hash = h.toUInt().toString(16)

        val golden = File(mapfiles, "scene-golden.txt").readText().trim().split("\t")
        assertEquals("golden row", "SCN", golden[0])
        assertEquals("camera x", camX, golden[3].toInt())
        assertEquals("camera y", camY, golden[4].toInt())
        assertEquals("camera z", camZ, golden[5].toInt())
        assertEquals("non-zero pixels", golden[9].toLong(), nonZero.toLong())
        assertEquals("pixel buffer fnv-1a", golden[10], hash)
    }

    private fun testdataDir(): File {
        var dir = File(System.getProperty("user.dir"))
        while (!File(dir, "testdata/mapfiles").isDirectory) {
            dir = requireNotNull(dir.parentFile) { "testdata not found" }
        }
        return File(dir, "testdata")
    }
}
