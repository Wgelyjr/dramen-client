package rs.lostcity.client377.game.client

import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import rs.lostcity.client377.game.config.FloType
import rs.lostcity.client377.game.config.LocType
import rs.lostcity.client377.game.config.NpcType
import rs.lostcity.client377.game.config.SeqType
import rs.lostcity.client377.game.dash3d.AnimFrame
import rs.lostcity.client377.game.dash3d.BuildArea
import rs.lostcity.client377.game.dash3d.CollisionMap
import rs.lostcity.client377.game.dash3d.Model
import rs.lostcity.client377.game.dash3d.OnDemandProvider
import rs.lostcity.client377.game.dash3d.Pix3D
import rs.lostcity.client377.game.dash3d.World
import rs.lostcity.client377.game.io.Decompress
import rs.lostcity.client377.game.io.Packet
import rs.lostcity.client377.game.net.CacheBootstrap
import rs.lostcity.client377.game.net.OnDemandClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Aggregate counters produced by [LiveMapBuild.runBuild] (UI/test diagnostics). */
data class LiveBuildResult(
    val squares: Int,
    val tiles: Int,
    val sprites: Int,
    val collisionTiles: Int,
    val occluders: Int,
    val modelsRequested: Int = 0,
    val modelsLoaded: Int = 0,
    val animsLoaded: Int = 0,
    /** versionlist tables (file counts/versions) for the live model fetcher. */
    val lists: CacheBootstrap.Versionlists? = null,
    /** the map-build buffers, kept for dynamic zone loc changes (TS `mapBuild`). */
    val build: ClientBuild? = null,
)

/**
 * End-to-end live zone build over the v0.14 [ClientBuild] core: pulls the
 * `map_index` table from the versionlist master, fetches the 3×3 (or wider)
 * land/loc squares around a centre zone through the world-WebSocket on-demand
 * route and runs the same build the TS reference performs in
 * `Client.mapBuild`. Also the on-device smoke path for the map pipeline
 * before scene rendering lands.
 */
object LiveMapBuild {

    /** Fetch-until-settled cap for the model reveal loop (animated loc chains). */
    private const val MAX_MODEL_PASSES = 5

    /** Same cap, visible to tests. */
    val maxPassesForTest: Int get() = MAX_MODEL_PASSES

    /**
     * OnDemand constructor `map_index` table: 7-byte entries
     * `(x<<8)+z, landFile, locFile, free` → square key to (land, loc) files.
     */
    fun parseMapIndex(bytes: ByteArray): Map<Int, Pair<Int, Int>> {
        val pkt = Packet(bytes)
        val out = HashMap<Int, Pair<Int, Int>>()
        for (i in 0 until bytes.size / 7) {
            val mapIndex = pkt.g2()
            val land = pkt.g2()
            val loc = pkt.g2()
            pkt.g1() // free
            out[mapIndex] = land to loc
        }
        return out
    }

    /**
     * On-demand response blob → map file bytes: strip the 2-byte engine
     * trailer and gunzip using the ISIZE little-endian field from gzip's
     * own trailer (verified against `testdata/mapfiles/` fixtures).
     */
    fun decodeBlob(raw: ByteArray): ByteArray {
        val compressed = raw.copyOfRange(0, raw.size - 2)
        val n = compressed.size
        val expected = (compressed[n - 4].toInt() and 0xff) or
            ((compressed[n - 3].toInt() and 0xff) shl 8) or
            ((compressed[n - 2].toInt() and 0xff) shl 16) or
            ((compressed[n - 1].toInt() and 0xff) shl 24)
        return Decompress.gzip(compressed, expected)
    }

    /** TS `Client` region loops: `(centre ± 6) / 8` bounds, truncating. */
    fun squareRange(centreZone: Int): IntRange = ((centreZone - 6) / 8)..((centreZone + 6) / 8)

