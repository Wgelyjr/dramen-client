package rs.lostcity.client377.game.net

import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.io.Decompress
import rs.lostcity.client377.game.io.Packet

/**
 * One-time fixture fetch (not a parity test): downloads real land/loc map
 * squares around Lumbridge through the on-demand client and stores the
 * decompressed bytes in `testdata/mapfiles/` for the ClientBuild golden
 * (v0.14). Gated on `LC377_FETCH=host:port`.
 */
class FetchMapFixturesTest {

    @Test
    fun fetch() = runBlocking {
        val host = System.getenv("LC377_FETCH")
        Assume.assumeNotNull(host)
        val base = "http://$host"
        val outDir = generateSequence(File(System.getProperty("user.dir")!!)) { it.parentFile }
            .map { File(it, "testdata/mapfiles") }
            .firstOrNull { it.isDirectory }
            ?: File(System.getProperty("user.dir")!!, "testdata/mapfiles").also { it.mkdirs() }
        outDir.mkdirs()

        val http = OkHttpClient()
        val crcs = CacheBootstrap.fetchCrcs(http, base)
        val master = CacheBootstrap.fetchMaster(http, base, "versionlist", 5, crcs[5], null)
        val lists = CacheBootstrap.parseVersionlists(master.jagFile)

        // OnDemand constructor map_index table: (x<<8)+z, landFile, locFile, free
        val mapIndexBytes = master.jagFile.read("map_index") ?: error("no map_index")
        val pkt = Packet(mapIndexBytes)
        val count = mapIndexBytes.size / 7
        val squares = HashMap<Int, Pair<Int, Int>>()
        for (i in 0 until count) {
            val mapIndex = pkt.g2()
            val land = pkt.g2()
            val loc = pkt.g2()
            pkt.g1() // free
            squares[mapIndex] = land to loc
        }

        val client = OnDemandClient(http, "ws://$host")
        client.connect()
        var saved = 0
        for (x in 47..49) {
            for (z in 47..49) {
                val files = squares[(x shl 8) + z] ?: continue
                for ((kind, file) in listOf("land" to files.first, "loc" to files.second)) {
                    if (file == 0 || lists.version(3, file) == 0) {
                        continue
                    }
                    val raw = client.request(3, file) ?: continue
                    val compressed = raw.copyOfRange(0, raw.size - 2)
                    // gzip ISIZE trailer (little-endian, last 4 bytes before the 2-byte crc trailer)
                    val n = compressed.size
                    val expected = (compressed[n - 4].toInt() and 0xff) or
                        ((compressed[n - 3].toInt() and 0xff) shl 8) or
                        ((compressed[n - 2].toInt() and 0xff) shl 16) or
                        ((compressed[n - 1].toInt() and 0xff) shl 24)
                    val data = Decompress.gzip(compressed, expected)
                    File(outDir, "$kind-$x-$z.bin").writeBytes(data)
                    println("fetched $kind-$x-$z.bin ${data.size} bytes (file $file)")
                    saved++
                }
            }
        }
        client.close()
        println("saved $saved map fixtures to $outDir")
        check(saved >= 10) { "expected >=10 fixtures, got $saved" }
    }
}
