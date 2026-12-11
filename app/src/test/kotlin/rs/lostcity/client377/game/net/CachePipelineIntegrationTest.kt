package rs.lostcity.client377.game.net

import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * End-to-end verification of the phase-1 cache pipeline against a real
 * `engine-377` world on `http://localhost:8888` (plan §7.3c spirit: run the
 * ported protocol against the reference server). Skipped when no world is
 * running locally.
 */
class CachePipelineIntegrationTest {

    private val base = System.getenv("LC_TEST_URL") ?: "http://localhost:8888"

    private fun engineReachable(): Boolean =
        runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("localhost", 8888), 500)
            }
            true
        }.getOrDefault(false)

    @Test
    fun fullBootstrapAgainstLiveWorld() = runBlocking {
        assumeTrue("no local engine on 8888", engineReachable())
        val http = OkHttpClient.Builder().build()

        val crcs = CacheBootstrap.fetchCrcs(http, base)
        assertEquals(10, crcs.size)

        val cacheDir = File(System.getProperty("java.io.tmpdir"), "lc377-itest-${System.nanoTime()}")
        val masters = CacheBootstrap.fetchAllMasters(http, base, crcs, cacheDir)
        assertEquals(8, masters.size)
        for ((index, master) in masters) {
            assertTrue("category $index has no files", master.jagFile.fileCount > 0)
        }

        val versionlists = CacheBootstrap.parseVersionlists(masters.getValue(5).jagFile)
        assertTrue(versionlists.fileCount(0) > 0) // models
        assertTrue(versionlists.fileCount(3) > 0) // maps

        val onDemand = OnDemandClient(http, rs.lostcity.client377.shell.net.WorldProbe.wsUrl("localhost:8888"))
        try {
            onDemand.connect()
            val blob = onDemand.request(0, 0)
            assertTrue("model 0/0 should exist", blob != null && blob.size > 6)
            val n = blob!!.size
            val version = ((blob[n - 2].toInt() and 0xff) shl 8) or (blob[n - 1].toInt() and 0xff)
            assertEquals(versionlists.version(0, 0), version)
        } finally {
            onDemand.close()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun cachedSecondRunUsesDisk() = runBlocking {
        assumeTrue("no local engine on 8888", engineReachable())
        val http = OkHttpClient.Builder().build()
        val crcs = CacheBootstrap.fetchCrcs(http, base)
        val cacheDir = File(System.getProperty("java.io.tmpdir"), "lc377-itest2-${System.nanoTime()}")
        try {
            val first = CacheBootstrap.fetchMaster(http, base, "wordenc", 7, crcs[7], File(cacheDir, "wordenc.bin"))
            assertTrue(File(cacheDir, "wordenc.bin").isFile)
            val second = CacheBootstrap.fetchMaster(http, base, "wordenc", 7, crcs[7], File(cacheDir, "wordenc.bin"))
            assertEquals(first.jagFile.fileCount, second.jagFile.fileCount)
        } finally {
            cacheDir.deleteRecursively()
        }
    }
}