    /**
     * Pure build over already-fetched squares (keys are 64-tile square
     * coords). Mirrors `Client.mapBuild` order: all land squares first
     * (x outer, z inner), then locations, then `finishBuild`.
     */
    fun runBuild(
        land: Map<Pair<Int, Int>, ByteArray>,
        loc: Map<Pair<Int, Int>, ByteArray>,
        centreZoneX: Int,
        centreZoneZ: Int,
        resetModelMeta: Boolean = true,
        requestedModelsOut: MutableSet<Int>? = null,
        onBuilt: ((ClientBuild, Array<Array<ByteArray>>) -> Unit)? = null,
        builtWorldOut: ((World, Array<Array<IntArray>>) -> Unit)? = null,
        maplOut: ((Array<Array<ByteArray>>) -> Unit)? = null,
        collisionOut: ((Array<CollisionMap?>) -> Unit)? = null,
    ): LiveBuildResult {
        val baseX = (centreZoneX - 6) * 8
        val baseZ = (centreZoneZ - 6) * 8
        val xs = squareRange(centreZoneX)
        val zs = squareRange(centreZoneZ)

        // build against the model state currently unpacked: record every id
        // the build asks the provider for (golden CBM pins the model-less
        // set; later passes resolve it from the archive)
        val requested = sortedSetOf<Int>()
        if (resetModelMeta) {
            Model.meta = arrayOfNulls(0)
        }
        LocType.mc1.clear()
        LocType.mc2.clear()
        Model.provider = object : OnDemandProvider {
            override fun requestModel(id: Int) {
                requested += id
                requestedModelsOut?.add(id)
            }
        }

        ClientBuild.resetJitter()
        // TS boot selects the mode once (`Client.setHighMem` unless ?lowmem);
        // forcing it per-build silently drops walkable ground decor (the
        // tutorial house carpet) and ForceHighDetail-tile locs.
        ClientBuild.lowMem = false
        ClientBuild.minusedlevel = 0

        val groundh = Array(BuildArea.LEVELS) { Array(BuildArea.SIZE + 1) { IntArray(BuildArea.SIZE + 1) } }
        val mapl = Array(BuildArea.LEVELS) { Array(BuildArea.SIZE) { ByteArray(BuildArea.SIZE) } }
        val build = ClientBuild(BuildArea.SIZE, BuildArea.SIZE, groundh, mapl)
        val world = World(groundh, BuildArea.SIZE, BuildArea.LEVELS, BuildArea.SIZE)
        world.resetMap()
        val collision = Array<CollisionMap?>(BuildArea.LEVELS) { CollisionMap() }
        world.fillBaseLevel(0)

        var squares = 0
        for (x in xs) {
            for (z in zs) {
                val data = land[x to z] ?: continue
                squares++
                build.loadGround(data, baseX, baseZ, x * 64 - baseX, z * 64 - baseZ)
            }
        }
        for (x in xs) {
            for (z in zs) {
                val data = loc[x to z] ?: continue
                build.loadLocations(data, x * 64 - baseX, z * 64 - baseZ, world, collision)
            }
        }
        build.finishBuild(world, collision)
        onBuilt?.invoke(build, mapl)
        maplOut?.invoke(mapl)
        builtWorldOut?.invoke(world, groundh)
        collisionOut?.invoke(collision)

        var tiles = 0
        var sprites = 0
        for (level in 0 until BuildArea.LEVELS) {
            for (x in 0 until BuildArea.SIZE) {
                for (z in 0 until BuildArea.SIZE) {
                    val tile = world.squares[level][x][z] ?: continue
                    tiles++
                    sprites += tile.spriteCount
                }
            }
        }
        var collisionTiles = 0
        for (level in 0 until BuildArea.LEVELS) {
            for (flag in collision[level]!!.flags) {
                if (flag != 0) collisionTiles++
            }
        }
        var occluders = 0
        for (level in 0 until BuildArea.LEVELS) {
            occluders += World.occluderCount(level)
        }
        Model.provider = null
        return LiveBuildResult(squares, tiles, sprites, collisionTiles, occluders, requested.size, build = build)
    }

