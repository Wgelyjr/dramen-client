package rs.lostcity.client377.game.cache

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Phase-1 boot check driven from the shell UI: bootstrap masters +
 * versionlists through [CacheStore], fetch + verify sample on-demand files
 * (one model, one map) so the app proves end-to-end cache health against a
 * live world.
 */
class CachePipeline {

    enum class State { IDLE, RUNNING, DONE, FAILED }

    data class Summary(
        val archives: List<Pair<String, Int>>,
        val sampleFiles: List<String>,
        val storedFiles: Int,
        val elapsedMs: Long,
        val cacheDirBytes: Long,
    )

    data class Status(
        val state: State = State.IDLE,
        val progress: List<String> = emptyList(),
        val summary: Summary? = null,
        val error: String? = null,
    )

    val status = MutableStateFlow(Status())

    /**
     * Store from the last run. Its masters stay in memory after
     * [CacheStore.close] (only the on-demand socket dies), so the phase-2
     * title preview can depack category jags without a fresh bootstrap.
     */
    var lastStore: CacheStore? = null
        private set

    fun run(scope: CoroutineScope, http: OkHttpClient, baseUrl: String, cacheRoot: File) {
        if (status.value.state == State.RUNNING) return
        status.value = Status(state = State.RUNNING, progress = listOf("connecting…"))

        scope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            val own = ArrayList<String>()
            var storeProgress = emptyList<String>()
            val store = CacheStore(http, baseUrl, cacheRoot)
            lastStore = store
            val mirror = scope.launch {
                store.status.collect { s ->
                    storeProgress = s.progress
                    status.update {
                        if (it.state == State.RUNNING) it.copy(progress = own + storeProgress) else it
                    }
                }
            }
            try {
                val lists = store.bootstrap()
                own += "masters verified + on disk"
                val samples = ArrayList<String>()
                for ((label, archive, file) in SAMPLE_FILES) {
                    if (file >= lists.fileCount(archive)) {
                        samples += "$label: absent"
                        continue
                    }
                    val payload = store.requestFile(archive, file)
                    val note = when {
                        payload == null -> "missing"
                        else -> "${payload.size} B stored" + if (store.storedValid(archive, file)) " · crc ok" else " · crc stale vs table"
                    }
                    samples += "$label: $note"
                }
                val (files, bytes) = store.diskStats()
                status.value = Status(
                    state = State.DONE,
                    progress = own + storeProgress,
                    summary = Summary(
                        archives = lists.versions.mapIndexed { i, v -> ARCHIVE_NAMES[i] to v.size },
                        sampleFiles = samples,
                        storedFiles = files,
                        elapsedMs = System.currentTimeMillis() - t0,
                        cacheDirBytes = bytes,
                    ),
                )
            } catch (t: Throwable) {
                status.value = status.value.copy(
                    state = State.FAILED,
                    progress = own + storeProgress,
                    error = t.message ?: t.javaClass.simpleName,
                )
            } finally {
                store.close()
                mirror.cancel()
            }
        }
    }

    fun reset() {
        if (status.value.state != State.RUNNING) status.value = Status()
    }

    companion object {
        val ARCHIVE_NAMES = listOf("model", "anim", "midi", "map")
        // (label, archive, file) — ids verified live 2026-12-08.
        val SAMPLE_FILES = listOf(Triple("model 0", 0, 0), Triple("map 0", 3, 0))
    }
}
