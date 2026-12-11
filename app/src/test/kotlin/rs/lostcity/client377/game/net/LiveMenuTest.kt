package rs.lostcity.client377.game.net

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.GameLoop

/**
 * Live world click-menu smoke (v0.26): scan the viewport with
 * [GameLoop.menuAt] (model picking through the render pass) until an NPC
 * menu appears at the Lumbridge spawn, examine it through the menu
 * (console echo), and run a non-zero op (op-click route + `OPNPCn` packet)
 * without desyncing the stream. NPCs wander, so each attempt re-scans
 * against fresh positions. Gated on `LC377_LIVE=host:port`.
 */
class LiveMenuTest {

    @Test
    fun npcMenuPicksExaminesAndOps() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)

        val loop = GameLoop(OkHttpClient(), host!!)
        val username = "Kt${System.currentTimeMillis() % 1000000}".take(12)
        try {
            loop.login(username, "testpass")
            assertTrue("no spawn zone", loop.pumpToSpawn())
            loop.loadWorld()
            assertTrue("player never positioned", loop.pumpUntilSpawned())
            repeat(5) { loop.cycleAndRender() }

            // Project each NPC to screen space (same camera math as the draw
            // pass) and click there; wander positions refresh every attempt.
            var items = emptyList<GameLoop.WorldMenuItem>()
            var hitX = -1
            var hitY = -1
            fun isNpc(found: List<GameLoop.WorldMenuItem>) = found.any {
                it.action == GameLoop.WorldAction.OP_NPC1 || it.action == GameLoop.WorldAction.OP_NPC2 ||
                    it.action == GameLoop.WorldAction.OP_NPC3 || it.action == GameLoop.WorldAction.OP_NPC_EXAMINE
            }
            attempt@ for (attempt in 0 until 4) {
                repeat(6) { loop.cycleAndRender() }
                val ents = loop.entities!!
                val targets = ArrayList<Triple<Int, Int, Int>>()
                synchronized(ents) {
                    for (i in 0 until ents.npcCount) {
                        val n = ents.npc[ents.npcIds[i]] ?: continue
                        targets += Triple(n.x, ents.getAvH(n.x, n.z, ents.minusedlevel), n.z)
                    }
                }
                for (t in targets) {
                    val p = loop.screenPoint(t.first, t.second, t.third) ?: continue
                    // entity bbox extends from the ground point upward
                    for (dy in intArrayOf(0, -20, -40, 10)) {
                        val vx = p.first
                        val vy = p.second + dy
                        if (vy < 8) continue
                        val found = loop.menuAt(vx, vy)
                        if (isNpc(found)) {
                            items = found
                            hitX = vx
                            hitY = vy
                            break@attempt
                        }
                    }
                }
            }
            println("menu hit at $hitX,$hitY entries=${items.map { it.action }}")
            assertTrue("no NPC picked anywhere near spawn", isNpc(items))

            val examine = items.firstOrNull { it.action == GameLoop.WorldAction.OP_NPC_EXAMINE }
            if (examine != null) {
                loop.runMenuItem(examine)
                val latest = synchronized(loop.entities!!) { loop.entities!!.chatText[0] }
                println("examine -> $latest")
                assertTrue("examine produced no console line", latest != null && latest.isNotEmpty())
            }

            val op = items.firstOrNull {
                it.action == GameLoop.WorldAction.OP_NPC1 || it.action == GameLoop.WorldAction.OP_NPC2 ||
                    it.action == GameLoop.WorldAction.OP_NPC3
            }
            if (op != null) {
                loop.runMenuItem(op)
                // pump: the stream must stay valid (a desync would corrupt
                // PLAYER_INFO/NPC_INFO and trip the decode assertions)
                repeat(20) { loop.cycleAndRender() }
                val f = loop.cycleAndRender()
                assertTrue("scene mostly blank after op", f!!.count { it != 0 } > 50_000)
            }
        } finally {
            loop.close()
        }
    }
}
