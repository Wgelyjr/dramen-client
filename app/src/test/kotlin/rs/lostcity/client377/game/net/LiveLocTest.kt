package rs.lostcity.client377.game.net

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.GameLoop
import rs.lostcity.client377.game.config.LocType
import rs.lostcity.client377.game.constants.ServerZoneProt
import rs.lostcity.client377.game.dash3d.LocLayer
import rs.lostcity.client377.game.dash3d.LocShape
import rs.lostcity.client377.game.dash3d.World
import rs.lostcity.client377.game.io.Packet

/**
 * Live loc-change slice (v0.28): pick a config loc with options, inject
 * `LOC_ADD_CHANGE` on the front tile, wait for the queued change to apply
 * when the model streams in (`locChangeDoQueue` → `changeLocUnchecked`),
 * pick it through the render pass (op rows + Examine from
 * [GameLoop.menuAt]), examine, run one op (`MOVE_OPCLICK` + `OPLOCn`), then
 * `LOC_DEL` restores the tile. Gated on `LC377_LIVE=host:port`.
 */
class LiveLocTest {

    /** LOC_ADD_CHANGE: p1_alt2(info), p2_alt3(id), p1_alt1(pos=0). */
    private fun locChangePacket(id: Int, shape: Int): Packet {
        val info = shape shl 2 // rotate 0
        val p = Packet(ByteArray(5))
        p.p1(ServerZoneProt.LOC_ADD_CHANGE)
        p.p1((0 - info) and 0xff)
        p.p1((id - 128) and 0xff)
        p.p1((id shr 8) and 0xff)
        p.p1(128) // g1_alt1() of 128 → 0
        p.pos = 0
        return p
    }

    /** LOC_DEL: p1_alt3(pos=0), p1_alt3(info). */
    private fun locDelPacket(shape: Int): Packet {
        val info = shape shl 2
        val p = Packet(ByteArray(3))
        p.p1(ServerZoneProt.LOC_DEL)
        p.p1(128) // g1_alt3() of 128 → 0
        p.p1((128 - info) and 0xff)
        p.pos = 0
        return p
    }

    @Test
    fun locChangeAddPickOpDelete() = runBlocking {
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

            // front-tile target (same ground pick LivePickTest pins)
            loop.menuAt(256, 167)
            val tx = World.groundX
            val tz = World.groundZ
            assertTrue("no ground tile under centre", tx >= 0 && tz >= 0)
            println("target tile $tx,$tz")

            // first single-tile config locs with options on the ground layer;
            // scenery (inactive) first — those reliably render as centrepieces
            data class Cand(val id: Int, val shape: Int, val name: String)
            val cands = ArrayList<Cand>()
            for (id in 100 until 8000) {
                if (cands.size >= 8) break
                val t = LocType.list(id)
                val ops = t.op
                if (ops != null && ops.any { it != null } && t.name != null && t.width == 1 && t.length == 1 &&
                    t.model != null
                ) {
                    val shapes = t.shape
                    if (shapes == null) {
                        if (!t.active) cands += Cand(id, LocShape.CENTREPIECE_STRAIGHT, t.name!!)
                    } else {
                        val g = shapes.firstOrNull {
                            it < rs.lostcity.client377.game.dash3d.LOC_SHAPE_TO_LAYER.size &&
                                rs.lostcity.client377.game.dash3d.LOC_SHAPE_TO_LAYER[it] == LocLayer.GROUND
                        }
                        if (g != null) cands += Cand(id, g, t.name!!)
                    }
                }
            }
            assertTrue("no testable loc in config", cands.isNotEmpty())
            println("candidates=${cands.map { it.id }}")

            val ents = loop.entities!!
            var picked = false
            var locId = -1
            var locName = ""
            var shape = 0
            var menu = emptyList<GameLoop.WorldMenuItem>()
            for (c in cands) {
                locId = c.id
                locName = c.name
                shape = c.shape
                println("trying loc $locId ($locName) shape $shape")
                var tries = 0
                while (tries++ < 40 && !picked) {
                    synchronized(ents) {
                        if (loop.menuLocAbsent(locId, tx, tz)) {
                            ents.zoneUpdate(tx, tz, locChangePacket(locId, shape), 5)
                        }
                    }
                    loop.cycleAndRender()
                    menu = loop.menuAt(256, 167)
                    picked = menu.any {
                        it.action == GameLoop.WorldAction.OP_LOC_EXAMINE && it.label.contains(locName)
                    }
                    kotlinx.coroutines.delay(100)
                }
                if (picked) break
                println("loc $locId unpicked (sceneType=${loop.menuSceneTypeCode(tx, tz)}), deleting")
                synchronized(ents) {
                    ents.zoneUpdate(tx, tz, locDelPacket(shape), 3)
                }
                repeat(3) { loop.cycleAndRender() }
            }
            println("menu=${menu.map { it.action }}")
            check(picked) { "no candidate loc ever picked" }
            val examine = menu.first {
                it.action == GameLoop.WorldAction.OP_LOC_EXAMINE && it.label.contains(locName)
            }
            assertTrue(
                "no op rows for loc with ops",
                menu.any {
                    it.action.name.startsWith("OP_LOC") &&
                        it.action != GameLoop.WorldAction.OP_LOC_EXAMINE &&
                        it.label.contains(locName)
                },
            )

            loop.runMenuItem(examine)
            val latest = synchronized(ents) { ents.chatText[0] }
            println("examine -> $latest")
            assertTrue("examine produced no console line", latest != null && latest.isNotEmpty())

            val op = menu.first {
                it.action.name.startsWith("OP_LOC") &&
                    it.action != GameLoop.WorldAction.OP_LOC_EXAMINE &&
                    it.label.contains(locName)
            }
            loop.runMenuItem(op)
            repeat(20) { loop.cycleAndRender() }
            val f = loop.cycleAndRender()
            assertTrue("scene mostly blank after loc op", f!!.count { it != 0 } > 50_000)

            // delete: the queued change restores the old tile contents
            synchronized(ents) {
                ents.zoneUpdate(tx, tz, locDelPacket(shape), 3)
            }
            var gone = false
            var delTries = 0
            while (delTries++ < 60 && !gone) {
                loop.cycleAndRender()
                gone = loop.menuAt(256, 167).none {
                    it.action == GameLoop.WorldAction.OP_LOC_EXAMINE && it.label.contains(locName)
                }
                kotlinx.coroutines.delay(100)
            }
            assertTrue("LOC_DEL left the loc pickable", gone)
            assertEquals(true, loop.menuLocAbsent(locId, tx, tz))
        } finally {
            loop.close()
        }
    }
}
