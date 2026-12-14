package rs.lostcity.client377.game.client

import java.util.concurrent.LinkedBlockingQueue
import kotlinx.coroutines.runBlocking
import rs.lostcity.client377.game.dash3d.Model
import rs.lostcity.client377.game.net.CacheBootstrap
import rs.lostcity.client377.game.net.OnDemandClient

/**
 * Background model fetcher for the live loop (TS: every `Model.requestDownload`
 * queues a js5 request and the frame simply omits the entity until it lands —
 * on-device the render thread cannot await the network, so a daemon thread
 * drains the request queue and unpacks models into [Model.meta]).
 *
 * Installed as `Model.provider`: [rs.lostcity.client377.game.dash3d.Model.loadModel]
 * meta misses call [requestModel] (non-blocking), the fetch thread resolves them.
 *
 * v0.32.0: the fetcher rides the world session's ONE persistent on-demand
 * channel (TS keeps a single js5 socket for the whole session) and reads
 * through the same versioned disk cache the login prefetch writes
 * (`od-<archive>-<file>-<version>.dat`), so a model learned in zone A never
 * crosses the wire again.
 */
class ModelFetcher(
    private val client: OnDemandClient,
    private val lists: CacheBootstrap.Versionlists,
    private val store: java.io.File? = null,
) {
    private val queue = LinkedBlockingQueue<Int>()
    private val inflight = HashSet<Int>()

    @Volatile private var running = false
    private var thread: Thread? = null

    /** Start the drain thread (idempotent). */
    fun start() {
        if (running) return
        running = true
        thread = Thread({ run() }, "lc377-model-fetch").apply {
            isDaemon = true
            setUncaughtExceptionHandler { t, e ->
                android.util.Log.e("LC377", "model fetch thread ${t.name} died", e)
            }
            start()
        }
    }

    /** Stop the thread; safe to call twice. The shared channel stays open. */
    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }

    private fun run() = try {
        runBlocking {
            while (running) {
                val id = try {
                    queue.take()
                } catch (_: InterruptedException) {
                    break
                } catch (_: Exception) {
                    break
                }
                try {
                    if (id >= 0 && id < lists.fileCount(0) && lists.version(0, id) != 0 &&
                        Model.meta.getOrNull(id) == null
                    ) {
                        // versioned disk cache first: the login prefetch and
                        // older sessions write these; wire only on miss
                        val version = lists.version(0, id)
                        val path = store?.let { java.io.File(it, "od-0-$id-$version.dat") }
                        var blob = path?.takeIf { it.isFile }
                            ?.let { p -> runCatching { LiveMapBuild.decodeBlob(p.readBytes()) }.getOrNull() }
                        if (blob == null) {
                            val raw = client.request(0, id)
                            if (raw != null) {
                                path?.let { rs.lostcity.client377.game.cache.writeAtomic(it, raw) }
                            }
                            blob = raw?.let { runCatching { LiveMapBuild.decodeBlob(it) }.getOrNull() }
                        }
                        if (blob != null) {
                            if (Model.meta.size <= id) {
                                Model.meta = Model.meta.copyOf(MAX_META)
                            }
                            Model.unpack(id, blob)
                        } else {
                            android.util.Log.i("LC377", "model $id: no data from file server")
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.i("LC377", "model $id fetch failed: $e")
                    // miss stays a miss; the entity simply renders without the part
                }
                // release only after the fetch settled, so concurrent misses while
                // waiting do not drop the id
                synchronized(inflight) { inflight.remove(id) }
            }
        }
    } catch (_: InterruptedException) {
        // stop() interrupted us mid-`runBlocking` bookkeeping (the flag stays
        // set on this thread and re-throws from the coroutine's final join):
        // a shutdown race, not an error — an uncaught one crashed the app
        // (v0.28.12 fix, seen on-device at world exit).
        Thread.currentThread().interrupt()
    }

    fun enqueue(id: Int) {
        synchronized(inflight) {
            if (!inflight.add(id)) return
        }
        // A queue drop (offer can fail) or a skipped fetch (guarded block
        // below) must not leave the id in inflight: getModelLit does not
        // cache misses, so every later miss for the same model dedups
        // against the stale marker and the model never arrives
        // (bank grid showed no single-coin icon forever, v0.31.33).
        if (!queue.offer(id)) {
            synchronized(inflight) { inflight.remove(id) }
        }
    }

    companion object {
        /** Model id space ceiling (TS `Model.init` sizes by archive count;
         *  unpacks need the array grown first — same cap LiveMapBuild uses). */
        const val MAX_META = 70000
    }
}
