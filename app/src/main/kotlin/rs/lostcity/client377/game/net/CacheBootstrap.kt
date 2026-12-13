package rs.lostcity.client377.game.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/**
 * Boot-pipeline equivalent of the 289 client's cache bootstrap:
 * `GET /crc` → per-category masters `GET /{name}{crc}` → `versionlist`
 * JagFile parsed into per-archive version/crc tables (Client.ts `getJagFile`
 * + `OnDemand` constructor, plan §4 order-1/2).
 */
object CacheBootstrap {

    data class Master(
        val name: String,
        val index: Int,
        val crc: Int,
        val jagFile: JagFile,
        val rawBytes: Int,
    )

    data class Versionlists(
        /** archive ids 0..3 = model, anim, midi, map. */
        val versions: List<IntArray>,
        val crcs: List<IntArray>,
        val modelUse: ByteArray?,
        /** TS `OnDemand.animFrameIndex.length`: total anim-frame ids (`anim_index`). */
        val animFrameCount: Int = 0,
    ) {
        fun fileCount(archive: Int): Int = versions[archive].size
        fun version(archive: Int, file: Int): Int = versions[archive][file]
        fun crc(archive: Int, file: Int): Int = crcs[archive][file]
    }

    class BootstrapException(message: String, cause: Throwable? = null) : Exception(message, cause)

    private val CATEGORY_NAMES = mapOf(
        1 to "title",
        2 to "config",
        3 to "interface",
        4 to "media",
        5 to "versionlist",
        6 to "textures",
        7 to "wordenc",
        8 to "sounds",
    )

    /** `GET /crc` — 10 big-endian ints: nine category CRCs + the table hash. */
    suspend fun fetchCrcs(http: OkHttpClient, base: String): IntArray = withContext(Dispatchers.IO) {
        val bytes = httpGet(http, "$base/crc")
        if (bytes.size < 40) throw BootstrapException("bad /crc response: ${bytes.size} bytes")
        val packet = Packet(bytes)
        IntArray(10) { packet.g4() }
    }

    /** `GET /{name}{crc}` with the crc equality check the web client applies. */
    suspend fun fetchMaster(
        http: OkHttpClient,
        base: String,
        name: String,
        index: Int,
        crc: Int,
        store: File? = null,
    ): Master = withContext(Dispatchers.IO) {
        store?.let { cached ->
            if (cached.isFile) {
                val bytes = cached.readBytes()
                if (Packet.getcrc(bytes) == crc) {
                    return@withContext Master(name, index, crc, JagFile(bytes), bytes.size)
                }
            }
        }

        val bytes = httpGet(http, "$base/$name$crc")
        val checksum = Packet.getcrc(bytes)
        if (checksum != crc) {
            throw BootstrapException("$name: checksum $checksum != expected $crc")
        }
        store?.let { rs.lostcity.client377.game.cache.writeAtomic(it, bytes) }
        Master(name, index, crc, JagFile(bytes), bytes.size)
    }

    suspend fun fetchAllMasters(
        http: OkHttpClient,
        base: String,
        crcs: IntArray,
        storeDir: File? = null,
        onProgress: (Master) -> Unit = {},
    ): Map<Int, Master> = withContext(Dispatchers.IO) {
        val out = LinkedHashMap<Int, Master>()
        for ((index, name) in CATEGORY_NAMES) {
            val master = fetchMaster(http, base, name, index, crcs[index], storeDir?.resolve("master-$name.bin"))
            out[index] = master
            onProgress(master)
        }
        out
    }

    /** `OnDemand` constructor tables from the versionlist jag. */
    fun parseVersionlists(versionlist: JagFile): Versionlists {
        val versions = ArrayList<IntArray>(4)
        val crcs = ArrayList<IntArray>(4)

        for (name in listOf("model_version", "anim_version", "midi_version", "map_version")) {
            val data = versionlist.read(name) ?: throw BootstrapException("versionlist missing $name")
            val packet = Packet(data)
            versions += IntArray(data.size / 2) { packet.g2() }
        }
        for (name in listOf("model_crc", "anim_crc", "midi_crc", "map_crc")) {
            val data = versionlist.read(name) ?: throw BootstrapException("versionlist missing $name")
            val packet = Packet(data)
            crcs += IntArray(data.size / 4) { packet.g4() }
        }

        val modelUse = versionlist.read("model_index")?.let { use ->
            val count = versions[0].size
            if (use.size == count) use else use.copyOf(count)
        }

        // TS `OnDemand.animFrameIndex` (anim_index, g2 per anim frame): the
        // TOTAL anim-frame id space — one archive-1 file defines many frames,
        // so `AnimFrame.list` must be sized by this, not by the file count.
        val animFrameCount = (versionlist.read("anim_index")?.size ?: 0) / 2

        return Versionlists(versions, crcs, modelUse, animFrameCount)
    }

    private suspend fun httpGet(http: OkHttpClient, url: String): ByteArray =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(url).get().build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw BootstrapException("GET $url -> HTTP ${response.code}")
                }
                response.body?.bytes() ?: throw BootstrapException("GET $url -> empty body")
            }
        }
}
