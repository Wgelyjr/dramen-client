package rs.lostcity.client377.game.client

import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.net.CacheBootstrap
import rs.lostcity.client377.game.net.OnDemandClient

/**
 * Fetch-gated capture of the real Lumbridge loc-model blobs (v0.19): pulls the
 * 140 archive-0 models a model-less build requests (the CBM set, listed by
 * `webclient289/scripts/capture-modelids.ts` → `testdata/models-live/ids.json`)
 * from a live engine and writes each present blob to
 * `testdata/models-live/<id>.bin`, so `capture-scene.ts` (models mode) and
 * `SceneModelsParityTest` can rebuild the *model-present* world with the same
 * geometry on both sides — no live engine needed for the parity test itself.
 * Gated on `LC377_FETCH=host:port`.
 */
class ModelArchiveCapture {

    @Test
    fun fetchLumbridgeModels() = runBlocking {
        val host = System.getenv("LC377_FETCH")
        Assume.assumeNotNull(host)
        val base = "http://$host"
        val http = OkHttpClient()
        val out = File(testdataDir(), "models-live")
        val ids = File(out, "ids.json").readText()
            .trim().removeSurrounding("[", "]").split(',')
            .mapNotNull { it.trim().toIntOrNull() }

        val crcs = CacheBootstrap.fetchCrcs(http, base)
        val master = CacheBootstrap.fetchMaster(http, base, "versionlist", 5, crcs[5], null)
        val lists = CacheBootstrap.parseVersionlists(master.jagFile)
        val client = OnDemandClient(http, "ws://$host")
        client.connect()
        var wrote = 0
        try {
            for (id in ids) {
                if (lists.version(0, id) == 0) continue
                val blob = client.request(0, id) ?: continue
                File(out, "$id.bin").writeBytes(LiveMapBuild.decodeBlob(blob))
                wrote++
            }
        } finally {
            client.close()
        }
        println("fetched $wrote / ${ids.size} lumbridge models -> $out")
        org.junit.Assert.assertTrue("fetched some models ($wrote)", wrote > 100)
    }

    private fun testdataDir(): File {
        var dir = File(System.getProperty("user.dir"))
        while (!File(dir, "testdata/mapfiles").isDirectory) {
            dir = requireNotNull(dir.parentFile) { "testdata not found" }
        }
        return File(dir, "testdata")
    }
}
