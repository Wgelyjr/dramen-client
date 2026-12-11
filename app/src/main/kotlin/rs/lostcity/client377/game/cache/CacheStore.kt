package rs.lostcity.client377.game.cache

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet
import rs.lostcity.client377.game.net.CacheBootstrap
import rs.lostcity.client377.game.net.OnDemandClient
import rs.lostcity.client377.shell.net.WorldProbe

/**
 * Phase-1 cache store: keeps the eight Jag32 masters and on-demand files
 * (models/anims/midi/maps) on disk, crc-checked against the versionlist
 * before being kept (plan §8 phase 1 acceptance: "cache on disk
 * byte-identical to web client's" — the same crc/version validation the web
 * client's IndexedDB store applies, verified by test against the live
 * engine).
 */
class CacheStore(
    private val http: OkHttpClient,
    private val baseUrl: String,
    val root: File,
) {

    class CacheStoreException(message: String) : Exception(message)

    enum class Stage { IDLE, MASTERS, ONDEMAND, READY, FAILED }

    data class Status(
        val stage: Stage = Stage.IDLE,
        val progress: List<String> = emptyList(),
        val versionlists: CacheBootstrap.Versionlists? = null,
        val error: String? = null,
    )

    val status = MutableStateFlow(Status())

    private val mutex = Mutex()
    private var bootstrapped = false
    private var masters: Map<Int, CacheBootstrap.Master> = emptyMap()
    private var versionlists: CacheBootstrap.Versionlists? = null
    private var onDemand: OnDemandClient? = null

    private val categoryNames = listOf(
        1 to "title",
        2 to "config",
        3 to "interface",
        4 to "media",
        5 to "versionlist",
        6 to "textures",
        7 to "wordenc",
        8 to "sounds",
    )

    private fun mastersDir() = File(root, "masters").apply { mkdirs() }
    private fun filesDir() = File(root, "files").apply { mkdirs() }

    /** Download/verify all masters; parse versionlist tables. Idempotent. */
    suspend fun bootstrap(): CacheBootstrap.Versionlists = mutex.withLock {
        versionlists?.let { return@withLock it }
        status.value = Status(stage = Stage.MASTERS, progress = listOf("crc table…"))
        val crcs = CacheBootstrap.fetchCrcs(http, baseUrl)
        val loaded = LinkedHashMap<Int, CacheBootstrap.Master>()
        for ((index, name) in categoryNames) {
            val master = CacheBootstrap.fetchMaster(
                http, baseUrl, name, index, crcs[index],
                File(mastersDir(), "master-$name-$index.bin"),
            )
            loaded[index] = master
            status.value = status.value.copy(
                progress = status.value.progress + "$name: ${master.jagFile.fileCount} files, ${master.rawBytes / 1024} KB",
            )
        }
        masters = loaded
        val lists = CacheBootstrap.parseVersionlists(loaded.getValue(5).jagFile)
        versionlists = lists
        status.value = Status(
            stage = Stage.ONDEMAND,
            progress = status.value.progress +
                "versionlists: models=${lists.fileCount(0)} anims=${lists.fileCount(1)} " +
                "midi=${lists.fileCount(2)} maps=${lists.fileCount(3)}",
            versionlists = lists,
        )
        bootstrapped = true
        lists
    }

    suspend fun jagFile(name: String): JagFile {
        bootstrap()
        val index = categoryNames.firstOrNull { it.second == name }?.first
            ?: throw CacheStoreException("unknown category $name")
        return masters.getValue(index).jagFile
    }

    /**
     * On-demand file, exactly mirroring the reference worker
     * (`OnDemandWorker.ts`): the complete served blob — payload +
     * `[crc:4][version:2]` trailer — is stored on disk unverified after a
     * fetch (`write(this.db, …)`), and reuse from disk is gated by
     * [isValid] — the same `getcrc(src, 0, length-2)` check the web client
     * runs on load (`validate()`). Returns the payload without the trailer,
     * or `null` when the server reports the file missing.
     */
    suspend fun requestFile(archive: Int, file: Int): ByteArray? {
        bootstrap()
        val disk = File(filesDir(), "$archive/$file.dat")
        if (disk.isFile) {
            val stored = withContext(Dispatchers.IO) { disk.readBytes() }
            if (isValid(archive, file, stored) && stored.size >= 6) {
                return stored.copyOfRange(0, stored.size - 6)
            }
        }

        val client = demand()
        val blob = client.request(archive, file) ?: return null
        if (blob.size < 6) throw CacheStoreException("short blob for $archive/$file")
        withContext(Dispatchers.IO) {
            disk.parentFile?.mkdirs()
            disk.writeBytes(blob)
        }
        return blob.copyOfRange(0, blob.size - 6)
    }

    /**
     * The web client's load-time validation:
     * `crc32(blob, 0, blob.size - 2) == versionlist crc` — the crc covers
     * the payload *plus* the 4 crc bytes, exactly as
     * `OnDemandWorker.validate` / `packClientVersionList` compute it.
     */
    fun isValid(archive: Int, file: Int, blob: ByteArray): Boolean {
        if (blob.size < 2) return false
        val expected = versionlists?.crc(archive, file) ?: return false
        return Packet.getcrc(blob, 0, blob.size - 2) == expected
    }

    private suspend fun demand(): OnDemandClient = mutex.withLock {
        onDemand?.let { return it }
        val host = baseUrl.removePrefix("http://").removePrefix("https://").substringBefore('/')
        val client = OnDemandClient(http, WorldProbe.wsUrl(host))
        client.connect()
        onDemand = client
        status.value = status.value.copy(stage = Stage.ONDEMAND, error = null)
        client
    }

    /** Disk usage summary for the status UI. */
    suspend fun diskStats(): Pair<Int, Long> = withContext(Dispatchers.IO) {
        var files = 0
        var bytes = 0L
        root.walkTopDown().filter { it.isFile }.forEach {
            files++
            bytes += it.length()
        }
        files to bytes
    }

    /** The crc-validity of the blob currently on disk for this file. */
    fun storedValid(archive: Int, file: Int): Boolean =
        File(filesDir(), "$archive/$file.dat").takeIf { it.isFile }
            ?.let { isValid(archive, file, it.readBytes()) } == true

    fun close() {
        onDemand?.close()
        onDemand = null
    }
}
