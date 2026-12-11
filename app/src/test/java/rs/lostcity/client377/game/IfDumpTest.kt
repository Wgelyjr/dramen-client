// Throwaway probe: dumps the side-tab interface trees after login so the
// interface-render bugs (#5/#6/#15/#20) get fixed against real ids. Delete
// after use.  LC377_LIVE=localhost:8888 ./gradlew testDebugUnitTest --tests "*IfDumpTest*"
package rs.lostcity.client377.game

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.GameLoop
import rs.lostcity.client377.game.config.IfType
import rs.lostcity.client377.game.net.DEV_PASS
import rs.lostcity.client377.game.net.DEV_USER

class IfDumpTest {
    @Test
    fun dump() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)
        val loop = GameLoop(OkHttpClient(), host!!)
        val out = StringBuilder()
        try {
            val suffix = System.currentTimeMillis() % 1000000
            loop.login("Kt${suffix}dp".take(12), "testpass")
            loop.pumpToSpawn()
            loop.loadWorld()
            loop.pumpUntilSpawned()
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 5_000) {
                loop.cycleAndRender()
                delay(20)
            }
            val st = loop.ifaces!!
            out.appendLine("activeIcon=${st.activeIcon} sideIcon=${st.sideIcon.toList()}")
            for (tab in 0..13) {
                val id = st.sideIcon[tab]
                if (id == -1) continue
                out.appendLine("== TAB $tab root=$id ==")
                walk(id, 0, out)
            }
            java.io.File("/tmp/opencode/ifdump.txt").writeText(out.toString())
        } finally {
            loop.close()
        }
    }

    private fun walk(id: Int, depth: Int, out: StringBuilder) {
        if (depth > 7) return
        val c = IfType.list.getOrNull(id) ?: return
        val flags = buildString {
            if (c.graphic != null) append(" gfx=${c.model1Type}:${c.model1Id}")
            if (c.model1Type != 0) append(" m1=${c.model1Type}:${c.model1Id}")
            if (c.model2Type != 0) append(" m2=${c.model2Type}:${c.model2Id}")
            if (c.buttonText != null) append(" btn='${c.buttonText}'")
            if (c.text != null) append(" txt='${c.text}'")
            if (c.iop != null) append(" iop=${c.iop!!.map { it ?: "-" }}" )
            if (c.objOps) append(" objOps")
            if (c.objUse) append(" objUse")
            if (c.linkObjType != null) append(" inv=${c.linkObjType!!.size}")
            if (c.scrollHeight > c.height && c.height > 0) append(" scrollH=${c.scrollHeight}")
            if (c.hide) append(" HIDDEN")
            if (c.clientCode != 0) append(" cc=${c.clientCode}")
            if (c.fill) append(" fill")
        }
        out.appendLine("${"  ".repeat(depth)}#${c.id} t=${c.type} bt=${c.buttonType} @${c.x},${c.y} ${c.width}x${c.height}$flags")
        val kids = c.children ?: return
        for (kid in kids) walk(kid, depth + 1, out)
    }
}