    /**
     * Load LocType/FloType/SeqType (and the colour table the build reads)
     * from the engine's config master, once per process; caches the master
     * into [store] like the boot pipeline.
     */
    suspend fun ensureConfigs(http: OkHttpClient, base: String, store: File? = null) {
        if (LocType.numDefinitions > 0 && rs.lostcity.client377.game.config.NpcType.numDefinitions > 0) {
            return
        }
        val crcs = CacheBootstrap.fetchCrcs(http, base)
        val master = CacheBootstrap.fetchMaster(http, base, "config", 2, crcs[2], store?.resolve("master-config.bin"))
        SeqType.init(master.jagFile)
        LocType.init(master.jagFile)
        FloType.init(master.jagFile)
        rs.lostcity.client377.game.config.VarBitType.init(master.jagFile)
        rs.lostcity.client377.game.config.SpotType.init(master.jagFile)
        rs.lostcity.client377.game.config.NpcType.init(master.jagFile)
        rs.lostcity.client377.game.config.IdkType.init(master.jagFile)
        rs.lostcity.client377.game.config.ObjType.init(master.jagFile, true)
        // TS boot order (`Client.init` 1203): unpack the ground-texture pack
        // then set the follow-camera brightness table — without the textures
        // every overlay falls back to a flat fill (the brown-field look).
        val textures = CacheBootstrap.fetchMaster(
            http, base, "textures", 6, crcs[6], store?.resolve("master-textures.bin"),
        )
        Pix3D.unpackTextures(textures.jagFile)
        Pix3D.initColourTable(0.8)
        // TS `Client.init` 1203-1205 also creates the texel pool; without it
        // Pix3D.getTexels() has nowhere to allocate from, returns null, and
        // every textured triangle (floors first) silently draws nothing.
        Pix3D.initPool(20)
        // TS `Client.setHighMem()` (the default when `rs2.cgi?lowmem` is 0):
        // World/ClientBuild lowMem stay TRUE in the port's defaults, which
        // flat-fills every floored overlay (the tutorial-house floor came
        // out featureless brown next to the web client's plank texture).
        rs.lostcity.client377.game.dash3d.World.lowMem = false
        ClientBuild.lowMem = false
    }

    /**
     * Unpack the head-icon sprites from the `media` master (TS 1085-1099):
     * prayer icons 0..8, with the quest arrow (`headicons_hint` 0 = solid,
     * 1 = outline) overriding slots 2 and 7.
     */
    suspend fun loadHeadicons(
        http: OkHttpClient,
        base: String,
        store: File? = null,
    ): Array<rs.lostcity.client377.game.graphics.Pix32?> {
        val icons = arrayOfNulls<rs.lostcity.client377.game.graphics.Pix32>(20)
        val crcs = CacheBootstrap.fetchCrcs(http, base)
        val media = CacheBootstrap.fetchMaster(
            http, base, "media", 4, crcs[4], store?.resolve("master-media.bin"),
        )
        for (i in 0 until 9) {
            runCatching { icons[i] = rs.lostcity.client377.game.graphics.Pix32.depack(media.jagFile, "headicons_prayer", i) }
        }
        runCatching { icons[2] = rs.lostcity.client377.game.graphics.Pix32.depack(media.jagFile, "headicons_hint", 0) }
        runCatching { icons[7] = rs.lostcity.client377.game.graphics.Pix32.depack(media.jagFile, "headicons_hint", 1) }
        return icons
    }

