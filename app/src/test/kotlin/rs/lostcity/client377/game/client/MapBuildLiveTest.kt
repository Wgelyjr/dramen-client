package rs.lostcity.client377.game.client

import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.dash3d.Model
import rs.lostcity.client377.game.net.CacheBootstrap

/**
 * Live end-to-end check of the v0.15 map pipeline: fetch the versionlist
 * `map_index`, pull the Lumbridge squares through the world-WebSocket
 * on-demand route and build them — the fetched blobs must equal the
 * `testdata/mapfiles/` fixtures byte for byte, and the build counters must
 * match what the TS reference produces for the same squares
 * (capture-clientbuild.ts debug run). Gated on `LC377_LIVE=host:port`.
 */
class MapBuildLiveTest {

    @Test
    fun lumbridgeLiveFetchAndBuild() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)
        val base = "http://$host"
        val http = OkHttpClient()

        val testdata = testdataDir()
        val jag = rs.lostcity.client377.game.io.JagFile(File(testdata, "config/config.jag").readBytes())
        rs.lostcity.client377.game.config.SeqType.init(jag)
        rs.lostcity.client377.game.config.LocType.init(jag)
        rs.lostcity.client377.game.config.FloType.init(jag)
        rs.lostcity.client377.game.dash3d.Pix3D.initColourTable(1.0)
        rs.lostcity.client377.game.dash3d.Pix3D.textures = arrayOfNulls(50)
        rs.lostcity.client377.game.dash3d.Pix3D.texAverage = IntArray(50)
        rs.lostcity.client377.game.dash3d.Pix3D.texPal = arrayOfNulls(50)
        rs.lostcity.client377.game.dash3d.Pix3D.numTextures = 0

        // 1) the fetched blob equals the stored fixture → the golden parity
        //    test transitively covers the live fetch path
        val crcs = CacheBootstrap.fetchCrcs(http, base)
        val master = CacheBootstrap.fetchMaster(http, base, "versionlist", 5, crcs[5], null)
        val lists = CacheBootstrap.parseVersionlists(master.jagFile)
        val mapIndex = LiveMapBuild.parseMapIndex(master.jagFile.read("map_index")!!)
        val (landFile, _) = mapIndex[(47 shl 8) + 47] ?: error("square 47/47 missing")
        val client = rs.lostcity.client377.game.net.OnDemandClient(http, "ws://$host")
        client.connect()
        val raw = client.request(3, landFile)
        client.close()
        assertArrayEquals(
            "live land-47-47 blob",
            File(testdata, "mapfiles/land-47-47.bin").readBytes(),
            LiveMapBuild.decodeBlob(raw!!),
        )

        // 2) full centre build (same order/counters as the TS reference),
        //    plus the on-device 3D preview (perspective renderAll frame with
        //    the loc models this build loaded)
        var scenePixels: IntArray? = null
        val result = LiveMapBuild.fetchAndBuild(http, base, "ws://$host", 386, 388, sceneOut = { scenePixels = it })
        assertEquals("squares", 9, result.squares)
        assertEquals("tiles", 13724, result.tiles) // highmem build (TS default mode): +ground decor & ForceHighDetail locs
        // converged pass has real loc models: the sprite layer fills with
        // them (model-less golden 11 → model-present live 1509), the rest of
        // the world state is model-independent
        assertEquals("sprites (loc models attached)", 2597, result.sprites) // highmem build
        assertEquals("collision tiles", 10751, result.collisionTiles) // highmem build
        assertEquals("occluders", 219, result.occluders) // highmem build
        // fetchAndBuild iterates: pass 1 (model-less) needs the golden 140
        // (pinned offline + by ClientBuildParityTest); the final converged
        // pass must resolve every revealed model from real blobs
        assertEquals("final pass fully resolved", 0, result.modelsRequested)
        org.junit.Assert.assertTrue("real models loaded: ${result.modelsLoaded}", result.modelsLoaded >= 100)

        // 3) the model-present 3D preview actually drew a frame (not black):
        //    ground alone fills most of the 512x334 viewport, so a large
        //    non-zero pixel count proves renderAll ran on the live world
        val scene = scenePixels
        org.junit.Assert.assertNotNull("scene preview produced", scene)
        val lit = scene!!.count { it != 0 }
        org.junit.Assert.assertTrue("scene preview drew content: $lit", lit > 100_000)
    }

    /**
     * Offline convergence-protocol check of the model reveal loop:
     * a model-less build requests the golden 140; resolving ids (fixtures
     * where present — the v0.12 sample has no Lumbridge overlap, so mostly
     * empty meta) and rebuilding must settle to zero requests in bounded
     * passes with the tile count unchanged (the same loop the live card runs).
     * The real loaded-model chain is exercised by [lumbridgeLiveFetchAndBuild].
     */
    @Test
    fun lumbridgeBuildWithCachedModels() {
        val testdata = testdataDir()
        val models = File(testdata, "models")
        Assume.assumeTrue("model fixtures missing at $models", models.isDirectory)

        val jag = rs.lostcity.client377.game.io.JagFile(File(testdata, "config/config.jag").readBytes())
        rs.lostcity.client377.game.config.SeqType.init(jag)
        rs.lostcity.client377.game.config.LocType.init(jag)
        rs.lostcity.client377.game.config.FloType.init(jag)
        rs.lostcity.client377.game.dash3d.Pix3D.initColourTable(1.0)

        val mapfiles = File(testdata, "mapfiles")
        val land = HashMap<Pair<Int, Int>, ByteArray>()
        val loc = HashMap<Pair<Int, Int>, ByteArray>()
        for (x in 47..49) {
            for (z in 47..49) {
                land[x to z] = File(mapfiles, "land-$x-$z.bin").readBytes()
                loc[x to z] = File(mapfiles, "loc-$x-$z.bin").readBytes()
            }
        }

        val needed = sortedSetOf<Int>()
        LiveMapBuild.runBuild(land, loc, 386, 388, requestedModelsOut = needed)
        assertEquals("233 models requested (highmem build)", 233, needed.size)

        var cached = 0

        // unpack through the real decode path, iterating like the live flow:
        // animated locs reveal their sequence models only once base models
        // exist; absent fixtures unpack to empty meta like TS `unpack(id, null)`
        Model.meta = arrayOfNulls(70000)
        val seen = sortedSetOf<Int>()
        val requestedHere = sortedSetOf<Int>()
        var passes = 0
        var second = LiveMapBuild.runBuild(land, loc, 386, 388, resetModelMeta = false, requestedModelsOut = requestedHere)
        while (requestedHere.any { it !in seen }) {
            requestedHere.filter { it !in seen }.forEach { id ->
                val f = File(models, "$id.bin")
                Model.unpack(id, if (f.isFile) f.readBytes() else null)
                if (f.isFile) cached++
                seen += id
            }
            requestedHere.clear()
            second = LiveMapBuild.runBuild(land, loc, 386, 388, resetModelMeta = false, requestedModelsOut = requestedHere)
            passes++
        }
        assertEquals("all revealed models resolved from fixtures/empty meta", 0, second.modelsRequested)
        assertEquals("tiles unchanged by model state", 13724, second.tiles)
        org.junit.Assert.assertTrue("reveal loop settled in $passes passes (<= ${LiveMapBuild.maxPassesForTest})", passes <= LiveMapBuild.maxPassesForTest)
    }

    @Test
    fun topDownRasterIsDeterministic() {
        val testdata = testdataDir()
        val jag = rs.lostcity.client377.game.io.JagFile(File(testdata, "config/config.jag").readBytes())
        rs.lostcity.client377.game.config.SeqType.init(jag)
        rs.lostcity.client377.game.config.LocType.init(jag)
        rs.lostcity.client377.game.config.FloType.init(jag)
        rs.lostcity.client377.game.dash3d.Pix3D.initColourTable(1.0)

        val mapfiles = File(testdata, "mapfiles")
        val land = HashMap<Pair<Int, Int>, ByteArray>()
        val loc = HashMap<Pair<Int, Int>, ByteArray>()
        for (x in 47..49) {
            for (z in 47..49) {
                land[x to z] = File(mapfiles, "land-$x-$z.bin").readBytes()
                loc[x to z] = File(mapfiles, "loc-$x-$z.bin").readBytes()
            }
        }

        fun rasterHash(build: rs.lostcity.client377.game.client.ClientBuild, mapl: Array<Array<ByteArray>>): Long {
            var h = 2166136261L
            for (p in MapRaster.render(build, mapl, 104)) {
                h = (h xor (p.toLong() and 0xff)) * 0x01000193L
            }
            return h
        }
        var hash1 = 0L
        LiveMapBuild.runBuild(land, loc, 386, 388, onBuilt = { build, mapl -> hash1 = rasterHash(build, mapl) })
        var hash2 = 0L
        LiveMapBuild.runBuild(land, loc, 386, 388, onBuilt = { build, mapl -> hash2 = rasterHash(build, mapl) })
        org.junit.Assert.assertNotEquals("raster has content", 2166136261, hash1)
        assertEquals("raster deterministic across builds", hash1, hash2)
    }

    private fun testdataDir(): File {
        var dir = File(System.getProperty("user.dir"))
        while (!File(dir, "testdata/mapfiles").isDirectory) {
            dir = requireNotNull(dir.parentFile) { "testdata not found" }
        }
        return File(dir, "testdata")
    }
}
