package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.client.ClientBuild
import rs.lostcity.client377.game.config.LocType
import rs.lostcity.client377.game.config.NpcType
import rs.lostcity.client377.game.config.ObjType
import rs.lostcity.client377.game.config.SeqType
import rs.lostcity.client377.game.config.SpotType
import rs.lostcity.client377.game.constants.ServerZoneProt
import rs.lostcity.client377.game.datastruct.LinkList
import rs.lostcity.client377.game.io.Packet
import rs.lostcity.client377.game.wordfilter.WordFilter
import rs.lostcity.client377.game.wordfilter.WordPack
import kotlin.math.atan2

/**
 * Shared "wire is the 289 fork protocol" flag. Set once by the game loop
 * from the session's negotiated revision; read by entity decoders and by
 * [ClientPlayer.setAppearance] (the appearance blob layout differs).
 */
var legacyEntityWire: Boolean = false

/**
 * Live entity state + decoding (port of the `Client.ts` entity pipeline):
 * `NPC_INFO`/`PLAYER_INFO` bit streams ([getNpcPos]/[getPlayerPos]), the
 * per-cycle movement/turning/animation tick (`moveEntity` family), and the
 * scene injection pass (`addNpcs`/`addPlayers`). Built by [rs.lostcity.client377.game.client.GameLoop]
 * once its zone is loaded; fed by [rs.lostcity.client377.game.net.GameSession].
 */
