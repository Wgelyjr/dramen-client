package rs.lostcity.client377.game.client

import java.util.concurrent.LinkedBlockingQueue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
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
 */
class ModelFetcher(
    http: OkHttpClient,
    wsUrl: String,
    private val lists: CacheBootstrap.Versionlists,
) {
    private val client = OnDemandClient(http, wsUrl)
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

    /** Stop the thread; safe to call twice. */
    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
        client.close()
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
                        val blob = client.request(0, id)
                        if (blob != null) {
                            Model.unpack(id, LiveMapBuild.decodeBlob(blob))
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
}