    /** Fetch `map_index` + the centre's squares and build (engine at http base `http://host:port`, `wsUrl` = `ws://host:port`). */
    suspend fun fetchAndBuild(
        http: OkHttpClient,
        base: String,
        wsUrl: String,
        centreZoneX: Int,
        centreZoneZ: Int,
        store: File? = null,
        rasterOut: ((IntArray) -> Unit)? = null,
        sceneOut: ((IntArray) -> Unit)? = null,
        worldOut: ((World, Array<Array<IntArray>>) -> Unit)? = null,
        maplOut: ((Array<Array<ByteArray>>) -> Unit)? = null,
        collisionOut: ((Array<CollisionMap?>) -> Unit)? = null,
        prefetchAnims: Boolean = false,
    ): LiveBuildResult {
        ensureConfigs(http, base, store)
        val crcs = CacheBootstrap.fetchCrcs(http, base)
        val master = CacheBootstrap.fetchMaster(http, base, "versionlist", 5, crcs[5], store?.resolve("master-versionlist.bin"))
        val lists = CacheBootstrap.parseVersionlists(master.jagFile)
        val mapIndex = parseMapIndex(master.jagFile.read("map_index") ?: error("no map_index in versionlist"))
        // TS `AnimFrame.init(this.onDemand.getAnimFrameCount())` — the anim
        // frame id space (`anim_index`), NOT the archive file count: seq frames
        // reference global ids far beyond the 1k-or-so packed files.
        AnimFrame.init(lists.animFrameCount)

        val client = OnDemandClient(http, wsUrl)
        client.connect()
        var first: LiveBuildResult? = null
        var modelsLoaded = 0
        var animsLoaded = 0
        val land: Map<Pair<Int, Int>, ByteArray>
        val loc: Map<Pair<Int, Int>, ByteArray>
        try {
            store?.mkdirs()
            val (landSq, locSq) = fetchSquares(client, lists, mapIndex, store, centreZoneX, centreZoneZ)
            land = landSq
            loc = locSq

            // iterate: model-less pass 1 learns the base set; animated locs
            // reveal their sequence models only once the base models exist
            // (the TS client sidesteps this by prefetching every used model
            // at login). Absent ids unpack to empty meta like TS `unpack(id, null)`.
            val seen = sortedSetOf<Int>()
            var pending = sortedSetOf<Int>()
            var iteration = 0
            do {
                val requestedHere = sortedSetOf<Int>()
                first = withContext(Dispatchers.Default) {
                    runBuild(
                        land, loc, centreZoneX, centreZoneZ,
                        resetModelMeta = iteration == 0,
                        requestedModelsOut = requestedHere,
                        onBuilt = rasterOut?.let { out -> { build, mapl -> out(MapRaster.render(build, mapl, BuildArea.SIZE)) } },
                    )
                }
                Model.provider = null
                if (iteration == 0) {
                    Model.meta = arrayOfNulls(maxOf(Model.meta.size, 70000))
                }
                pending = sortedSetOf<Int>()
                pending.addAll(requestedHere)
                pending.removeAll(seen)
                val pend = pending.toList()
                val blobs = fetchMany(
                    client, lists, store, 0,
                    pend.filter { lists.version(0, it) != 0 },
                )
                var bi = 0
                for (id in pend) {
                    val blob = if (lists.version(0, id) != 0) blobs[bi++] else null
                    if (blob == null) {
                        Model.unpack(id, null)
                    } else {
                        Model.unpack(id, blob)
                        modelsLoaded++
                    }
                    seen += id
                }
                iteration++
            } while (pending.isNotEmpty() && iteration <= MAX_MODEL_PASSES)

            // entity animations: every distinct anim id the sequence table
            // references (the TS fetches them on demand per frame; a live
            // session cannot await that mid-render, so prefetch the set)
            if (prefetchAnims) {
                animsLoaded = prefetchAnimFrames(client, lists, store)
                animsLoaded += prefetchNpcModels(client, lists, store)
            }
        } finally {
            client.close()
        }
        // the final pass already built everything seen; report it
        val final = first ?: error("build never ran")
        if (sceneOut != null || worldOut != null || maplOut != null || collisionOut != null) {
            // one more build now that every requested model is unpacked, so
            // the perspective preview shows loc models (this is the pass the
            // phone sees; it is not a golden — SceneParityTest pins the
            // deterministic model-less frame separately)
            withContext(Dispatchers.Default) {
                runBuild(
                    land, loc, centreZoneX, centreZoneZ,
                    resetModelMeta = false,
                    builtWorldOut = { w, g ->
                        if (worldOut != null) worldOut(w, g)
                        if (sceneOut != null) sceneOut(ScenePreview.render(w, g))
                    },
                    maplOut = maplOut,
                    collisionOut = collisionOut,
                )
            }
        }
        return final.copy(modelsLoaded = modelsLoaded, animsLoaded = animsLoaded, lists = lists)
    }

    /** `versionlist` master + `map_index` table (shared by the scene streamer). */
    data class CacheLists(
        val lists: CacheBootstrap.Versionlists,
        val mapIndex: Map<Int, Pair<Int, Int>>,
    )

