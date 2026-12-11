package rs.lostcity.client377.game.net

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.GameLoop
import rs.lostcity.client377.game.constants.ServerZoneProt
import rs.lostcity.client377.game.dash3d.World
import rs.lostcity.client377.game.io.Packet

/**
 * Live ground-object slice (v0.27): inject `OBJ_ADD` into the zone the player
 * is standing in (front tile), wait for the item model to stream in, then
 * pick it through the render pass (Take fallback + Examine from
 * [GameLoop.menuAt]), echo examine, run the take op (`MOVE_OPCLICK` +
 * `OPOBJ3`) and finish with `OBJ_DEL` clearing the tile. Gated on
 * `LC377_LIVE=host:port`.
 */
class LiveGroundObjTest {

    private fun objAddPacket(type: Int, count: Int): Packet {
        val p = Packet(ByteArray(6))
        p.p1(ServerZoneProt.OBJ_ADD)
        p.p2(type)
        p.p1(0) // pos = 0 (zone origin tile), read back through g1_alt2
        p.p2_alt2(count)
        p.pos = 0
        return p
    }

    private fun objDelPacket(type: Int): Packet {
        val p = Packet(ByteArray(4))
        p.p1(ServerZoneProt.OBJ_DEL)
        p.p2_alt2(type)
        p.p1(128) // g1_alt1() of 128 → 0
        p.pos = 0
        return p
    }

    @Test
    fun groundItemAddPickTakeDelete() = runBlocking {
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

            val objId = 415 // fixed cache item, no ops → exercises "Take" fallback
            val ents = loop.entities!!
            synchronized(ents) {
                ents.zoneUpdate(tx, tz, objAddPacket(objId, 3), 6)
            }
            synchronized(ents) {
                val stack = ents.groundObj[ents.minusedlevel][tx][tz]
                assertTrue("OBJ_ADD produced no stack", stack != null && stack.items.size == 1)
                assertEquals(objId, stack!!.items[0].id)
                assertEquals(3, stack.items[0].count)
            }

            // item model streams in through ModelFetcher; poll until the menu
            // picks the object. The engine's periodic UPDATE_ZONE_FULL_FOLLOWS
            // legitimately wipes the injected stack (server is authoritative),
            // so re-inject whenever it disappears.
            var items = emptyList<GameLoop.WorldMenuItem>()
            var tries = 0
            while (tries++ < 90) {
                synchronized(ents) {
                    if (ents.groundObj[ents.minusedlevel][tx][tz] == null) {
                        ents.zoneUpdate(tx, tz, objAddPacket(objId, 3), 6)
                    }
                }
                loop.cycleAndRender()
                items = loop.menuAt(256, 167)
                if (tries % 15 == 1) {
                    println(
                        "POLL $tries modelId=${rs.lostcity.client377.game.config.ObjType.list(objId).model} " +
                            "lit=${rs.lostcity.client377.game.config.ObjType.list(objId).getModelLit(3) != null} " +
                            "stack=${synchronized(ents) { ents.groundObj[ents.minusedlevel][tx][tz] != null }}",
                    )
                }
                if (items.any { it.action == GameLoop.WorldAction.OP_OBJ_EXAMINE }) break
                kotlinx.coroutines.delay(100)
            }
            println("menu=${items.map { it.action }}")
            assertTrue("ground obj never picked", items.any { it.action == GameLoop.WorldAction.OP_OBJ_EXAMINE })
            assertTrue(
                "no Take fallback op",
                items.any { it.action == GameLoop.WorldAction.OP_OBJ3 && it.label.contains("Take") },
            )

            val examine = items.first { it.action == GameLoop.WorldAction.OP_OBJ_EXAMINE }
            loop.runMenuItem(examine)
            val latest = synchronized(ents) { ents.chatText[0] }
            println("examine -> $latest")
            assertTrue("examine produced no console line", latest != null && latest.isNotEmpty())

            val take = items.first { it.action == GameLoop.WorldAction.OP_OBJ3 }
            loop.runMenuItem(take)
            repeat(20) { loop.cycleAndRender() }
            val f = loop.cycleAndRender()
            assertTrue("scene mostly blank after take op", f!!.count { it != 0 } > 50_000)

            synchronized(ents) {
                ents.zoneUpdate(tx, tz, objDelPacket(objId), 4)
                assertTrue(
                    "OBJ_DEL left a stack",
                    ents.groundObj[ents.minusedlevel][tx][tz] == null,
                )
            }
            val after = loop.menuAt(256, 167)
            assertTrue(
                "deleted obj still in menu",
                after.none { it.action == GameLoop.WorldAction.OP_OBJ_EXAMINE },
            )
        } finally {
            loop.close()
        }
    }
}
