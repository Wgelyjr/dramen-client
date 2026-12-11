// Probe: fetch model archives 63/77/81 from the running engine via the
// client's own OnDemandClient. Gated on LC377_LIVE.
package rs.lostcity.client377.game.net

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assume
import org.junit.Test

class LiveOnDemandProbe {
    @Test
    fun fetch() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)
        val http = OkHttpClient()
        val c = OnDemandClient(http, "ws://$host")
        try {
            for (id in intArrayOf(63, 77, 81, 78, 79)) {
                val blob = try {
                    c.request(0, id)
                } catch (e: Exception) {
                    println("model $id ERROR ${e.message}")
                    null
                }
                println("model $id bytes=" + (blob?.size ?: -1))
                if (id == 77 && blob != null) {
                    try {
                        val packed = rs.lostcity.client377.game.client.LiveMapBuild.decodeBlob(blob)
                        println("77 decoded len=${packed.size}")
                        rs.lostcity.client377.game.dash3d.Model.unpack(id, packed)
                        println("77 unpack ok meta=${rs.lostcity.client377.game.dash3d.Model.meta.getOrNull(id) != null}")
                    } catch (e: Throwable) {
                        println("77 DECODE FAIL: ${e::class.simpleName}: ${e.message}")
                    }
                }
            }
        } finally {
            c.close()
        }
    }
}