    /** Fetch and parse the `versionlist` master (crc-keyed disk cache). */
    suspend fun fetchLists(http: OkHttpClient, base: String, store: File?): CacheLists {
        val crcs = CacheBootstrap.fetchCrcs(http, base)
        val master = CacheBootstrap.fetchMaster(
            http, base, "versionlist", 5, crcs[5], store?.resolve("master-versionlist.bin"),
        )
        val lists = CacheBootstrap.parseVersionlists(master.jagFile)
        val mapIndex = parseMapIndex(master.jagFile.read("map_index") ?: error("no map_index in versionlist"))
        return CacheLists(lists, mapIndex)
    }

    /**
     * Fetch the land/loc squares around a centre zone through `client`
     * (versioned disk cache, poisoned files refetched — v0.31.38). TS
     * `RebuildNormal` fires these requests and NOTHING ELSE WAITS: the game
     * keeps pumping and rendering while they arrive; the scene gate builds
     * once the full set exists. Split out of [fetchAndBuild] for the live
     * scene-streaming path (v0.32.0).
     */
    suspend fun fetchSquares(
        client: OnDemandClient,
        lists: CacheBootstrap.Versionlists,
        mapIndex: Map<Int, Pair<Int, Int>>,
        store: File?,
        centreZoneX: Int,
        centreZoneZ: Int,
    ): Pair<Map<Pair<Int, Int>, ByteArray>, Map<Pair<Int, Int>, ByteArray>> {
        val land = HashMap<Pair<Int, Int>, ByteArray>()
        val loc = HashMap<Pair<Int, Int>, ByteArray>()
        store?.mkdirs()
        // square file cache: map3/<file>-<version>.dat (version-keyed, so a
        // cache bump invalidates automatically)
        suspend fun square(kind: String, file: Int): ByteArray? {
            val version = lists.version(3, file)
            val path = store?.let { java.io.File(it, "map3-$kind-$file-$version.dat") }
            path?.let {
                if (it.isFile) {
                    // A poisoned cache (truncated/foreign file) must not
                    // kill the world build — treat it as a cache miss
                    // and refetch (v0.31.38).
                    runCatching { decodeBlob(it.readBytes()) }.getOrNull()?.let { blob -> return blob }
                }
            }
            val raw = client.request(3, file) ?: return null
            path?.let { rs.lostcity.client377.game.cache.writeAtomic(it, raw) }
            return decodeBlob(raw)
        }
        for ((x, z) in squaresOf(centreZoneX, centreZoneZ)) {
            val (landFile, locFile) = mapIndex[(x shl 8) + z] ?: continue
            if (landFile != 0 && lists.version(3, landFile) != 0) {
                square("land", landFile)?.let { land[x to z] = it }
            }
            if (locFile != 0 && lists.version(3, locFile) != 0) {
                square("loc", locFile)?.let { loc[x to z] = it }
            }
        }
        return land to loc
    }

    /**
     * TS `prepareGame` login prefetch (Client.ts ~927): config masters, the
     * anim frame id space, EVERY anim-frame archive file and every npc/idk
     * model, while the login screen still stands — the TS waits here
     * ("Loading animations - 45%"). Once done, mid-game scene loads only
     * need map squares + the few loc models the login set missed (the
     * `checkScene` gate fetches those live). Runs over the session's
     * persistent channel; warm disk cache makes repeats nearly free.
     */
    suspend fun loginPrefetch(
        http: OkHttpClient,
        base: String,
        client: OnDemandClient,
        store: File?,
    ): CacheLists {
        ensureConfigs(http, base, store)
        val cl = fetchLists(http, base, store)
        // TS `AnimFrame.init(this.onDemand.getAnimFrameCount())` — the anim
        // frame id space (`anim_index`), NOT the archive file count: seq
        // frames reference global ids far beyond the 1k-or-so packed files.
        AnimFrame.init(cl.lists.animFrameCount)
        store?.mkdirs()
        prefetchAnimFrames(client, cl.lists, store)
        prefetchNpcModels(client, cl.lists, store)
        return cl
    }

