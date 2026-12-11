package rs.lostcity.client377.game.cache

import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Phase-1 acceptance ("cache on disk byte-identical to the web client's")
 * against a live `engine-377` world: [CacheStore] must apply the reference
 * validation semantics (`OnDemandWorker.validate`: `crc32(blob, 0, len-2)`
 * vs the versionlist table) and store served bytes verbatim, trailer
 * included — the same bytes the web client keeps in IndexedDB.
 */
class CacheStoreIntegrationTest {

    private val base = System.getenv("LC_TEST_URL") ?: "http://localhost:8888"

    private fun engineReachable(): Boolean =
        runCatching {
            Socket().use { it.connect(InetSocketAddress("localhost", 8888), 500) }
            true
        }.getOrDefault(false)

    private fun newStore(dir: File) = CacheStore(OkHttpClient.Builder().build(), base, dir)

    @Test
    fun storesBlobsAndReusesValidOnes() = runBlocking {
        assumeTrue("no local engine on 8888", engineReachable())
        val dir = File(System.getProperty("java.io.tmpdir"), "lc377-store-${System.nanoTime()}")
        val store = newStore(dir)
        try {
            val lists = store.bootstrap()
            assertTrue(lists.fileCount(0) > 0)
            assertTrue(lists.fileCount(3) > 0)

            // Map 0 is small and its versionlist crc is current — exercises
            // the full validate → reuse path.
            val payload = store.requestFile(3, 0)
            assertNotNull("map 3/0 should exist", payload)
            val disk = File(store.root, "files/3/0.dat")
            assertTrue("served blob should be on disk", disk.isFile)
            val stored = disk.readBytes()
            // Reference semantics: blob = [gzipped payload][version:2];
            // requestFile returns the GUNZIPped payload.
            assertArrayEquals(
                "payload must be the gunzipped blob body",
                java.util.zip.GZIPInputStream(
                    stored.copyOfRange(0, stored.size - 2).inputStream(),
                ).readBytes(),
                payload!!,
            )
            assertTrue("fresh store must pass reference validation", store.isValid(3, 0, stored))
            assertArrayEquals(payload, store.requestFile(3, 0)) // disk reuse

            // Model 0 exercises the lenient path (dev engines may carry
            // crc-skewed entries; reference behaviour is store-anyway +
            // re-fetch-next-load, never a hard failure).
            val model = store.requestFile(0, 0)
            assertNotNull(model)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun outOfRangeFilesRejected() = runBlocking {
        assumeTrue("no local engine on 8888", engineReachable())
        val dir = File(System.getProperty("java.io.tmpdir"), "lc377-store2-${System.nanoTime()}")
        val store = newStore(dir)
        try {
            store.bootstrap()
            // Out-of-table ids resolve "missing" (size-0 response) or fail —
            // either way never a fabricated payload.
            val result = runCatching { store.requestFile(0, 60000) }
            assertTrue(result.isFailure || result.getOrNull() == null)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun mastersExposeNamedJagFiles() = runBlocking {
        assumeTrue("no local engine on 8888", engineReachable())
        val dir = File(System.getProperty("java.io.tmpdir"), "lc377-store3-${System.nanoTime()}")
        val store = newStore(dir)
        try {
            store.bootstrap()
            val versionlist = store.jagFile("versionlist")
            assertNotNull(versionlist.read("model_crc"))
            assertTrue(store.jagFile("media").fileCount > 0)
        } finally {
            store.close()
            dir.deleteRecursively()
        }
    }
}