class EntityUpdates(
    private var world: World,
    private var groundh: Array<Array<IntArray>>,
    private var mapl: Array<Array<ByteArray>>,
) {
        val npc = arrayOfNulls<ClientNpc>(16384)
    val npcIds = IntArray(16384)
    var npcCount: Int = 0

    val players = arrayOfNulls<ClientPlayer>(32769)
    val playerIds = IntArray(2048)
    var playerCount: Int = 0
    val playerAppearanceBuffer = arrayOfNulls<Packet>(32769)

    /** The logged-in player (TS `localPlayer`, slot 32768). */
    var localPlayer: ClientPlayer = ClientPlayer().also { players[LOCAL_PLAYER_INDEX] = it }
    var selfSlot: Int = -1

    /**
     * Point this store at a freshly built area. TS keeps one set of entity
     * arrays for the whole session (`login()` is the only reset), so a zone
     * rebuild must never clear them: the server's NPC/player visibility
     * lists survive rebuilds, and a cleared client list desyncs the next
     * NPC_INFO (`Too many npcs` → pump dies → frozen idle, v0.31.1).
     */
    fun retarget(world: World, groundh: Array<Array<IntArray>>, mapl: Array<Array<ByteArray>>) {
        synchronized(this) {
            this.world = world
            this.groundh = groundh
            this.mapl = mapl
        }
    }

    /**
     * Move every entity into the coordinate frame of a new zone base
     * (TS mapBuild: `routeX[i] -= G; x -= 128*G` for npcs and players,
     * G = newBase - oldBase). The engine re-bases player coordinates the
     * moment it writes RebuildNormal but never re-anchors by teleport on a
     * walk rebuild — without this shift every crossing draws the whole
     * scene offset by the base delta (user report "sliding and teleporting",
     * v0.31.37). This runs INLINE in the REBUILD_NORMAL decode, so no other
     * packet decodes between the base swap and the shift; the pump itself no
     * longer pauses (v0.32.0 scene streaming, matching the TS inline shift).
     */
    fun rebase(newBaseX: Int, newBaseZ: Int) {
        val g = newBaseX - baseX
        val h = newBaseZ - baseZ
        baseX = newBaseX
        baseZ = newBaseZ
        if (g == 0 && h == 0) return
        // TS RebuildNormal: the destination flag rides with the plane (tiles).
        if (minimapFlagX != 0) {
            minimapFlagX -= g
            minimapFlagZ -= h
        }
        synchronized(this) {
            for (i in npc.indices) {
                val e = npc[i] ?: continue
                for (j in 0 until 10) {
                    e.routeX[j] -= g
                    e.routeZ[j] -= h
                }
                e.x -= g * 128
                e.z -= h * 128
            }
            for (i in players.indices) {
                val e = players[i] ?: continue
                for (j in 0 until 10) {
                    e.routeX[j] -= g
                    e.routeZ[j] -= h
                }
                e.x -= g * 128
                e.z -= h * 128
            }
        }
    }

    /**
     * Swap to the entity frame of a new centre zone mid-session, straight
     * from the `RebuildNormal` zone (base = (zone-6)*8). Called by the pump
     * the instant the centre change is decoded — before any later packet in
     * the same batch re-anchors positions — mirroring TS mapBuild ordering.
     */
    fun rebaseCentreTo(centreZoneX: Int, centreZoneZ: Int) {
        centreX = centreZoneX
        centreZ = centreZoneZ
        rebase((centreZoneX - 6) * 8, (centreZoneZ - 6) * 8)
    }

    /** TS `Client.minusedlevel` — the level the local player stands on. */
    var minusedlevel: Int = 0

    /**
     * TS `Client.minimapFlagX/Z`: the red destination flag drawn on the
     * minimap (mapmarker sprite 0). BuildArea-plane TILE coords, 0 = off
     * (TS sentinel). Written from the MoveClick packet (route[0], TS 6110),
     * shifted with the base on every rebase (TS 7317) and cleared when the
     * local player reaches it (TS addPlayers `x >> 7 === flagX`, 4415).
     */
    var minimapFlagX = 0
    var minimapFlagZ = 0

    /**
     * TS `Client.hintType/Npc/Player/TileX/TileZ/Height/Offset*`: the quest
     * arrow overlay state (`HINT_ARROW`; 1 = npc, 2 = tile, 10 = player).
     */
    var hintType: Int = 0
    var hintNpc: Int = -1
    var hintPlayer: Int = -1
    var hintTileX: Int = 0
    var hintTileZ: Int = 0
    var hintHeight: Int = 0
    var hintOffsetX: Int = 64
    var hintOffsetZ: Int = 64

    /** TS `Client.loopCycle`. */
    var loopCycle: Int = 0

    /** TS `Client.mapBuildBaseX/Z` — tile origin of the built zone. */
    var baseX: Int = 0
    var baseZ: Int = 0

    /**
     * Centre zone the current [baseX]/[baseZ] frame was built around
     * (`RebuildNormal` zone; set by GameLoop with the base). Tracked so the
     * pump can tell a mid-game centre change from a repeat packet.
     */
    var centreX: Int = 0
    var centreZ: Int = 0

    /**
     * 289 fork protocol: entity/zone field order and bit variants follow the
     * 289 wire. Lives package-side ([legacyEntityWire]) so ClientPlayer sees
     * the same flag; this is a read-through for the decode sites.
     */
    var legacy: Boolean
        get() = legacyEntityWire
        set(value) { legacyEntityWire = value }

    /** TS `Client.playerOp`/`playerOpPriority` (SET_PLAYER_OP driven). */
    val playerOps = arrayOfNulls<String>(5)
    val playerOpPriority = BooleanArray(5)

    /** TS `combatColourCode`: green→red scale between viewer and target levels. */
    fun combatColourCode(viewerLevel: Int, otherLevel: Int): String {
        val diff = viewerLevel - otherLevel
        return when {
            diff < -9 -> "@red@"
            diff < -6 -> "@or3@"
            diff < -3 -> "@or2@"
            diff < 0 -> "@or1@"
            diff > 9 -> "@gre@"
            diff > 6 -> "@gr3@"
            diff > 3 -> "@gr2@"
            diff > 0 -> "@gr1@"
            else -> "@yel@"
        }
    }

    /**
     * TS chat console queue (`chatType`/`chatUsername`/`chatText`, newest at
     * 0). Say/CHAT handlers push via [addChat].
     */
    val chatType = IntArray(100).also { it.fill(-1) }
    val chatSender = arrayOfNulls<String>(100)
    val chatText = arrayOfNulls<String>(100)

    fun addChat(type: Int, message: String, sender: String?) {
        for (i in 99 downTo 1) {
            chatType[i] = chatType[i - 1]
            chatSender[i] = chatSender[i - 1]
            chatText[i] = chatText[i - 1]
        }
        chatType[0] = type
        chatSender[0] = sender
        chatText[0] = message
    }

    /** Newest [max] console lines, oldest first, in `"sender: text"` form. */
    fun chatLines(max: Int = 5): List<String> {
        val out = ArrayList<String>(max)
        for (i in max - 1 downTo 0) {
            val text = chatText[i] ?: continue
            val sender = chatSender[i]
            out += if (sender.isNullOrEmpty()) text else "$sender: $text"
        }
        return out
    }

    private val entityRemovalIds = IntArray(2000)
    private val entityUpdateIds = IntArray(2000)
    private var entityRemovalCount = 0
    private var entityUpdateCount = 0

    // ------------------------------------------------------------------ decode

    /** TS `getNpcPos` (NPC_INFO, opcode 71). */
    fun getNpcPos(buf: Packet, size: Int) {
        entityRemovalCount = 0
        entityUpdateCount = 0

        getNpcPosOldVis(buf, size)
        getNpcPosNewVis(buf, size)
        getNpcPosExtended(buf)

        for (i in 0 until entityRemovalCount) {
            val index = entityRemovalIds[i]
            val npc = npc[index]

            if (npc != null && npc.cycle != loopCycle) {
                npc.type = null
                this.npc[index] = null
            }
        }

        check(buf.pos == size) { "getnpcpos size mismatch pos:${buf.pos} psize:$size" }

        for (i in 0 until npcCount) {
            checkNotNull(npc[npcIds[i]]) { "null entry in npc list - pos:$i size:$npcCount" }
        }
    }

    private fun getNpcPosOldVis(buf: Packet, size: Int) {
        buf.gBitStart()

        val count = buf.gBit(8)
        if (count < npcCount) {
            for (i in count until npcCount) {
                entityRemovalIds[entityRemovalCount++] = npcIds[i]
            }
        }

        require(count <= npcCount) { "Too many npcs (count=$count npcCount=$npcCount)" }

        npcCount = 0
        for (i in 0 until count) {
            val index = npcIds[i]
            val npc = npc[index]

            val info = buf.gBit(1)
            if (info == 0) {
                npcIds[npcCount++] = index
                npc!!.cycle = loopCycle
            } else {
                val op = buf.gBit(2)

                if (op == 0) {
                    npcIds[npcCount++] = index
                    npc!!.cycle = loopCycle
                    entityUpdateIds[entityUpdateCount++] = index
                } else if (op == 1) {
                    npcIds[npcCount++] = index
                    npc!!.cycle = loopCycle

                    val walkDir = buf.gBit(3)
                    npc.moveCode(false, walkDir)

                    val extendedInfo = buf.gBit(1)
                    if (extendedInfo == 1) {
                        entityUpdateIds[entityUpdateCount++] = index
                    }
                } else if (op == 2) {
                    npcIds[npcCount++] = index
                    npc!!.cycle = loopCycle

                    val walkDir = buf.gBit(3)
                    npc.moveCode(true, walkDir)

                    val runDir = buf.gBit(3)
                    npc.moveCode(true, runDir)

                    val extendedInfo = buf.gBit(1)
                    if (extendedInfo == 1) {
                        entityUpdateIds[entityUpdateCount++] = index
                    }
                } else if (op == 3) {
                    entityRemovalIds[entityRemovalCount++] = index
                }
            }
        }
    }

    private fun getNpcPosNewVis(buf: Packet, size: Int) {
        while (buf.bitPosReader() + 21 < size * 8) {
            val index = buf.gBit(14)
            if (index == 16383) {
                break
            }

            if (npc[index] == null) {
                npc[index] = ClientNpc()
            }

            val npc = npc[index]
            npcIds[npcCount++] = index

            // 377 add order: nid(14), extend-flag(1), z(5), x(5), jump(1), ntype(13)
            // 289 add order: nid(14), ntype(11), x(5), z(5), jump(1), extend(1)
            if (legacy) {
                if (npc != null) {
                    npc.cycle = loopCycle
                    npc.type = NpcType.list(buf.gBit(11))
                    npc.size = npc.type!!.size
                    npc.turnspeed = npc.type!!.turnspeed
                    npc.walkanim = npc.type!!.walkanim
                    npc.walkanim_b = npc.type!!.walkanimB
                    npc.walkanim_l = npc.type!!.walkanimR
                    npc.walkanim_r = npc.type!!.walkanimL
                    npc.readyanim = npc.type!!.readyanim
                } else {
                    buf.gBit(11)
                }

                var dxL = buf.gBit(5)
                if (dxL > 15) {
                    dxL -= 32
                }
                var dzL = buf.gBit(5)
                if (dzL > 15) {
                    dzL -= 32
                }
                val jumpL = buf.gBit(1)
                val extendedL = buf.gBit(1)

                npc!!.teleport(jumpL == 1, localPlayer.routeX[0] + dxL, localPlayer.routeZ[0] + dzL)
                if (extendedL == 1) {
                    entityUpdateIds[entityUpdateCount++] = index
                }
                continue
            }
            val extendedInfo = buf.gBit(1)

            var dz = buf.gBit(5)
            if (dz > 15) {
                dz -= 32
            }

            var dx = buf.gBit(5)
            if (dx > 15) {
                dx -= 32
            }

            val jump = buf.gBit(1)

            if (npc != null) {
                npc.cycle = loopCycle
                npc.type = NpcType.list(buf.gBit(13))
                npc.size = npc.type!!.size
                npc.turnspeed = npc.type!!.turnspeed
                npc.walkanim = npc.type!!.walkanim
                npc.walkanim_b = npc.type!!.walkanimB
                npc.walkanim_l = npc.type!!.walkanimR
                npc.walkanim_r = npc.type!!.walkanimL
                npc.readyanim = npc.type!!.readyanim
            } else {
                buf.gBit(13)
            }

            npc!!.teleport(jump == 1, localPlayer.routeX[0] + dx, localPlayer.routeZ[0] + dz)

            if (extendedInfo == 1) {
                entityUpdateIds[entityUpdateCount++] = index
            }
        }

        buf.gBitEnd()
    }

    private fun getNpcPosExtended(buf: Packet) {
        for (i in 0 until entityUpdateCount) {
            val id = entityUpdateIds[i]
            val npc = npc[id] ?: error("npc update for absent npc $id")

            val mask = buf.g1()

            if (legacy) {
                // 289 fork npc blocks (2004): DAMAGE2 0x1, ANIM 0x2,
                // FACE_ENTITY 0x4, SAY 0x8, DAMAGE 0x10, CHANGE_TYPE 0x20,
                // SPOT_ANIM 0x40, FACE_COORD 0x80 — plain fields.
                getNpcPosExtended289(npc, mask, buf)
                continue
            }

            // 377 block order (engine NpcInfoEncoder.writeBlocks)
            if (mask and NpcUpdate.CHANGETYPE != 0) {
                npc.type = NpcType.list(buf.g2_alt2())
                npc.size = npc.type!!.size
                npc.turnspeed = npc.type!!.turnspeed
                npc.walkanim = npc.type!!.walkanim
                npc.walkanim_b = npc.type!!.walkanimB
                npc.walkanim_l = npc.type!!.walkanimR
                npc.walkanim_r = npc.type!!.walkanimL
                npc.readyanim = npc.type!!.readyanim
            }

            if (mask and NpcUpdate.FACEENTITY != 0) {
                npc.faceEntity = buf.g2_alt1()
                if (npc.faceEntity == 65535) {
                    npc.faceEntity = -1
                }
            }

            if (mask and NpcUpdate.HITMARK != 0) {
                val damage = buf.g1_alt1()
                val damageType = buf.g1_alt1()

                npc.addHitmark(loopCycle, damageType, damage)
                npc.combatCycle = loopCycle + 300
                npc.health = buf.g1()
                npc.totalHealth = buf.g1_alt3()
            }

            if (mask and NpcUpdate.SPOTANIM != 0) {
                npc.spotanimId = buf.g2()
                val info = buf.g4_alt2()

                npc.spotanimHeight = info shr 16
                npc.spotanimLastCycle = loopCycle + (info and 0xffff)
                npc.spotanimFrame = 0
                npc.spotanimCycle = 0

                if (npc.spotanimLastCycle > loopCycle) {
                    npc.spotanimFrame = -1
                }

                if (npc.spotanimId == 65535) {
                    npc.spotanimId = -1
                }
            }

            if (mask and NpcUpdate.SAY != 0) {
                npc.chatMessage = buf.gjstr()
                npc.chatTimer = 100
            }

            if (mask and NpcUpdate.FACESQUARE != 0) {
                // engine-377 `NpcInfoFaceCoord.encode` = p2_alt3(x), p2_alt1(z)
                // (the 289 fork uses plain p2 — see getNpcPosExtended289).
                npc.faceSquareX = buf.g2_alt3()
                npc.faceSquareZ = buf.g2_alt1()
            }

            if (mask and NpcUpdate.ANIM != 0) {
                var anim = buf.g2()
                if (anim == 65535) {
                    anim = -1
                }

                if (anim == npc.primaryAnim) {
                    npc.primaryAnimLoop = 0
                }

                val delay = buf.g1_alt3()
                npc.primaryAnim = applyAnim(npc, anim, delay, npc.primaryAnim)
            }

            if (mask and NpcUpdate.HITMARK2 != 0) {
                val damage = buf.g1_alt3()
                val damageType = buf.g1_alt3()

                npc.addHitmark(loopCycle, damageType, damage)
                npc.combatCycle = loopCycle + 300
                npc.health = buf.g1()
                npc.totalHealth = buf.g1_alt2()
            }
        }
    }

    /** 289 fork npc update blocks in wire order, plain fields throughout. */
    private fun getNpcPosExtended289(npc: ClientNpc, mask: Int, buf: Packet) {
        if (mask and 0x1 != 0) { // DAMAGE2
            val damage = buf.g1()
            val damageType = buf.g1()
            npc.addHitmark(loopCycle, damageType, damage)
            npc.combatCycle = loopCycle + 300
            npc.health = buf.g1()
            npc.totalHealth = buf.g1()
        }

        if (mask and 0x2 != 0) { // ANIM
            var anim = buf.g2()
            if (anim == 65535) {
                anim = -1
            }
            if (anim == npc.primaryAnim) {
                npc.primaryAnimLoop = 0
            }
            val delay = buf.g1()
            npc.primaryAnim = applyAnim(npc, anim, delay, npc.primaryAnim)
        }

        if (mask and 0x4 != 0) { // FACE_ENTITY
            npc.faceEntity = buf.g2()
            if (npc.faceEntity == 65535) {
                npc.faceEntity = -1
            }
        }

        if (mask and 0x8 != 0) { // SAY
            npc.chatMessage = buf.gjstr()
            npc.chatTimer = 100
        }

        if (mask and 0x10 != 0) { // DAMAGE
            val damage = buf.g1()
            val damageType = buf.g1()
            npc.addHitmark(loopCycle, damageType, damage)
            npc.combatCycle = loopCycle + 300
            npc.health = buf.g1()
            npc.totalHealth = buf.g1()
        }

        if (mask and 0x20 != 0) { // CHANGE_TYPE
            npc.type = NpcType.list(buf.g2())
            npc.size = npc.type!!.size
            npc.turnspeed = npc.type!!.turnspeed
            npc.walkanim = npc.type!!.walkanim
            npc.walkanim_b = npc.type!!.walkanimB
            npc.walkanim_l = npc.type!!.walkanimR
            npc.walkanim_r = npc.type!!.walkanimL
            npc.readyanim = npc.type!!.readyanim
        }

        if (mask and 0x40 != 0) { // SPOT_ANIM
            npc.spotanimId = buf.g2()
            val info = buf.g4()

            npc.spotanimHeight = info shr 16
            npc.spotanimLastCycle = loopCycle + (info and 0xffff)
            npc.spotanimFrame = 0
            npc.spotanimCycle = 0

            if (npc.spotanimLastCycle > loopCycle) {
                npc.spotanimFrame = -1
            }

            if (npc.spotanimId == 65535) {
                npc.spotanimId = -1
            }
        }

        if (mask and 0x80 != 0) { // FACE_COORD
            npc.faceSquareX = buf.g2()
            npc.faceSquareZ = buf.g2()
        }
    }

    /**
     * TS `entityAnim` primary-anim restart rules; returns the new primaryAnim
     * id (the reference assigns inline; returned here for the npc/player cases).
     */
    private fun applyAnim(e: ClientEntity, anim: Int, delay: Int, oldPrimary: Int): Int {
        if (oldPrimary == anim && anim != -1) {
            val restartMode = SeqType.list[anim].duplicatebehaviour

            if (restartMode == SeqType.Companion.RestartMode.RESET) {
                e.primaryAnimFrame = 0
                e.primaryAnimCycle = 0
                e.primaryAnimDelay = delay
                e.primaryAnimLoop = 0
            } else if (restartMode == SeqType.Companion.RestartMode.RESETLOOP) {
                e.primaryAnimLoop = 0
            }
            return oldPrimary
        } else if (anim == -1 || oldPrimary == -1 || SeqType.list[anim].priority >= SeqType.list[oldPrimary].priority) {
            e.primaryAnimFrame = 0
            e.primaryAnimCycle = 0
            e.primaryAnimDelay = delay
            e.primaryAnimLoop = 0
            e.preanimRouteLength = e.routeLength
            return anim
        }
        return oldPrimary
    }

    /** TS `getPlayerPos` (PLAYER_INFO, opcode 90). */
    fun getPlayerPos(buf: Packet, size: Int) {
        entityRemovalCount = 0
        entityUpdateCount = 0

        getPlayerPosLocal(buf)
        getPlayerPosOldVis(buf)
        getPlayerPosNewVis(buf, size)
        getPlayerPosExtended(buf)

        for (i in 0 until entityRemovalCount) {
            val index = entityRemovalIds[i]
            val player = players[index]
            if (player != null && player.cycle != loopCycle) {
                players[index] = null
            }
        }

        check(buf.pos == size) { "getplayerpos size mismatch pos:${buf.pos} psize:$size" }

        for (index in 0 until playerCount) {
            checkNotNull(players[playerIds[index]]) { "null entry in pl list - pos:$index size:$playerCount" }
        }
    }

    private fun getPlayerPosLocal(buf: Packet) {
        buf.gBitStart()

        val info = buf.gBit(1)
        if (info != 0) {
            val op = buf.gBit(2)

            if (op == 0) {
                entityUpdateIds[entityUpdateCount++] = LOCAL_PLAYER_INDEX
            } else if (op == 1) {
                val walkDir = buf.gBit(3)
                localPlayer.moveCode(false, walkDir)

                val extendedInfo = buf.gBit(1)
                if (extendedInfo == 1) {
                    entityUpdateIds[entityUpdateCount++] = LOCAL_PLAYER_INDEX
                }
            } else if (op == 2) {
                val walkDir = buf.gBit(3)
                localPlayer.moveCode(true, walkDir)

                val runDir = buf.gBit(3)
                localPlayer.moveCode(true, runDir)

                val extendedInfo = buf.gBit(1)
                if (extendedInfo == 1) {
                    entityUpdateIds[entityUpdateCount++] = LOCAL_PLAYER_INDEX
                }
            } else if (op == 3) {
                // 377 teleport bit order: jump(1), y(2), z(7), x(7);
                // 289 fork order: y(2), x(7), z(7), jump(1)
                var jump = 0
                if (legacy) {
                    minusedlevel = buf.gBit(2)
                    val lx = buf.gBit(7)
                    val lz = buf.gBit(7)
                    jump = buf.gBit(1)
                    run {
                        val sX = if (lx > 63) lx - 128 else lx
                        val sZ = if (lz > 63) lz - 128 else lz
                        android.util.Log.i(
                            "LC377TP",
                            "TELEPORT jump=$jump base=$baseX,$baseZ " +
                                "abs=${baseX + sX},${baseZ + sZ} " +
                                "was=${baseX + localPlayer.routeX[0]},${baseZ + localPlayer.routeZ[0]} " +
                                "cycle=$loopCycle (289)",
                        )
                    }
                    localPlayer.teleport(jump == 1, lx, lz)

                    val extendedInfo = buf.gBit(1)
                    if (extendedInfo == 1) {
                        entityUpdateIds[entityUpdateCount++] = LOCAL_PLAYER_INDEX
                    }
                    return
                }
                jump = buf.gBit(1)
                minusedlevel = buf.gBit(2)
                val localZ = buf.gBit(7)
                val localX = buf.gBit(7)

                // Watchdog (user report "teleported ~50 tiles while walking"):
                // this packet is the ONLY way the engine can jump the local
                // player; record it with absolute coords for the roam monitor.
                run {
                    val sX = if (localX > 63) localX - 128 else localX
                    val sZ = if (localZ > 63) localZ - 128 else localZ
                    android.util.Log.i(
                        "LC377TP",
                        "TELEPORT jump=$jump base=$baseX,$baseZ " +
                            "abs=${baseX + sX},${baseZ + sZ} " +
                            "was=${baseX + localPlayer.routeX[0]},${baseZ + localPlayer.routeZ[0]} " +
                            "cycle=$loopCycle",
                    )
                }

                localPlayer.teleport(jump == 1, localX, localZ)

                val extendedInfo = buf.gBit(1)
                if (extendedInfo == 1) {
                    entityUpdateIds[entityUpdateCount++] = LOCAL_PLAYER_INDEX
                }
            }
        }
    }

    private fun getPlayerPosOldVis(buf: Packet) {
        val count = buf.gBit(8)

        if (count < playerCount) {
            for (i in count until playerCount) {
                entityRemovalIds[entityRemovalCount++] = playerIds[i]
            }
        }

        require(count <= playerCount) { "Too many players" }

        playerCount = 0
        for (i in 0 until count) {
            val index = playerIds[i]
            val player = players[index]

            val info = buf.gBit(1)
            if (info == 0) {
                playerIds[playerCount++] = index
                player!!.cycle = loopCycle
            } else {
                val op = buf.gBit(2)

                if (op == 0) {
                    playerIds[playerCount++] = index
                    player!!.cycle = loopCycle

                    entityUpdateIds[entityUpdateCount++] = index
                } else if (op == 1) {
                    playerIds[playerCount++] = index
                    player!!.cycle = loopCycle

                    val walkDir = buf.gBit(3)
                    player.moveCode(false, walkDir)

                    val extendedInfo = buf.gBit(1)
                    if (extendedInfo == 1) {
                        entityUpdateIds[entityUpdateCount++] = index
                    }
                } else if (op == 2) {
                    playerIds[playerCount++] = index
                    player!!.cycle = loopCycle

                    val walkDir = buf.gBit(3)
                    player.moveCode(true, walkDir)

                    val runDir = buf.gBit(3)
                    player.moveCode(true, runDir)

                    val extendedInfo = buf.gBit(1)
                    if (extendedInfo == 1) {
                        entityUpdateIds[entityUpdateCount++] = index
                    }
                } else if (op == 3) {
                    entityRemovalIds[entityRemovalCount++] = index
                }
            }
        }
    }

    private fun getPlayerPosNewVis(buf: Packet, size: Int) {
        while (buf.bitPosReader() + 10 < size * 8) {
            val index = buf.gBit(11)
            if (index == 2047) {
                break
            }

            if (players[index] == null) {
                players[index] = ClientPlayer()

                playerAppearanceBuffer[index]?.let { appearance ->
                    players[index]!!.setAppearance(appearance)
                }
            }

            playerIds[playerCount++] = index
            val player = players[index]!!
            player.cycle = loopCycle

            var dx = buf.gBit(5)
            if (dx > 15) {
                dx -= 32
            }

            var dz = buf.gBit(5)
            if (dz > 15) {
                dz -= 32
            }

            val jump = buf.gBit(1)

            player.teleport(jump == 1, localPlayer.routeX[0] + dx, localPlayer.routeZ[0] + dz)

            val extendedInfo = buf.gBit(1)
            if (extendedInfo == 1) {
                entityUpdateIds[entityUpdateCount++] = index
            }
        }

        buf.gBitEnd()
    }

    private fun getPlayerPosExtended(buf: Packet) {
        for (i in 0 until entityUpdateCount) {
            val index = entityUpdateIds[i]
            val player = players[index] ?: error("player update for absent player $index")

            var mask = buf.g1()
            if (legacy) {
                // 289 fork: BIG flag is 0x80, then the high mask byte (ip2)
                if (mask and 0x80 != 0) {
                    mask += buf.g1() shl 8
                }
                getPlayerPosDecodeExtended289(player, index, mask, buf)
                continue
            }
            if (mask and PlayerUpdate.BIG_UPDATE != 0) {
                mask += buf.g1() shl 8
            }

            getPlayerPosDecodeExtended(player, index, mask, buf)
        }
    }

    /**
     * 289 fork update-block decode. Bit values (2004): APPEARANCE 0x1,
     * ANIM 0x2, FACE_ENTITY 0x4, SAY 0x8, DAMAGE 0x10, FACE_COORD 0x20,
     * CHAT 0x40, BIG 0x80, SPOT_ANIM 0x100, EXACT_MOVE 0x200, DAMAGE2 0x400;
     * block order APPEAR, ANIM, FACE_ENT, SAY, DAMAGE, FACE_COORD, CHAT,
     * SPOT, EXACT, DAMAGE2 — every field on the wire is plain-encoded.
     */
    private fun getPlayerPosDecodeExtended289(player: ClientPlayer, index: Int, mask: Int, buf: Packet) {
        if (mask and 0x1 != 0) { // APPEARANCE
            val length = buf.g1()
            val data = ByteArray(length)
            buf.gdataInto(data, 0, length)
            val appearance = Packet(data)
            playerAppearanceBuffer[index] = appearance
            player.setAppearance(appearance)
        }

        if (mask and 0x2 != 0) { // ANIM
            var seqId = buf.g2()
            if (seqId == 65535) {
                seqId = -1
            }
            if (seqId == player.primaryAnim) {
                player.primaryAnimLoop = 0
            }
            val delay = buf.g1()
            player.primaryAnim = applyAnim(player, seqId, delay, player.primaryAnim)
        }

        if (mask and 0x4 != 0) { // FACE_ENTITY
            player.faceEntity = buf.g2()
            if (player.faceEntity == 65535) {
                player.faceEntity = -1
            }
        }

        if (mask and 0x8 != 0) { // SAY
            player.chatMessage = buf.gjstr()

            if (player.chatMessage!!.startsWith("~")) {
                player.chatMessage = player.chatMessage!!.substring(1)
                addChat(2, player.chatMessage!!, player.name)
            } else if (player === localPlayer) {
                addChat(2, player.chatMessage!!, player.name)
            }

            player.chatColour = 0
            player.chatEffect = 0
            player.chatTimer = 150
        }

        if (mask and 0x10 != 0) { // DAMAGE
            val damage = buf.g1()
            val damageType = buf.g1()
            player.addHitmark(loopCycle, damageType, damage)
            player.combatCycle = loopCycle + 400
            player.health = buf.g1()
            player.totalHealth = buf.g1()
        }

        if (mask and 0x20 != 0) { // FACE_COORD
            player.faceSquareX = buf.g2()
            player.faceSquareZ = buf.g2()
        }

        if (mask and 0x40 != 0) { // CHAT — 289: (colour<<8|effect) g2, type g1, len g1
            val colourEffect = buf.g2()
            val type = buf.g1()
            val length = buf.g1()
            val start = buf.pos

            if (player.name != null && player.ready) {
                try {
                    val data = ByteArray(length)
                    buf.gdataInto(data, 0, length)
                    val uncompressed = WordPack.unpack(Packet(data), length)
                    val filtered = runCatching { WordFilter.filter(uncompressed) }.getOrDefault(uncompressed)
                    player.chatMessage = filtered
                    player.chatColour = colourEffect shr 8
                    player.chatEffect = colourEffect and 0xff
                    player.chatTimer = 150
                    addChat(if (type in 1..3) 1 else 2, filtered, player.name)
                } catch (_: Exception) {
                    // malformed chat is dropped; the pos reset below keeps sync
                }
            }

            buf.pos = start + length
        }

        if (mask and 0x100 != 0) { // SPOT_ANIM
            player.spotanimId = buf.g2()
            val heightDelay = buf.g4()

            player.spotanimHeight = heightDelay shr 16
            player.spotanimLastCycle = loopCycle + (heightDelay and 0xffff)
            player.spotanimFrame = 0
            player.spotanimCycle = 0

            if (player.spotanimLastCycle > loopCycle) {
                player.spotanimFrame = -1
            }

            if (player.spotanimId == 65535) {
                player.spotanimId = -1
            }
        }

        if (mask and 0x200 != 0) { // EXACT_MOVE — 289 sends END cycle before START cycle
            player.exactStartX = buf.g1()
            player.exactStartZ = buf.g1()
            player.exactEndX = buf.g1()
            player.exactEndZ = buf.g1()
            player.exactMoveEnd = buf.g2() + loopCycle
            player.exactMoveStart = buf.g2() + loopCycle
            player.exactMoveFacing = buf.g1()

            player.abortRoute()
        }

        if (mask and 0x400 != 0) { // DAMAGE2 (289: same 4-plain layout)
            val damage = buf.g1()
            val damageType = buf.g1()
            player.addHitmark(loopCycle, damageType, damage)
            player.combatCycle = loopCycle + 400
            player.health = buf.g1()
            player.totalHealth = buf.g1()
        }
    }

    private fun getPlayerPosDecodeExtended(player: ClientPlayer, index: Int, mask: Int, buf: Packet) {
        // 377 block order (engine writeBlocks): ANIM, SAY, EXACT_MOVE,
        // FACE_ENTITY, FACE_COORD, SPOT_ANIM, APPEARANCE, DAMAGE, CHAT, DAMAGE2.
        if (mask and PlayerUpdate.ANIM != 0) {
            var seqId = buf.g2()
            if (seqId == 65535) {
                seqId = -1
            }

            if (seqId == player.primaryAnim) {
                player.primaryAnimLoop = 0
            }

            val delay = buf.g1_alt3()
            player.primaryAnim = applyAnim(player, seqId, delay, player.primaryAnim)
        }

        if (mask and PlayerUpdate.SAY != 0) {
            player.chatMessage = buf.gjstr()

            if (player.chatMessage!!.startsWith("~")) {
                player.chatMessage = player.chatMessage!!.substring(1)
                addChat(2, player.chatMessage!!, player.name)
            } else if (player === localPlayer) {
                addChat(2, player.chatMessage!!, player.name)
            }

            player.chatColour = 0
            player.chatEffect = 0
            player.chatTimer = 150
        }

        if (mask and PlayerUpdate.EXACTMOVE != 0) {
            player.exactStartX = buf.g1_alt1()
            player.exactStartZ = buf.g1_alt2()
            player.exactEndX = buf.g1_alt3()
            player.exactEndZ = buf.g1()
            player.exactMoveStart = buf.g2() + loopCycle
            player.exactMoveEnd = buf.g2_alt2() + loopCycle
            player.exactMoveFacing = buf.g1()

            player.abortRoute()
        }

        if (mask and PlayerUpdate.FACEENTITY != 0) {
            player.faceEntity = buf.g2_alt2()
            if (player.faceEntity == 65535) {
                player.faceEntity = -1
            }
        }

        if (mask and PlayerUpdate.FACESQUARE != 0) {
            player.faceSquareX = buf.g2()
            player.faceSquareZ = buf.g2()
        }

        if (mask and PlayerUpdate.SPOTANIM != 0) {
            player.spotanimId = buf.g2_alt2()
            val heightDelay = buf.g4_alt2()

            player.spotanimHeight = heightDelay shr 16
            player.spotanimLastCycle = loopCycle + (heightDelay and 0xffff)
            player.spotanimFrame = 0
            player.spotanimCycle = 0

            if (player.spotanimLastCycle > loopCycle) {
                player.spotanimFrame = -1
            }

            if (player.spotanimId == 65535) {
                player.spotanimId = -1
            }
        }

        if (mask and PlayerUpdate.APPEARANCE != 0) {
            val length = buf.g1()

            // the engine sends the appearance block reversed (`pdata_alt1`);
            // `gdata_alt1` restores the field order `setAppearance` expects
            val data = buf.gdata_alt1(length)
            val appearance = Packet(data)

            playerAppearanceBuffer[index] = appearance
            player.setAppearance(appearance)
        }

        if (mask and PlayerUpdate.HITMARK != 0) {
            val damage = buf.g1_alt1()
            val damageType = buf.g1_alt3()

            player.addHitmark(loopCycle, damageType, damage)
            player.combatCycle = loopCycle + 300
            player.health = buf.g1_alt2()
            player.totalHealth = buf.g1()
        }

        if (mask and PlayerUpdate.CHAT != 0) {
            val colourEffect = buf.g2()
            buf.g1_alt2() // ignored flag (ignore-list lands with phase 5)
            val length = buf.g1_alt1()
            val start = buf.pos

            if (player.name != null && player.ready) {
                try {
                    val data = buf.gdata_alt2(length)
                    val uncompressed = WordPack.unpack(Packet(data), length)
                    val filtered = runCatching { WordFilter.filter(uncompressed) }.getOrDefault(uncompressed)
                    player.chatMessage = filtered
                    player.chatColour = colourEffect shr 8
                    player.chatEffect = colourEffect and 0xff
                    player.chatTimer = 150
                    addChat(2, filtered, player.name)
                } catch (_: Exception) {
                    // TS swallows unpack failures silently
                }
            }

            buf.pos = start + length
        }

        if (mask and PlayerUpdate.HITMARK2 != 0) {
            val damage = buf.g1_alt3()
            val damageType = buf.g1_alt2()

            player.addHitmark(loopCycle, damageType, damage)
            player.combatCycle = loopCycle + 300
            player.health = buf.g1_alt3()
            player.totalHealth = buf.g1()
        }
    }

    // ------------------------------------------------------------------- cycle

    /** One client cycle (TS gameLoop calls `movePlayers`/`moveNpcs` per cycle). */
    fun cycle() {
        loopCycle++
        // TS addPlayers head: the destination flag clears once the player
        // stands on the flagged tile.
        if (minimapFlagX != 0 &&
            localPlayer.x shr 7 == minimapFlagX &&
            localPlayer.z shr 7 == minimapFlagZ
        ) {
            minimapFlagX = 0
            minimapFlagZ = 0
        }
        // animated locs (torches, doors…) read the same clock through
        // `ClientLocAnim.loopCycle` (TS `Client.loopCycle`)
        ClientLocAnim.loopCycle = loopCycle
        movePlayers()
        moveNpcs()
        locChangeDoQueue()
    }

    private fun movePlayers() {
        for (i in -1 until playerCount) {
            val index = if (i == -1) LOCAL_PLAYER_INDEX else playerIds[i]
            players[index]?.let { moveEntity(it) }
        }
    }

    private fun moveNpcs() {
        for (i in 0 until npcCount) {
            val id = npcIds[i]
            val npc = npc[id]
            if (npc != null && npc.type != null) {
                moveEntity(npc)
            }
        }
    }

    private fun moveEntity(e: ClientEntity) {
        if (e.x < 128 || e.z < 128 || e.x >= 13184 || e.z >= 13184) {
            e.primaryAnim = -1
            e.spotanimId = -1
            e.exactMoveEnd = 0
            e.exactMoveStart = 0
            e.x = e.routeX[0] * 128 + e.size * 64
            e.z = e.routeZ[0] * 128 + e.size * 64
            e.abortRoute()
        }

        if (e === localPlayer && (e.x < 1536 || e.z < 1536 || e.x >= 11776 || e.z >= 11776)) {
            e.primaryAnim = -1
            e.spotanimId = -1
            e.exactMoveEnd = 0
            e.exactMoveStart = 0
            e.x = e.routeX[0] * 128 + e.size * 64
            e.z = e.routeZ[0] * 128 + e.size * 64
            e.abortRoute()
        }

        if (e.exactMoveEnd > loopCycle) {
            exactMove1(e)
        } else if (e.exactMoveStart >= loopCycle) {
            exactMove2(e)
        } else {
            routeMove(e)
        }

        entityFace(e)
        entityAnim(e)
    }

    private fun exactMove1(e: ClientEntity) {
        val delta = e.exactMoveEnd - loopCycle
        val dstX = e.exactStartX * 128 + e.size * 64
        val dstZ = e.exactStartZ * 128 + e.size * 64

        e.x += (dstX - e.x) / delta
        e.z += (dstZ - e.z) / delta

        e.animDelayMove = 0

        when (e.exactMoveFacing) {
            0 -> e.dstYaw = 1024
            1 -> e.dstYaw = 1536
            2 -> e.dstYaw = 0
            3 -> e.dstYaw = 512
        }
    }

    private fun exactMove2(e: ClientEntity) {
        if (e.exactMoveStart == loopCycle ||
            e.primaryAnim == -1 ||
            e.primaryAnimDelay != 0 ||
            e.primaryAnimCycle + 1 > SeqType.list[e.primaryAnim].getDelay(e.primaryAnimFrame)
        ) {
            val duration = e.exactMoveStart - e.exactMoveEnd
            val delta = loopCycle - e.exactMoveEnd
            val dx0 = e.exactStartX * 128 + e.size * 64
            val dz0 = e.exactStartZ * 128 + e.size * 64
            val dx1 = e.exactEndX * 128 + e.size * 64
            val dz1 = e.exactEndZ * 128 + e.size * 64
            e.x = (dx0 * (duration - delta) + dx1 * delta) / duration
            e.z = (dz0 * (duration - delta) + dz1 * delta) / duration
        }

        e.animDelayMove = 0

        when (e.exactMoveFacing) {
            0 -> e.dstYaw = 1024
            1 -> e.dstYaw = 1536
            2 -> e.dstYaw = 0
            3 -> e.dstYaw = 512
        }

        e.yaw = e.dstYaw
    }

    private fun routeMove(e: ClientEntity) {
        e.secondaryAnim = e.readyanim

        if (e.routeLength == 0) {
            e.animDelayMove = 0
            return
        }

        if (e.primaryAnim != -1 && e.primaryAnimDelay == 0) {
            val seq = SeqType.list[e.primaryAnim]
            if (e.preanimRouteLength > 0 && seq.preanimMove == SeqType.Companion.PreanimMove.DELAYMOVE) {
                e.animDelayMove++
                return
            }

            if (e.preanimRouteLength <= 0 && seq.postanimMove == SeqType.Companion.PostanimMove.DELAYMOVE) {
                e.animDelayMove++
                return
            }
        }

        val x = e.x
        val z = e.z
        val dstX = e.routeX[e.routeLength - 1] * 128 + e.size * 64
        val dstZ = e.routeZ[e.routeLength - 1] * 128 + e.size * 64

        if (dstX - x > 256 || dstX - x < -256 || dstZ - z > 256 || dstZ - z < -256) {
            e.x = dstX
            e.z = dstZ
            return
        }

        if (x < dstX) {
            if (z < dstZ) {
                e.dstYaw = 1280
            } else if (z > dstZ) {
                e.dstYaw = 1792
            } else {
                e.dstYaw = 1536
            }
        } else if (x > dstX) {
            if (z < dstZ) {
                e.dstYaw = 768
            } else if (z > dstZ) {
                e.dstYaw = 256
            } else {
                e.dstYaw = 512
            }
        } else if (z < dstZ) {
            e.dstYaw = 1024
        } else {
            e.dstYaw = 0
        }

        var deltaYaw = (e.dstYaw - e.yaw) and 0x7ff
        if (deltaYaw > 1024) {
            deltaYaw -= 2048
        }

        var seqId = e.walkanim_b
        if (deltaYaw >= -256 && deltaYaw <= 256) {
            seqId = e.walkanim
        } else if (deltaYaw >= 256 && deltaYaw < 768) {
            seqId = e.walkanim_r
        } else if (deltaYaw >= -768 && deltaYaw <= -256) {
            seqId = e.walkanim_l
        }

        if (seqId == -1) {
            seqId = e.walkanim
        }

        e.secondaryAnim = seqId

        var moveSpeed = 4
        if (e.yaw != e.dstYaw && e.faceEntity == -1 && e.turnspeed != 0) {
            moveSpeed = 2
        }
        if (e.routeLength > 2) {
            moveSpeed = 6
        }
        if (e.routeLength > 3) {
            moveSpeed = 8
        }
        if (e.animDelayMove > 0 && e.routeLength > 1) {
            moveSpeed = 8
            e.animDelayMove--
        }
        if (e.routeRun[e.routeLength - 1]) {
            moveSpeed = moveSpeed shl 0x1
        }

        if (moveSpeed >= 8 && e.secondaryAnim == e.walkanim && e.runanim != -1) {
            e.secondaryAnim = e.runanim
        }

        if (x < dstX) {
            e.x += moveSpeed
            if (e.x > dstX) {
                e.x = dstX
            }
        } else if (x > dstX) {
            e.x -= moveSpeed
            if (e.x < dstX) {
                e.x = dstX
            }
        }
        if (z < dstZ) {
            e.z += moveSpeed
            if (e.z > dstZ) {
                e.z = dstZ
            }
        } else if (z > dstZ) {
            e.z -= moveSpeed
            if (e.z < dstZ) {
                e.z = dstZ
            }
        }

        if (e.x == dstX && e.z == dstZ) {
            e.routeLength--
            if (e.preanimRouteLength > 0) {
                e.preanimRouteLength--
            }
        }
    }

    private fun entityFace(e: ClientEntity) {
        if (e.turnspeed == 0) {
            return
        }

        if (e.faceEntity != -1 && e.faceEntity < 32768) {
            val npc = npc[e.faceEntity]
            if (npc != null) {
                val dstX = e.x - npc.x
                val dstZ = e.z - npc.z

                if (dstX != 0 || dstZ != 0) {
                    e.dstYaw = (atan2(dstX.toDouble(), dstZ.toDouble()) * 325.949).toInt() and 0x7ff
                }
            }
        }

        if (e.faceEntity >= 32768) {
            var index = e.faceEntity - 32768
            if (index == selfSlot) {
                index = LOCAL_PLAYER_INDEX
            }

            val player = players[index]
            if (player != null) {
                val dstX = e.x - player.x
                val dstZ = e.z - player.z

                if (dstX != 0 || dstZ != 0) {
                    e.dstYaw = (atan2(dstX.toDouble(), dstZ.toDouble()) * 325.949).toInt() and 0x7ff
                }
            }
        }

        if ((e.faceSquareX != 0 || e.faceSquareZ != 0) && (e.routeLength == 0 || e.animDelayMove > 0)) {
            val dstX = e.x - (e.faceSquareX - baseX - baseX) * 64
            val dstZ = e.z - (e.faceSquareZ - baseZ - baseZ) * 64

            if (dstX != 0 || dstZ != 0) {
                e.dstYaw = (atan2(dstX.toDouble(), dstZ.toDouble()) * 325.949).toInt() and 0x7ff
            }

            e.faceSquareX = 0
            e.faceSquareZ = 0
        }

        val remainingYaw = (e.dstYaw - e.yaw) and 0x7ff
        if (remainingYaw != 0) {
            if (remainingYaw < e.turnspeed || remainingYaw > 2048 - e.turnspeed) {
                e.yaw = e.dstYaw
            } else if (remainingYaw > 1024) {
                e.yaw -= e.turnspeed
            } else {
                e.yaw += e.turnspeed
            }

            e.yaw = e.yaw and 0x7ff

            if (e.secondaryAnim == e.readyanim && e.yaw != e.dstYaw) {
                e.secondaryAnim = if (e.turnanim != -1) e.turnanim else e.walkanim
            }
        }
    }

    private fun entityAnim(e: ClientEntity) {
        e.needsForwardDrawPadding = false

        var seq: SeqType
        if (e.secondaryAnim != -1) {
            seq = SeqType.list[e.secondaryAnim]
            e.secondaryAnimCycle++

            if (e.secondaryAnimFrame < seq.numFrames && e.secondaryAnimCycle > seq.getDelay(e.secondaryAnimFrame)) {
                e.secondaryAnimCycle = 0
                e.secondaryAnimFrame++
            }

            if (e.secondaryAnimFrame >= seq.numFrames) {
                e.secondaryAnimCycle = 0
                e.secondaryAnimFrame = 0
            }
        }

        if (e.spotanimId != -1 && loopCycle >= e.spotanimLastCycle) {
            if (e.spotanimFrame < 0) {
                e.spotanimFrame = 0
            }

            seq = SpotType.list[e.spotanimId].seq ?: return
            e.spotanimCycle++

            while (e.spotanimFrame < seq.numFrames && e.spotanimCycle > seq.getDelay(e.spotanimFrame)) {
                e.spotanimCycle -= seq.getDelay(e.spotanimFrame)
                e.spotanimFrame++
            }

            if (e.spotanimFrame >= seq.numFrames) {
                e.spotanimId = -1
            }
        }

        if (e.primaryAnim != -1 && e.primaryAnimDelay <= 1) {
            seq = SeqType.list[e.primaryAnim]
            if (seq.preanimMove == SeqType.Companion.PreanimMove.DELAYANIM &&
                e.preanimRouteLength > 0 &&
                e.exactMoveEnd <= loopCycle &&
                e.exactMoveStart < loopCycle
            ) {
                e.primaryAnimDelay = 1
                return
            }
        }

        if (e.primaryAnim != -1 && e.primaryAnimDelay == 0) {
            seq = SeqType.list[e.primaryAnim]
            e.primaryAnimCycle++

            while (e.primaryAnimFrame < seq.numFrames && e.primaryAnimCycle > seq.getDelay(e.primaryAnimFrame)) {
                e.primaryAnimCycle -= seq.getDelay(e.primaryAnimFrame)
                e.primaryAnimFrame++
            }

            if (e.primaryAnimFrame >= seq.numFrames) {
                e.primaryAnimFrame -= seq.loops
                e.primaryAnimLoop++

                if (e.primaryAnimLoop >= seq.maxloops) {
                    e.primaryAnim = -1
                }

                if (e.primaryAnimFrame < 0 || e.primaryAnimFrame >= seq.numFrames) {
                    e.primaryAnim = -1
                }
            }

            e.needsForwardDrawPadding = seq.reachforward
        }

        if (e.primaryAnimDelay > 0) {
            e.primaryAnimDelay--
        }
    }

    // -------------------------------------------------------------------- draw

    /** TS `Client.getAvH`: bilinear ground height under an exact position. */
    fun getAvH(sceneX: Int, sceneZ: Int, level: Int): Int {
        val tileX = sceneX shr 7
        val tileZ = sceneZ shr 7

        if (tileX < 0 || tileZ < 0 || tileX > 103 || tileZ > 103) {
            return 0
        }

        var realLevel = level
        if (level < 3 && (mapl[1][tileX][tileZ].toInt().and(0xff) and MapFlag.LinkBelow) != 0) {
            realLevel = level + 1
        }

        val tileLocalX = sceneX and 0x7f
        val tileLocalZ = sceneZ and 0x7f
        val y00 = (groundh[realLevel][tileX][tileZ] * (128 - tileLocalX) + groundh[realLevel][tileX + 1][tileZ] * tileLocalX) shr 7
        val y11 = (groundh[realLevel][tileX][tileZ + 1] * (128 - tileLocalX) + groundh[realLevel][tileX + 1][tileZ + 1] * tileLocalX) shr 7
        return (y00 * (128 - tileLocalZ) + y11 * tileLocalZ) shr 7
    }

    private val tileLastOccupiedCycle = Array(BuildArea.SIZE) { IntArray(BuildArea.SIZE) }

    // ------------------------------------------------------------- ground objects

    /** TS `Client.groundObj`: item stacks per tile (`ClientObj` lists). */
    val groundObj = Array(4) { Array(BuildArea.SIZE) { arrayOfNulls<ObjStack>(BuildArea.SIZE) } }

    /** TS `Client.zoneUpdateX/Z`: origin of the zone being updated. */
    var zoneUpdateX: Int = 0
    var zoneUpdateZ: Int = 0

    /**
     * TS `Client.showObject`: pick the three highest-cost item stacks for the
     * tile and hand them to `World.setObj` (deletes when the stack is empty).
     */
    fun showObject(x: Int, z: Int) {
        val objs = groundObj[minusedlevel][x][z]
        if (objs == null) {
            world.delObj(minusedlevel, x, z)
            return
        }

        var topCost = -99999999
        var topObj: ClientObj? = null
        for (obj in objs.items) {
            val type = ObjType.list(obj.id)
            var cost = type.cost
            if (type.stackable) {
                cost *= obj.count + 1
            }
            if (cost > topCost) {
                topCost = cost
                topObj = obj
            }
        }

        val top = topObj ?: return
        objs.pushFront(top)

        var bottomObj: ClientObj? = null
        var middleObj: ClientObj? = null
        for (o in objs.items) {
            if (o.id != top.id && bottomObj == null) {
                bottomObj = o
            }
            val bottom = bottomObj
            if (o.id != top.id && bottom != null && o.id != bottom.id && middleObj == null) {
                middleObj = o
            }
        }

        val typecode = x + (z shl 7) + 0x60000000
        world.setObj(
            x, z, getAvH(x * 128 + 64, z * 128 + 64, minusedlevel), minusedlevel,
            typecode, top, middleObj, bottomObj,
        )
    }

    /** TS `Client.zonePacket` (377 zone messages, engine field order). */
    fun zonePacket(dat: Packet, opcode: Int) {
        when (opcode) {
            ServerZoneProt.OBJ_ADD -> {
                // 377: p2(type), p1_alt2(pos), p2_alt2(count)
                val type: Int
                val pos: Int
                val count: Int
                if (legacy) {
                    // 289: p1(pos), p2(type), p2(count)
                    pos = dat.g1()
                    type = dat.g2()
                    count = dat.g2()
                } else {
                    type = dat.g2()
                    pos = dat.g1_alt2()
                    count = dat.g2_alt2()
                }
                val x = zoneUpdateX + ((pos shr 4) and 0x7)
                val z = zoneUpdateZ + (pos and 0x7)
                if (x >= 0 && z >= 0 && x < BuildArea.SIZE && z < BuildArea.SIZE) {
                    val stack = groundObj[minusedlevel][x][z]
                        ?: ObjStack().also { groundObj[minusedlevel][x][z] = it }
                    stack.push(ClientObj(type, count))
                    showObject(x, z)
                }
            }

            ServerZoneProt.OBJ_DEL -> {
                // 377: p2_alt2(type), p1_alt1(pos)
                val type: Int
                val pos: Int
                if (legacy) {
                    // 289: p1(pos), p2(type)
                    pos = dat.g1()
                    type = dat.g2()
                } else {
                    type = dat.g2_alt2()
                    pos = dat.g1_alt1()
                }
                val x = zoneUpdateX + ((pos shr 4) and 0x7)
                val z = zoneUpdateZ + (pos and 0x7)
                if (x >= 0 && z >= 0 && x < BuildArea.SIZE && z < BuildArea.SIZE) {
                    val objs = groundObj[minusedlevel][x][z]
                    if (objs != null) {
                        for (i in objs.items.indices) {
                            if (objs.items[i].id == (type and 0x7fff)) {
                                objs.items.removeAt(i)
                                break
                            }
                        }
                        if (objs.items.isEmpty()) {
                            groundObj[minusedlevel][x][z] = null
                        }
                        showObject(x, z)
                    }
                }
            }

            ServerZoneProt.OBJ_COUNT -> {
                val pos = dat.g1()
                val x = zoneUpdateX + ((pos shr 4) and 0x7)
                val z = zoneUpdateZ + (pos and 0x7)
                val type = dat.g2()
                val ocount = dat.g2()
                val count = dat.g2()
                if (x >= 0 && z >= 0 && x < BuildArea.SIZE && z < BuildArea.SIZE) {
                    val objs = groundObj[minusedlevel][x][z]
                    if (objs != null) {
                        for (obj in objs.items) {
                            if (obj.id == (type and 0x7fff) && obj.count == ocount) {
                                obj.count = count
                                break
                            }
                        }
                        showObject(x, z)
                    }
                }
            }

            ServerZoneProt.OBJ_REVEAL -> {
                // 377: p1_alt1(pos), p2_alt3(count), p2_alt2(id), p2_alt2(pid)
                val pos: Int
                val count: Int
                val id: Int
                val pid: Int
                if (legacy) {
                    // 289: p1(pos), p2(id), p2(count), p2(pid)
                    pos = dat.g1()
                    id = dat.g2()
                    count = dat.g2()
                    pid = dat.g2()
                } else {
                    pos = dat.g1_alt1()
                    count = dat.g2_alt3()
                    id = dat.g2_alt2()
                    pid = dat.g2_alt2()
                }
                val x = zoneUpdateX + ((pos shr 4) and 0x7)
                val z = zoneUpdateZ + (pos and 0x7)
                // TS: `pid !== this.selfSlot` — a player's own drop lands via
                // OBJ_ADD, so the reveal is skipped for the local player.
                if (x >= 0 && z >= 0 && x < BuildArea.SIZE && z < BuildArea.SIZE && pid != selfSlot) {
                    val stack = groundObj[minusedlevel][x][z]
                        ?: ObjStack().also { groundObj[minusedlevel][x][z] = it }
                    stack.push(ClientObj(id, count))
                    showObject(x, z)
                }
            }

            ServerZoneProt.LOC_ADD_CHANGE -> {
                // 377: p1_alt2(info), p2_alt3(id), p1_alt1(pos)
                val info: Int
                val id: Int
                val pos: Int
                if (legacy) {
                    // 289: p1(pos), p1(info), p2(id)
                    pos = dat.g1()
                    info = dat.g1()
                    id = dat.g2()
                } else {
                    info = dat.g1_alt2()
                    id = dat.g2_alt3()
                    pos = dat.g1_alt1()
                }
                val x = zoneUpdateX + ((pos shr 4) and 0x7)
                val z = zoneUpdateZ + (pos and 0x7)

                val shape = info shr 2
                val rotate = info and 0x3
                val layer = LOC_SHAPE_TO_LAYER[shape]

                if (x >= 0 && z >= 0 && x < BuildArea.SIZE && z < BuildArea.SIZE) {
                    locChangeCreate(minusedlevel, x, z, layer, id, shape, rotate, 0, -1)
                }
            }

            ServerZoneProt.LOC_DEL -> {
                // 377: p1_alt3(pos), p1_alt3(info); 289: p1, p1
                val pos = if (legacy) dat.g1() else dat.g1_alt3()
                val info = if (legacy) dat.g1() else dat.g1_alt3()
                val x = zoneUpdateX + ((pos shr 4) and 0x7)
                val z = zoneUpdateZ + (pos and 0x7)

                val shape = info shr 2
                val rotate = info and 0x3
                val layer = LOC_SHAPE_TO_LAYER[shape]

                if (x >= 0 && z >= 0 && x < BuildArea.SIZE && z < BuildArea.SIZE) {
                    locChangeCreate(minusedlevel, x, z, layer, -1, shape, rotate, 0, -1)
                }
            }

            ServerZoneProt.LOC_ANIM -> {
                // 377: p2(seq), p1_alt1(info), p1(pos)
                val seq: Int
                val info: Int
                val pos: Int
                if (legacy) {
                    // 289: p1(pos), p1(info), p2(seq)
                    pos = dat.g1()
                    info = dat.g1()
                    seq = dat.g2()
                } else {
                    seq = dat.g2()
                    info = dat.g1_alt1()
                    pos = dat.g1()
                }
                val x = zoneUpdateX + ((pos shr 4) and 0x7)
                val z = zoneUpdateZ + (pos and 0x7)

                var shape = info shr 2
                val rotate = info and 0x3
                val layer = LOC_SHAPE_TO_LAYER[shape]

                if (x >= 0 && z >= 0 && x < BuildArea.SIZE - 1 && z < BuildArea.SIZE - 1) {
                    val heightSW = groundh[minusedlevel][x][z]
                    val heightSE = groundh[minusedlevel][x + 1][z]
                    val heightNE = groundh[minusedlevel][x + 1][z + 1]
                    val heightNW = groundh[minusedlevel][x][z + 1]

                    if (layer == 0) {
                        val wall = world.getWall(minusedlevel, x, z)
                        if (wall != null) {
                            val locId = (wall.typecode shr 14) and 0x7fff
                            if (shape == 2) {
                                wall.model1 = ClientLocAnim(locId, 2, rotate + 4, heightSW, heightSE, heightNE, heightNW, seq, false)
                                wall.model2 = ClientLocAnim(locId, 2, (rotate + 1) and 0x3, heightSW, heightSE, heightNE, heightNW, seq, false)
                            } else {
                                wall.model1 = ClientLocAnim(locId, shape, rotate, heightSW, heightSE, heightNE, heightNW, seq, false)
                            }
                        }
                    } else if (layer == 1) {
                        val decor = world.getDecor(minusedlevel, z, x)
                        if (decor != null) {
                            decor.model = ClientLocAnim((decor.typecode shr 14) and 0x7fff, 4, 0, heightSW, heightSE, heightNE, heightNW, seq, false)
                        }
                    } else if (layer == 2) {
                        val sprite = world.getScene(minusedlevel, x, z)
                        if (shape == 11) {
                            shape = 10
                        }
                        if (sprite != null) {
                            sprite.model = ClientLocAnim((sprite.typecode shr 14) and 0x7fff, shape, rotate, heightSW, heightSE, heightNE, heightNW, seq, false)
                        }
                    } else if (layer == 3) {
                        val decor = world.getGd(minusedlevel, x, z)
                        if (decor != null) {
                            decor.model = ClientLocAnim((decor.typecode shr 14) and 0x7fff, 22, rotate, heightSW, heightSE, heightNE, heightNW, seq, false)
                        }
                    }
                }
            }

            ServerZoneProt.SOUND_AREA -> {
                // TS 7808-7828: p1(pos), p2(id), p1(info); play when the local
                // player is inside the tile radius (tile coords routeX[0]).
                val pos = dat.g1()
                val x = zoneUpdateX + ((pos shr 4) and 0x7)
                val z = zoneUpdateZ + (pos and 0x7)
                val id = dat.g2()
                val info = dat.g1()
                val radius = (info shr 4) and 0xf
                val loops = info and 0x7
                val lp = localPlayer
                if (lp.routeX[0] >= x - radius && lp.routeX[0] <= x + radius &&
                    lp.routeZ[0] >= z - radius && lp.routeZ[0] <= z + radius
                ) {
                    rs.lostcity.client377.game.sound.AudioEngine.onAreaSound(id, loops)
                }
            }

            else -> {
                // map anim/projectiles/sounds land with their own slices; the
                // stream still advances by the generated payload size.
                val size = ServerZoneProt.SIZES[opcode]
                if (size > 0) {
                    dat.pos += size
                }
            }
        }
    }

    // ---------------------------------------------------------------- loc changes

    /** TS `Client.collision`: filled by [rs.lostcity.client377.game.client.GameLoop] on build. */
    var collision: Array<CollisionMap?>? = null

    /** TS `Client.locChanges`: queued loc add/change/delete list. */
    val locChanges = LinkList<LocChange>()

    /** TS `Client.locChangeCreate`. */
    fun locChangeCreate(level: Int, x: Int, z: Int, layer: Int, type: Int, shape: Int, angle: Int, startTime: Int, endTime: Int) {
        var loc: LocChange? = null
        var next = locChanges.head()
        while (next != null) {
            if (next.level == level && next.x == x && next.z == z && next.layer == layer) {
                loc = next
                break
            }
            next = locChanges.next()
        }

        if (loc == null) {
            loc = LocChange()
            loc.level = level
            loc.layer = layer
            loc.x = x
            loc.z = z
            locChangeSetOld(loc)
            locChanges.push(loc)
        }

        loc.newType = type
        loc.newShape = shape
        loc.newAngle = angle
        loc.startTime = startTime
        loc.endTime = endTime
    }

    /** TS `Client.locChangePostBuildCorrect`. */
    fun locChangePostBuildCorrect() {
        var loc = locChanges.head()
        while (loc != null) {
            if (loc.endTime == -1) {
                loc.startTime = 0
                locChangeSetOld(loc)
            } else {
                loc.unlink()
            }
            loc = locChanges.next()
        }
    }

    /** TS `Client.locChangeSetOld`. */
    private fun locChangeSetOld(loc: LocChange) {
        var typecode = 0
        var otherId = -1
        var otherShape = 0
        var otherAngle = 0

        if (loc.layer == LocLayer.WALL) {
            typecode = world.wallType(loc.level, loc.x, loc.z)
        } else if (loc.layer == LocLayer.WALL_DECOR) {
            typecode = world.decorType(loc.level, loc.z, loc.x)
        } else if (loc.layer == LocLayer.GROUND) {
            typecode = world.sceneType(loc.level, loc.x, loc.z)
        } else if (loc.layer == LocLayer.GROUND_DECOR) {
            typecode = world.gdType(loc.level, loc.x, loc.z)
        }

        if (typecode != 0) {
            val otherInfo = world.typeCode2(loc.level, loc.x, loc.z, typecode)
            otherId = (typecode shr 14) and 0x7fff
            otherShape = otherInfo and 0x1f
            otherAngle = otherInfo shr 6
        }

        loc.oldType = otherId
        loc.oldShape = otherShape
        loc.oldAngle = otherAngle
    }

    /** TS `Client.locChangeDoQueue` (called from [cycle], scene always built here). */
    private fun locChangeDoQueue() {
        var loc = locChanges.head()
        while (loc != null) {
            if (loc.endTime > 0) {
                loc.endTime--
            }

            if (loc.endTime != 0) {
                if (loc.startTime > 0) {
                    loc.startTime--
                }

                if (loc.startTime == 0 && loc.x >= 1 && loc.z >= 1 && loc.x <= 102 && loc.z <= 102 &&
                    (loc.newType < 0 || ClientBuild.changeLocAvailable(loc.newType, loc.newShape))
                ) {
                    locChangeUnchecked(loc.level, loc.layer, loc.x, loc.z, loc.newType, loc.newShape, loc.newAngle)
                    loc.startTime = -1

                    if (loc.oldType == loc.newType && loc.oldType == -1) {
                        loc.unlink()
                    } else if (loc.oldType == loc.newType && loc.oldAngle == loc.newAngle && loc.oldShape == loc.newShape) {
                        loc.unlink()
                    }
                }
            } else if (loc.oldType < 0 || ClientBuild.changeLocAvailable(loc.oldType, loc.oldShape)) {
                locChangeUnchecked(loc.level, loc.layer, loc.x, loc.z, loc.oldType, loc.oldShape, loc.oldAngle)
                loc.unlink()
            }
            loc = locChanges.next()
        }
    }

    /** TS `Client.locChangeUnchecked`: delete the current loc, then place the new one. */
    private fun locChangeUnchecked(level: Int, layer: Int, x: Int, z: Int, id: Int, shape: Int, angle: Int) {
        if (x < 1 || z < 1 || x > 102 || z > 102) {
            return
        }

        if (ClientBuild.lowMem && level != minusedlevel) {
            return
        }

        var typecode = 0
        if (layer == LocLayer.WALL) {
            typecode = world.wallType(level, x, z)
        } else if (layer == LocLayer.WALL_DECOR) {
            typecode = world.decorType(level, z, x)
        } else if (layer == LocLayer.GROUND) {
            typecode = world.sceneType(level, x, z)
        } else if (layer == LocLayer.GROUND_DECOR) {
            typecode = world.gdType(level, x, z)
        }

        if (typecode != 0) {
            val otherInfo = world.typeCode2(level, x, z, typecode)
            val otherId = (typecode shr 14) and 0x7fff
            val otherShape = otherInfo and 0x1f
            val otherAngle = otherInfo shr 6

            if (layer == LocLayer.WALL) {
                world.delWall(level, x, z)

                val type = LocType.list(otherId)
                if (type.blockwalk) {
                    collision?.get(level)?.delWall(x, z, otherShape, otherAngle, type.blockrange)
                }
            } else if (layer == LocLayer.WALL_DECOR) {
                world.delDecor(level, x, z)
            } else if (layer == LocLayer.GROUND) {
                world.delLoc(level, x, z)

                val type = LocType.list(otherId)
                if (x + type.width > BuildArea.SIZE - 1 || z + type.width > BuildArea.SIZE - 1 ||
                    x + type.length > BuildArea.SIZE - 1 || z + type.length > BuildArea.SIZE - 1
                ) {
                    return
                }

                if (type.blockwalk) {
                    collision?.get(level)?.delLoc(x, z, type.width, type.length, otherAngle, type.blockrange)
                }
            } else if (layer == LocLayer.GROUND_DECOR) {
                world.delGroundDecor(level, x, z)

                val type = LocType.list(otherId)
                if (type.blockwalk && type.active) {
                    collision?.get(level)?.unblockGround(x, z)
                }
            }
        }

        if (id >= 0) {
            var tileLevel = level
            if (level < 3 && mapl[1][x][z].toInt().and(0xff) and MapFlag.LinkBelow != 0) {
                tileLevel = level + 1
            }

            ClientBuild.changeLocUnchecked(
                level, x, z, id, shape, angle, tileLevel, groundh, world,
                collision?.get(level),
            )
        }
    }

    /** TS `Client` UPDATE_ZONE_PARTIAL_ENCLOSED loop guard. */
    fun zoneUpdate(zoneX: Int, zoneZ: Int, dat: Packet, end: Int) {
        zoneUpdateX = zoneX
        zoneUpdateZ = zoneZ
        var guard = 0
        while (dat.pos < end && guard++ < 8192) {
            zonePacket(dat, dat.g1())
        }
    }

    /** TS `Client` UPDATE_ZONE_FULL_FOLLOWS: wipe the zone's item stacks. */
    fun zoneFullFollows(zoneX: Int, zoneZ: Int) {
        zoneUpdateX = zoneX
        zoneUpdateZ = zoneZ
        for (x in zoneX until zoneX + 8) {
            for (z in zoneZ until zoneZ + 8) {
                if (x in 0 until BuildArea.SIZE && z in 0 until BuildArea.SIZE && groundObj[minusedlevel][x][z] != null) {
                    groundObj[minusedlevel][x][z] = null
                    showObject(x, z)
                }
            }
        }
    }

    /**
     * A tile's item stacks (TS `LinkList` over `ClientObj`; TS relies on JS
     * ad-hoc link fields, so the port keeps explicit list order instead).
     * Index 0 = list head (TS `head()`), last = tail (TS `tail()`).
     */
    class ObjStack {
        val items = ArrayList<ClientObj>()

        fun push(obj: ClientObj) {
            items.remove(obj)
            items.add(obj)
        }

        fun pushFront(obj: ClientObj) {
            items.remove(obj)
            items.add(0, obj)
        }
    }

    private var sceneCycle = 0

    /**
     * One scene-injection frame: place every visible entity model into [world].
     * Call immediately before `World.renderAll`; call [removeEntitySprites]
     * afterwards is NOT required — [world] `removeSprites()` is invoked here first.
     */
    fun drawEntities() {
        sceneCycle++
        world.removeSprites()
        // TS order (Client 4300-4303): self + always-on-top before the field
        addPlayers(true)
        addNpcs(true)
        addPlayers(false)
        addNpcs(false)
    }

    /** TS `addNpcs(alwaysontop=false)` — the drawn NPC pass. */
    private fun addNpcs(alwaysontop: Boolean) {
        for (i in 0 until npcCount) {
            val npc = npc[npcIds[i]]
            val typecode = ((npcIds[i] shl 14) + 0x20000000)

            if (npc == null || !npc.isReady() || npc.type!!.alwaysontop != alwaysontop) {
                continue
            }

            val x = npc.x shr 7
            val z = npc.z shr 7

            if (x < 0 || x >= BuildArea.SIZE || z < 0 || z >= BuildArea.SIZE) {
                continue
            }

            if (npc.size == 1 && (npc.x and 0x7f) == 64 && (npc.z and 0x7f) == 64) {
                if (tileLastOccupiedCycle[x][z] == sceneCycle) {
                    continue
                }

                tileLastOccupiedCycle[x][z] = sceneCycle
            }

            world.addDynamic(
                minusedlevel, npc.x, getAvH(npc.x, npc.z, minusedlevel), npc.z,
                npc, typecode, npc.yaw, (npc.size - 1) * 64 + 60, npc.needsForwardDrawPadding,
            )
        }
    }

    /** TS `addPlayers(alwaysontop=false)` — other players (the local player pass is `self`). */
    private fun addPlayers(self: Boolean) {
        var count = playerCount
        if (self) {
            count = 1
        }

        for (i in 0 until count) {
            var player: ClientPlayer?
            var id: Int
            if (self) {
                player = localPlayer
                id = LOCAL_PLAYER_INDEX shl 14
            } else {
                player = players[playerIds[i]]
                id = playerIds[i] shl 14
            }

            if (player == null || !player.isReady()) {
                continue
            }

            player.lowMemory = false
            if (playerCount > 50 || playerCount > 200) {
                // TS lowMem gate only applies with Client.lowMem; lowMemory stays false here
            }

            val stx = player.x shr 7
            val stz = player.z shr 7

            if (stx < 0 || stx >= BuildArea.SIZE || stz < 0 || stz >= BuildArea.SIZE) {
                continue
            }

            if (player.locModel == null) {
                if ((player.x and 0x7f) == 64 && (player.z and 0x7f) == 64) {
                    if (tileLastOccupiedCycle[stx][stz] == sceneCycle) {
                        continue
                    }

                    tileLastOccupiedCycle[stx][stz] = sceneCycle
                }

                player.y = getAvH(player.x, player.z, minusedlevel)
                world.addDynamic(minusedlevel, player.x, player.y, player.z, player, id, player.yaw, 60, player.needsForwardDrawPadding)
            } else {
                player.lowMemory = false
                player.y = getAvH(player.x, player.z, minusedlevel)
                world.addDynamic2(
                    minusedlevel, player.x, player.y, player.z,
                    player.minTileX, player.minTileZ, player.maxTileX, player.maxTileZ,
                    player, id, player.yaw,
                )
            }
        }
    }

    companion object {
        /** TS `Client.LOCAL_PLAYER_INDEX`. */
        /** TS `LOCAL_PLAYER_INDEX` (players slot 2047 — the value `<< 14`
         *  must stay inside the player typecode field, so it cannot move). */
        const val LOCAL_PLAYER_INDEX = 2047
    }
}