    /**
     * Fetch and unpack **every** anim (archive 1) file (TS Client 927:
     * `for i < getFileCount(1): request(1, i)`; each file unpacks many
     * [AnimFrame]s stored under their global ids). The old port mistook the
     * seq frame values for file ids and skipped everything beyond the file
     * count — which left nearly all entity animations without transforms.
     */
    private suspend fun prefetchAnimFrames(
        client: OnDemandClient,
        lists: CacheBootstrap.Versionlists,
        store: File?,
    ): Int {
        val files = (0 until lists.fileCount(1)).filter { lists.version(1, it) != 0 }
        // cache hits first, the misses in parallel batches: a cold first run
        // pays the wire once, every later session unpacks from disk
        val blobs = fetchMany(client, lists, store, 1, files)
        var loaded = 0
        for (blob in blobs) {
            try {
                if (blob != null) {
                    AnimFrame.unpack(blob)
                    loaded++
                }
            } catch (_: Exception) {
                // skip malformed/missing anim file; entities fall back to static frames
            }
        }
        return loaded
    }

    /**
     * Fetch archive files through a versioned disk cache
     * (`od-<archive>-<file>-<version>.dat`), pulling wire misses concurrently
     * (unpacking stays on the caller's thread; Model/AnimFrame tables are
     * global and not thread-safe).
     */
    private suspend fun fetchMany(
        client: OnDemandClient,
        lists: CacheBootstrap.Versionlists,
        store: File?,
        archive: Int,
        ids: List<Int>,
    ): List<ByteArray?> {
        val paths = ids.map { id ->
            store?.let {
                java.io.File(it, "od-$archive-$id-${lists.version(archive, id)}.dat")
            }
        }
        val out = arrayOfNulls<ByteArray>(ids.size)
        val missing = ArrayList<Int>()
        for (i in ids.indices) {
            val path = paths[i]
            if (path != null && path.isFile) {
                out[i] = runCatching { decodeBlob(path.readBytes()) }.getOrNull()
                if (out[i] == null) missing += i
            } else {
                missing += i
            }
        }
        missing.chunked(FETCH_CONCURRENCY).forEach { batch ->
            coroutineScope {
                val jobs = batch.map { i ->
                    async(Dispatchers.IO) {
                        try {
                            client.request(archive, ids[i])?.also { raw ->
                                paths[i]?.let { rs.lostcity.client377.game.cache.writeAtomic(it, raw) }
                            }
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
                jobs.forEachIndexed { j, job -> out[batch[j]] = job.await()?.let { runCatching { decodeBlob(it) }.getOrNull() } }
            }
        }
        return out.toList()
    }

    private suspend fun prefetchNpcModels(
        client: OnDemandClient,
        lists: CacheBootstrap.Versionlists,
        store: File?,
    ): Int {
        val ids = sortedSetOf<Int>()
        for (i in 0 until NpcType.numDefinitions) {
            val npc = runCatching { NpcType.list(i) }.getOrNull() ?: continue
            npc.model?.let { ids.addAll(it.toList()) }
        }
        // body part models for players (idk defs; the TS fetches them per-composition)
        for (i in 0 until rs.lostcity.client377.game.config.IdkType.numDefinitions) {
            runCatching { rs.lostcity.client377.game.config.IdkType.list[i].model }
                .getOrNull()?.let { ids.addAll(it.toList()) }
        }
        val wanted = ids.filter { it in 0 until lists.fileCount(0) && lists.version(0, it) != 0 }
        val blobs = fetchMany(client, lists, store, 0, wanted)
        var loaded = 0
        for (i in wanted.indices) {
            val blob = blobs[i] ?: continue
            try {
                Model.unpack(wanted[i], blob)
                loaded++
            } catch (_: Exception) {
            }
        }
        return loaded
    }

    private const val FETCH_CONCURRENCY = 8

    private fun squaresOf(centreZoneX: Int, centreZoneZ: Int): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        for (x in squareRange(centreZoneX)) {
            for (z in squareRange(centreZoneZ)) {
                out += x to z
            }
        }
        return out
    }
}
