package rs.lostcity.client377.game.client

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assume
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
import rs.lostcity.client377.game.graphics.Pix2D
import rs.lostcity.client377.game.io.JagFile

/**
 * Golden parity for the model-present `World.renderAll` frame (v0.19): unpacks
 * the real Lumbridge loc models (fetched by [ModelArchiveCapture] into
 * `testdata/models-live/`), rebuilds the same 3×3 world so loc walls/decor/
 * sprites render, and pins the pixel buffer against
 * `testdata/mapfiles/scene-models-golden.txt` (from `capture-scene.ts` models
 * mode). Skips when the model blobs are absent.
 *
 * NOTE (v0.28.12): this golden renders through process-global renderer state
 * (Pix3D/World/Model statics). The explicit pins inside are necessary but NOT
 * sufficient — a live-boot suite in the same JVM leaks state past every pin —
 * so `app/build.gradle.kts` runs unit tests with `forkEvery = 1`, one fresh
 * JVM per test class. Keep pixel goldens free of cross-class state.
 */
class SceneModelsParityTest {

    @Test
    fun renderAllWithModelsMatchesTypeScript() {
        val testdata = testdataDir()
        val mapfiles = File(testdata, "mapfiles")
        val modelsLive = File(testdata, "models-live")
        val blobs = modelsLive.listFiles { f -> f.name.endsWith(".bin") }?.toList().orEmpty()
        Assume.assumeTrue("models-live blobs missing (run ModelArchiveCapture with LC377_FETCH)", blobs.isNotEmpty())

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

        // pin the lowmem FLAT render mode *before* unpacking models — these
        // goldens were captured with no texture pack and the identity colour
        // table, and `Model.unpack` bakes texture/lighting decisions from the
        // live statics. Other suites flip them (live boot runs highmem, colour
        // table 0.8, texel pools, textures), and JUnit gives no ordering
        // guarantee.
        World.lowMem = true
        ClientBuild.lowMem = true
        Pix3D.numTextures = 0
        Pix3D.texPal.fill(null)
        Pix3D.texAverage.fill(0)
        Pix3D.texelPool = null // golden renders flat: no texel pool (live boot allocates one)
        Pix3D.initColourTable(1.0) // this golden renders with the identity table

        val pixels = IntArray(viewW * viewH)
        Pix2D.pixels = pixels
        Pix2D.width = viewW
        Pix2D.height = viewH
        Pix2D.setClipping(0, 0, viewW, viewH)
        Pix3D.setRenderClipping()

        // unpack the real loc models, fresh caches, recording provider (matches
        // the capture's model-present pass)
        Model.meta = arrayOfNulls(70000)
        Model.provider = object : OnDemandProvider {
            override fun requestModel(id: Int) {}
        }
        LocType.mc1.clear()
        LocType.mc2.clear()
        for (blob in blobs) {
            Model.unpack(blob.name.removeSuffix(".bin").toInt(), blob.readBytes())
        }

        val groundh = Array(levels) { Array(size + 1) { IntArray(size + 1) } }
        val mapl = Array(levels) { Array(size) { ByteArray(size) } }
        val build = ClientBuild(size, size, groundh, mapl)
        val world = World(groundh, size, levels, size)
        val collision = Array<CollisionMap?>(levels) { CollisionMap() }

        ClientBuild.minusedlevel = 0
        world.fillBaseLevel(0)

        for (x in 47..49) {
            for (z in 47..49) {
                build.loadGround(File(mapfiles, "land-$x-$z.bin").readBytes(), originX, originZ, x * 64 - originX, z * 64 - originZ)
            }
        }
        for (x in 47..49) {
            for (z in 47..49) {
                build.loadLocations(File(mapfiles, "loc-$x-$z.bin").readBytes(), x * 64 - originX, z * 64 - originZ, world, collision)
            }
        }
        build.finishBuild(world, collision)

        val distance = IntArray(15)
        for (x in 0 until 15) {
            val angle = x * 32 + 128 + 15
            distance[x] = ((angle * 3 + 600) * Pix3D.sinTable[angle]) shr 16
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

        val golden = File(mapfiles, "scene-models-golden.txt").readText().trim().split("\t")
        assertEquals("golden row", "SCN", golden[0])
        assertEquals("camera y", camY, golden[4].toInt())
        assertEquals("model count", blobs.size, golden[11].toInt())
        assertEquals("non-zero pixels", golden[9].toLong(), nonZero.toLong())
        assertEquals("model-present pixel buffer fnv-1a", golden[10], hash)
    }

    private fun testdataDir(): File {
        var dir = File(System.getProperty("user.dir"))
        while (!File(dir, "testdata/mapfiles").isDirectory) {
            dir = requireNotNull(dir.parentFile) { "testdata not found" }
        }
        return File(dir, "testdata")
    }
}
