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
     * (`OnDemandWorker.ts`): the served blob is
     * `[gzipped payload][version:2]`; the complete blob is stored on disk,
     * reuse is gated by [isValid] (crc over the compressed bytes + trailing
     * version, web `validate()`), and the payload is GUNZIPped after
     * stripping the 2-byte trailer (`OnDemand.loop`: `gunzipSync(data
     * .subarray(0, data.length - 2))`). Returns the unpacked payload, or
     * `null` when the server reports the file missing.
     */
    suspend fun requestFile(archive: Int, file: Int): ByteArray? {
        bootstrap()
        val disk = File(filesDir(), "$archive/$file.dat")
        if (disk.isFile) {
            val stored = withContext(Dispatchers.IO) { disk.readBytes() }
            if (isValid(archive, file, stored)) {
                return gunzipPayload(archive, file, stored)
            }
        }

        val client = demand()
        val blob = client.request(archive, file) ?: return null
        if (blob.size < 2) throw CacheStoreException("short blob for $archive/$file")
        if (!isValid(archive, file, blob)) {
            throw CacheStoreException("server sent invalid blob for $archive/$file")
        }
        withContext(Dispatchers.IO) {
            disk.parentFile?.mkdirs()
            writeAtomic(disk, blob)
        }
        return gunzipPayload(archive, file, blob)
    }

    private fun gunzipPayload(archive: Int, file: Int, blob: ByteArray): ByteArray {
        val body = blob.copyOfRange(0, blob.size - 2)
        java.util.zip.GZIPInputStream(body.inputStream()).use { gz ->
            return gz.readBytes().also {
                if (it.isEmpty()) throw CacheStoreException("empty gunzip for $archive/$file")
            }
        }
    }

    /**
     * The web client's load-time validation (`OnDemandWorker.validate`):
     * `crc32(blob, 0, size-2) == versionlist crc` over the compressed
     * payload, plus the trailing 2-byte version against the versionlist.
     */
    fun isValid(archive: Int, file: Int, blob: ByteArray): Boolean {
        if (blob.size < 2) return false
        val lists = versionlists ?: return false
        val trailerPos = blob.size - 2
        val version = ((blob[trailerPos].toInt() and 0xff) shl 8) or (blob[trailerPos + 1].toInt() and 0xff)
        return version == lists.version(archive, file) && Packet.getcrc(blob, 0, trailerPos) == lists.crc(archive, file)
    }

    private suspend fun demand(): OnDemandClient = mutex.withLock {
        onDemand?.let { return it }
        // wsUrl() honors the baseUrl scheme (wss for https entries); the port
        // is always explicit in baseUrl.
        val client = OnDemandClient(http, WorldProbe.wsUrl(baseUrl))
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

/**
 * Atomic cache write: the process being killed (force-stop, OOM) halfway
 * through `writeBytes` used to leave a truncated `map3-*.dat`/jag file that
 * the next login happily read — poisoned tiles, picking misses and black map
 * bands that only `pm clear` could undo (device forensics 2026-12-13).
 * Temp-file + rename never exposes a partial file.
 */
fun writeAtomic(file: java.io.File, bytes: ByteArray) {
    file.parentFile?.mkdirs()
    val tmp = java.io.File(file.parentFile, file.name + ".tmp")
    try {
        java.io.FileOutputStream(tmp).use { it.write(bytes) }
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) throw java.io.IOException("cache rename failed: ${file.name}")
        }
    } catch (e: Throwable) {
        runCatching { tmp.delete() }
        throw e
    }
}
