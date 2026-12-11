package rs.lostcity.client377.game.client

import java.io.File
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
 * Deterministic offline test scene (v0.28.12 canvas-probe harness): the same
 * model-less Lumbridge 3×3 the [SceneParityTest] goldens replay, rebuilt in
 * memory with the camera fixed, exposed as "render a frame at any viewport
 * size". Pair with [CanvasProbe] to pin individual tiles / regions and to
 * drive the dynamic-viewport renderer without a server.
 *
 * Pins the lowmem flat-render mode like the goldens do — shared statics are
 * flipped by the live suites and JUnit gives no ordering guarantee.
 */
class OfflineScene(viewW: Int = ScenePreview.WIDTH, viewH: Int = ScenePreview.HEIGHT) {

    private val size = BuildArea.SIZE
    private val levels = BuildArea.LEVELS
    private val originX = (386 - 6) * 8
    private val originZ = (388 - 6) * 8

    val width = viewW
    val height = viewH

    private val world: World
    private val groundh: Array<Array<IntArray>>
    private lateinit var renderer: WorldRenderer

    /** Golden camera (capture-scene.ts): map-centre eye, classic tilt. */
    private val camX = EYE_TILE * 128 + 64
    private val camZ = EYE_TILE * 128 + 64
    private val camY: Int

    init {
        val testdata = testdataDir()
        val mapfiles = File(testdata, "mapfiles")
        val jag = JagFile(File(testdata, "config/config.jag").readBytes())
        SeqType.init(jag)
        LocType.init(jag)
        FloType.init(jag)

        Model.meta = arrayOfNulls(0)
        Model.provider = object : OnDemandProvider {
            override fun requestModel(id: Int) {}
        }
        LocType.mc1.clear()
        LocType.mc2.clear()

        World.lowMem = true
        ClientBuild.lowMem = true
        Pix3D.numTextures = 0
        Pix3D.texPal.fill(null)
        Pix3D.texAverage.fill(0)
        Pix3D.texelPool = null
        Pix3D.initColourTable(1.0)

        groundh = Array(levels) { Array(size + 1) { IntArray(size + 1) } }
        val mapl = Array(levels) { Array(size) { ByteArray(size) } }
        val build = ClientBuild(size, size, groundh, mapl)
        world = World(groundh, size, levels, size)
        val collision = Array<CollisionMap?>(levels) { CollisionMap() }
        ClientBuild.minusedlevel = 0
        world.fillBaseLevel(0)
        for (x in 47..49) {
            for (z in 47..49) {
                build.loadGround(
                    File(mapfiles, "land-$x-$z.bin").readBytes(),
                    originX, originZ, x * 64 - originX, z * 64 - originZ,
                )
            }
        }
        for (x in 47..49) {
            for (z in 47..49) {
                build.loadLocations(
                    File(mapfiles, "loc-$x-$z.bin").readBytes(),
                    x * 64 - originX, z * 64 - originZ, world, collision,
                )
            }
        }
        build.finishBuild(world, collision)
        camY = groundh[0][EYE_TILE][EYE_TILE] - EYE_HEIGHT
        // WorldRenderer.init arms Pix2D + resetVisCalc for this viewport
        renderer = WorldRenderer(viewW, viewH)
        Pix2D.setClipping(0, 0, viewW, viewH)
    }

    /** One opaque-ARGB frame at the fixed camera; fresh buffer per call. */
    fun frame(yaw: Int = 0, pitch: Int = 128): IntArray {
        val px = renderer.render(world, camX, camY, camZ, MAX_LEVEL, yaw, pitch)
        val out = px.copyOf()
        var i = 0
        while (i < out.size) {
            out[i] = out[i] or 0xff000000.toInt()
            i++
        }
        return out
    }

    companion object {
        const val EYE_TILE = 52
        const val EYE_HEIGHT = 50
        const val MAX_LEVEL = 3

        fun testdataDir(): File {
            var dir = File(System.getProperty("user.dir"))
            while (!File(dir, "testdata/mapfiles").isDirectory) {
                dir = requireNotNull(dir.parentFile) { "testdata not found" }
            }
            return File(dir, "testdata")
        }
    }
}
