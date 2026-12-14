package rs.lostcity.client377.game.net

import android.util.Log
import rs.lostcity.client377.game.constants.ServerProt
import rs.lostcity.client377.game.constants.ServerZoneProt
import rs.lostcity.client377.game.io.Packet

/**
 * Game-stream state machine on top of a logged-in [LoginSession]
 * (`Client.ts` tcpIn handlers, v0.13 slice): decodes the packets the shell
 * can already present — rebuild position, stats, run energy/weight, reboot
 * timer and game messages — and counts everything else for diagnostics.
 * Zone/map loading, entity updates and interface packets land with later
 * phase-3 increments.
 *
 * [login] may be null for offline handler tests; the pump then stops.
 */
class GameSession(val login: LoginSession?) {

    val snapshot = GameSnapshot()

    /** Negotiated 289 fork protocol (opcode tables already remapped). */
    val legacy: Boolean get() = login?.legacy == true

    /**
     * When set (live world loop), entity streams are decoded into it on the
     * pump thread; handlers run under `entities.lock` with the draw path.
     */
    var entities: rs.lostcity.client377.game.dash3d.EntityUpdates? = null

    @Volatile var connected: Boolean = true

    /** Why the stream died (set with [connected]=false; see pump). */
    @Volatile var disconnectReason: String? = null
        private set

    @Volatile var lastInAt = 0L // LC377DBG

    /**
     * Set while the world rebuilds a new centre zone. TS builds the map
     * synchronously — no packet can land mid-rebuild. Our loadWorld suspends
     * on HTTP, and the 50 Hz cycle pump would keep decoding during it: the
     * server's post-rebuild PLAYER_INFO re-anchors the local player to the
     * OLD base, then baseX/Z shifts under it and the sprite slides/teleports
     * ~8 tiles per crossing (user report, both prod servers). While set, the
     * pump leaves bytes buffered on the socket (v0.31.37).
     */
    @Volatile var rebuildPause: Boolean = false

    /**
     * TS `Client.awaitingPlayerInfo` (v0.32.0 scene streaming): set the
     * moment a zone-changing `REBUILD_NORMAL` decodes (TS 7273, inline
     * after the entity shift) and cleared by the first `PLAYER_INFO`
     * decode (TS 6736). The scene build must not run before that packet,
     * or the post-rebuild player anchor lands on a stale world — TS's
     * `checkScene` gate refuses while this is true.
     */
    @Volatile var awaitingPlayerInfo: Boolean = false

    /** Interface engine state (set once the world loop decodes the interfaces). */
    var ifaces: rs.lostcity.client377.game.client.InterfaceState? = null

    /** Reads + handles one server message; false once the stream is dead. */
    fun pump(): Boolean {
        val login = login ?: return false
        if (!connected) {
            return false
        }
        val msg = try {
            login.nextMessage()
        } catch (e: Exception) {
            // silent death here was the classic "frozen idle, live canvas"
            // (v0.31.5): a mid-message read timeout set connected=false with
            // no trace. Keep the flag, but keep the reason for the shell.
            connected = false
            disconnectReason = e.message ?: e.javaClass.simpleName
            return false
        }
        val ents = entities
        if (ents != null) {
            synchronized(ents) { handle(msg.first, msg.second) }
        } else {
            handle(msg.first, msg.second)
        }
        return true
    }

    /** Pump one message only if bytes are already buffered (30 Hz loop use). */
    fun pumpNowait(): Boolean {
        val login = login ?: return false
        if (rebuildPause || !connected || login.stream.available == 0) return false
        return pump()
    }

    /**
     * Packets that arrived before `entities` existed (initial spawn + zone
     * streams during the world build). The world build takes seconds and the
     * server sends the local-player teleport + full zone state exactly once,
     * so buffering and replaying them is the only way the fresh
     * `EntityUpdates` learns where the player is and what is on the ground.
     */
    private val pending = ArrayList<Pair<Int, ByteArray>>()
    private var pendingBytes = 0

    fun handle(opcode: Int, pkt: Packet) {
        if (opcode < 0) return // fork packet we do not speak (legacy framing)
        // LC377DBG: gap-inbound probe — flags any >3 s silence mid-world.
        val now = System.currentTimeMillis()
        if (lastInAt > 0 && now - lastInAt > 3_000) {
            android.util.Log.i("LC377DBG", "inbound gap ${now - lastInAt}ms op=$opcode")
        }
        lastInAt = now
        // Stash pre-entities packets, and keep stashing interface packets
        // until the interface layer exists (the media/title jag fetch in
        // loadInterfaceLayer takes seconds while the read loop keeps running).
        val stashIf = opcode in IF_PACKETS && ifaces == null
        if (isSpawnRelevant(opcode) && (entities == null || stashIf)) {
            stash(opcode, pkt.data.copyOfRange(pkt.pos, pkt.pos + pkt.remaining()))
        }
        snapshot.messageCount++
        snapshot.count(ServerProt.nameOf(opcode))
        if (opcode in IF_PACKETS) {
            // Interface engine (docs/android-ui-plan.md S3): IF_*/UPDATE_INV_*/
            // VARP_*/P_COUNTDIALOG; the stream handler runs under `entities`.
            ifaces?.handle(opcode, pkt)
        }

        when (opcode) {
            ServerProt.REBUILD_NORMAL -> {
                val p0 = pkt.pos
                // 377: p2(zoneZ) then p2_alt3(zoneX) (289 order was X,Z)
                val prevCentre: Pair<Int, Int>? = entities?.let { it.centreX to it.centreZ }
                if (legacy) {
                    snapshot.zoneX = pkt.g2()
                    snapshot.zoneZ = pkt.g2()
                } else {
                    snapshot.zoneZ = pkt.g2()
                    snapshot.zoneX = pkt.g2_alt3()
                }
                if (prevCentre != null &&
                    (snapshot.zoneX != prevCentre.first || snapshot.zoneZ != prevCentre.second)
                ) {
                    // TS mapBuild runs inline: the base swaps before any
                    // later packet decodes. Without this the engine's
                    // post-rebuild PLAYER_INFO (absolute to the NEW centre,
                    // same batch) landed on the old base and the view ended
                    // up thousands of tiles off the built map — black world
                    // after ladders/level teleports (v0.31.38). With the
                    // v0.32.0 scene streaming the pump is NEVER paused here:
                    // REBUILD rebases in place and PLAYER_INFO keeps
                    // anchoring to the new base while the new squares fetch
                    // in the background (TS RebuildNormal does the same).
                    entities?.rebaseCentreTo(snapshot.zoneX, snapshot.zoneZ)
                    // TS 7273: the checkScene gate refuses to build until
                    // the post-rebuild PLAYER_INFO anchors the local player.
                    awaitingPlayerInfo = true
                }
                // v0.31.38 forensics: server-side position warp observed on
                // :8888 (zone 388,1190 with the player at z 3125) — log the
                // raw payload so a parse bug and a real packet are told apart.
                android.util.Log.i(
                    "LC377WIRE",
                    "in REBUILD zone=${snapshot.zoneX},${snapshot.zoneZ} " +
                        "hex=" + pkt.data.copyOfRange(p0, p0 + 4).joinToString("") { "%02x".format(it) },
                )
                snapshot.sceneState = 1
            }

            ServerProt.UPDATE_PID -> {
                // 377 UpdatePid: pbool(members), p2_alt1(slot) (TS 7059-7062).
                // The slot is how npc FACE_ENTITY values map back to the local
                // player — without it npcs never face who they attack.
                if (legacy) {
                    // TS 289 ptype 120: `selfSlot = in.g2(); membersAccount = in.g1()`.
                    // Dropping the slot left selfSlot = -1, so entityFace could
                    // never resolve an npc's FACE_ENTITY of 32768+slot to the
                    // local player — npcs fought (and faced) without turning to
                    // their player target (user report "the guard turned away",
                    // v0.31.37).
                    entities?.selfSlot = pkt.g2()
                    pkt.g1()
                } else {
                    pkt.g1() // membersAccount (unused so far)
                    entities?.selfSlot = pkt.g2_alt1()
                }
            }

            ServerProt.NPC_INFO -> entities?.getNpcPos(pkt, pkt.pos + pkt.remaining())

            ServerProt.PLAYER_INFO -> {
                entities?.getPlayerPos(pkt, pkt.pos + pkt.remaining())
                // TS 6736: the local player's anchor has landed — the scene
                // build gate (checkScene) may proceed.
                awaitingPlayerInfo = false
            }

            ServerProt.UPDATE_ZONE_PARTIAL_FOLLOWS -> {
                // 377: p1_alt2(zoneX), p1_alt1(zoneZ); 289: plain p1, p1
                val ents = entities
                if (ents != null) {
                    if (legacy) {
                        ents.zoneUpdateX = pkt.g1()
                        ents.zoneUpdateZ = pkt.g1()
                    } else {
                        ents.zoneUpdateX = pkt.g1_alt2()
                        ents.zoneUpdateZ = pkt.g1_alt1()
                    }
                }
            }

            ServerProt.UPDATE_ZONE_FULL_FOLLOWS -> {
                // 377: p1_alt3(zoneZ) first, then p1_alt2(zoneX); clears the
                // zone's ground items (TS Client 7445-7467). 289: X,Z plain.
                val ents = entities
                if (ents != null) {
                    if (legacy) {
                        val zoneX = pkt.g1()
                        val zoneZ = pkt.g1()
                        ents.zoneFullFollows(zoneX, zoneZ)
                    } else {
                        val zoneZ = pkt.g1_alt3()
                        val zoneX = pkt.g1_alt2()
                        ents.zoneFullFollows(zoneX, zoneZ)
                    }
                }
            }

            ServerProt.UPDATE_ZONE_PARTIAL_ENCLOSED -> {
                // 377: p1(zoneX), p1_alt1(zoneZ), then packed zone packets;
                // 289: p1, p1
                val ents = entities
                if (ents != null) {
                    val zoneX = pkt.g1()
                    val zoneZ = if (legacy) pkt.g1() else pkt.g1_alt1()
                    ents.zoneUpdate(zoneX, zoneZ, pkt, pkt.pos + pkt.remaining())
                }
            }

            // TS also routes bare OBJ_*/LOC_* straight to zonePacket (7484-7501)
            ServerZoneProt.OBJ_ADD, ServerZoneProt.OBJ_DEL, ServerZoneProt.OBJ_COUNT, ServerZoneProt.OBJ_REVEAL,
            ServerZoneProt.LOC_ADD_CHANGE, ServerZoneProt.LOC_DEL, ServerZoneProt.LOC_ANIM,
            ServerZoneProt.SOUND_AREA,
            -> entities?.zonePacket(pkt, opcode)

            // Audio (webclient289 Client.ts 7387-7434): synth effects queue
            // immediately; the MIDI packets keep the song state machine in
            // AudioEngine and fetch the .mid via on-demand archive 2.
            ServerProt.SYNTH_SOUND -> {
                val id = pkt.g2()
                val loops = pkt.g1()
                val delay = pkt.g2()
                rs.lostcity.client377.game.sound.AudioEngine.onSynthSound(id, loops, delay)
            }

            ServerProt.MIDI_SONG -> {
                // 289: p2(id)
                val song = if (legacy) pkt.g2() else pkt.g2_alt3()
                Log.i("LC377", "midi: MIDI_SONG $song")
                rs.lostcity.client377.game.sound.AudioEngine.onMidiSong(song)
            }

            ServerProt.MIDI_JINGLE -> {
                // 377: p2_alt1(id), p3_alt3(delay); 289: p2(id), p2(delay)
                val id = if (legacy) pkt.g2() else pkt.g2_alt1()
                val delay = if (legacy) pkt.g2() else pkt.g3_alt3()
                Log.i("LC377", "midi: MIDI_JINGLE $id delay=$delay")
                rs.lostcity.client377.game.sound.AudioEngine.onMidiJingle(id, delay)
            }

            // Interface packets were already routed above (early branch).

            ServerProt.HINT_ARROW -> entities?.let { e ->
                // TS 6951-6987: 1 = npc, 2..6 = tile (edge offsets), 10 = player
                e.hintType = pkt.g1()
                if (e.hintType == 1) {
                    e.hintNpc = pkt.g2()
                }
                if (e.hintType in 2..6) {
                    when (e.hintType) {
                        2 -> {
                            e.hintOffsetX = 64; e.hintOffsetZ = 64
                        }

                        3 -> {
                            e.hintOffsetX = 0; e.hintOffsetZ = 64
                        }

                        4 -> {
                            e.hintOffsetX = 128; e.hintOffsetZ = 64
                        }

                        5 -> {
                            e.hintOffsetX = 64; e.hintOffsetZ = 0
                        }

                        6 -> {
                            e.hintOffsetX = 64; e.hintOffsetZ = 128
                        }
                    }
                    e.hintType = 2
                    e.hintTileX = pkt.g2()
                    e.hintTileZ = pkt.g2()
                    e.hintHeight = pkt.g1()
                }
                if (e.hintType == 10) {
                    e.hintPlayer = pkt.g2()
                }
            }

            ServerProt.SET_PLAYER_OP -> {
                // 377 SetPlayerOp: p1_alt2(op), pjstr(value), p1(primary)
                // 289: p1(op), p1(primary), pjstr(value)
                val ents = entities
                val index: Int
                var op: String?
                val priority: Int
                if (legacy) {
                    index = pkt.g1()
                    priority = pkt.g1()
                    op = pkt.gjstr()
                } else {
                    index = pkt.g1_alt2()
                    op = pkt.gjstr()
                    priority = pkt.g1()
                }
                if (ents != null && index in 1..5) {
                    if (op != null && op.lowercase() == "null") {
                        op = null
                    }
                    synchronized(ents) {
                        ents.playerOps[index - 1] = op
                        ents.playerOpPriority[index - 1] = priority == 0
                    }
                }
            }

            ServerProt.UPDATE_STAT -> {
                // 377: p1_alt2(stat), p1(level), p4(xp); 289: p1(stat), p4(xp), p1(level)
                val stat: Int
                val effective: Int
                val xp: Int
                if (legacy) {
                    stat = pkt.g1()
                    xp = pkt.g4()
                    effective = pkt.g1()
                } else {
                    stat = pkt.g1_alt2()
                    effective = pkt.g1()
                    xp = pkt.g4()
                }
                if (stat in 0 until SKILL_COUNT) {
                    var base = 1
                    for (i in 0 until 98) {
                        if (xp >= LEVEL_EXPERIENCE[i]) {
                            base = i + 2
                        }
                    }
                    snapshot.statBase[stat] = base
                    snapshot.statEffective[stat] = effective
                    snapshot.statXp[stat] = xp
                    snapshot.statsReceived++
                }
            }

            ServerProt.UPDATE_RUNENERGY -> snapshot.runEnergy = pkt.g1()
            ServerProt.UPDATE_RUNWEIGHT -> snapshot.runWeight = pkt.g2()
            ServerProt.UPDATE_REBOOT_TIMER -> // 289: p2(ticks)
                snapshot.rebootTimer = (if (legacy) pkt.g2() else pkt.g2_alt1()) * 30

            // TS 6742/6821: game messages ride the chat console (type 0, plus
            // trade/duel/challenge request tags); privates unpack from WordPack.
            ServerProt.MESSAGE_GAME -> {
                val message = pkt.gjstr()
                val sender = message.substringBefore(':', "")
                when {
                    message.endsWith(":tradereq:") -> routeChat(4, "wishes to trade with you.", sender)
                    message.endsWith(":duelreq:") -> routeChat(8, "wishes to duel with you.", sender)
                    message.endsWith(":chalreq:") ->
                        routeChat(8, message.substring(message.indexOf(':') + 1, message.length - 9), sender)
                    else -> routeChat(0, message, "")
                }
                snapshot.pushMessage("game: $message")
            }
            ServerProt.MESSAGE_PRIVATE -> {
                val from = pkt.g8()
                pkt.g4() // messageId: the 100-entry dedupe window stays unported
                val staffModLevel = pkt.g1()
                val remaining = (pkt.data.size - pkt.pos).coerceAtLeast(0)
                val text = runCatching {
                    rs.lostcity.client377.game.wordfilter.WordPack.unpack(pkt, remaining)
                }.getOrDefault("")
                val name = runCatching {
                    rs.lostcity.client377.game.datastruct.JString.toScreenName(rs.lostcity.client377.game.datastruct.JString.toRawUsername(from))
                }.getOrDefault("unknown")
                val decorated = when (staffModLevel) {
                    1 -> "@cr1@$name"
                    2, 3 -> "@cr2@$name"
                    else -> name
                }
                val type = if (staffModLevel <= 1) 3 else 7
                routeChat(type, text, decorated)
                snapshot.pushMessage("pm: $text")
            }
        }
    }

    /** Chat console sink: live entities when attached, else snapshot log only. */
    private fun routeChat(type: Int, text: String, sender: String) {
        entities?.addChat(type, text, sender)
    }

    private fun isSpawnRelevant(opcode: Int): Boolean =
        opcode in IF_PACKETS ||
            opcode == ServerProt.UPDATE_PID ||
        opcode == ServerProt.PLAYER_INFO ||
            // v0.32.0: scene streaming pumps while entities are still null.
            // The server's FIRST NPC_INFO fills the visibility lists every
            // later packet references by index; dropping it (the pre-
            // streaming flow never decoded NPC_INFO pre-entities) desynced
            // them and the second packet threw "Too many npcs".
            opcode == ServerProt.NPC_INFO ||
            opcode == ServerProt.UPDATE_ZONE_PARTIAL_FOLLOWS ||
            opcode == ServerProt.UPDATE_ZONE_FULL_FOLLOWS ||
            opcode == ServerProt.UPDATE_ZONE_PARTIAL_ENCLOSED ||
            opcode == ServerProt.HINT_ARROW ||
            // bare zone packets (TS Client 7484-7501) follow the UPDATE_ZONE_*
            // header immediately after login — dropping them here loses the
            // scripted locs the tutorial adds (the house carpet, doors).
            opcode == ServerZoneProt.LOC_ADD_CHANGE ||
            opcode == ServerZoneProt.LOC_DEL ||
            opcode == ServerZoneProt.LOC_ANIM ||
            opcode == ServerZoneProt.OBJ_ADD ||
            opcode == ServerZoneProt.OBJ_DEL ||
            opcode == ServerZoneProt.OBJ_COUNT ||
            opcode == ServerZoneProt.OBJ_REVEAL ||
            opcode == ServerZoneProt.SOUND_AREA

    private fun stash(opcode: Int, bytes: ByteArray) {
        synchronized(pending) {
            if (pendingBytes > STASH_CAP_BYTES) return
            pending.add(opcode to bytes)
            pendingBytes += bytes.size
        }
    }

    /** Replay everything buffered while `entities` was null (call right after attaching). */
    fun drainStashed(ents: rs.lostcity.client377.game.dash3d.EntityUpdates): Int {
        val list = synchronized(pending) {
            val copy = ArrayList(pending)
            pending.clear()
            pendingBytes = 0
            copy
        }
        for ((op, bytes) in list) {
            synchronized(ents) { handle(op, Packet(bytes)) }
        }
        return list.size
    }

    fun close() {
        login?.close()
    }

    companion object {
        const val SKILL_COUNT = 21

        /** Opcodes routed to [ifaces] (377 ServerGameProt interface set). */
        private val IF_PACKETS = hashSetOf(
            ServerProt.IF_OPENCHAT, ServerProt.IF_OPENMAIN_SIDE, ServerProt.IF_CLOSE,
            ServerProt.IF_OPENMAIN, ServerProt.IF_OPENSIDE, ServerProt.IF_OPENOVERLAY,
            ServerProt.IF_OPENFULL, ServerProt.IF_SETTAB, ServerProt.IF_SETTAB_ACTIVE,
            ServerProt.IF_SETCOLOUR, ServerProt.IF_SETHIDE, ServerProt.IF_SETOBJECT,
            ServerProt.IF_SETMODEL, ServerProt.IF_SETANIM, ServerProt.IF_SETPLAYERHEAD,
            ServerProt.IF_SETTEXT, ServerProt.IF_SETNPCHEAD, ServerProt.IF_SETPOSITION,
            ServerProt.IF_SETSCROLLPOS, ServerProt.IF_SETANGLE,
            ServerProt.UPDATE_INV_STOP_TRANSMIT, ServerProt.UPDATE_INV_FULL,
            ServerProt.UPDATE_INV_PARTIAL,
            rs.lostcity.client377.game.constants.ServerProt.VARP_SMALL,
            rs.lostcity.client377.game.constants.ServerProt.VARP_LARGE,
            ServerProt.P_COUNTDIALOG, ServerProt.TUT_OPEN,
        )
        private const val STASH_CAP_BYTES = 512 * 1024

        /** Display names in server stat-index order (`rs2/377` skil list). */
        val SKILL_NAMES = arrayOf(
            "Attack", "Strength", "Defence", "Hitpoints", "Range", "Prayer",
            "Magic", "Cooking", "Woodcut", "Fletch", "Fish", "Firemaking",
            "Craft", "Smith", "Mining", "Herblore", "Agility", "Thieving",
            "Slayer", "Farming", "Runecraft",
        )

        /** TS `Client.levelExperience` static table (cumulative xp/4). */
        val LEVEL_EXPERIENCE: IntArray = IntArray(99).also { table ->
            var acc = 0
            for (i in 0 until 99) {
                val level = i + 1
                acc += (level + Math.pow(2.0, level / 7.0) * 300.0).toInt()
                table[i] = acc / 4
            }
        }
    }
}

/** Mutable game state written by the pump thread, read by the UI. */
class GameSnapshot {
    var zoneX: Int = 0
    var zoneZ: Int = 0
    var sceneState: Int = 0
    var runEnergy: Int = -1
    var runWeight: Int = -1
    var rebootTimer: Int = 0
    var statsReceived: Int = 0

    val statBase = IntArray(GameSession.SKILL_COUNT) { 1 }
    val statEffective = IntArray(GameSession.SKILL_COUNT)
    val statXp = IntArray(GameSession.SKILL_COUNT)

    var messageCount: Int = 0
    val messages = ArrayDeque<String>()
    val opcodeCounts = HashMap<String, Int>()

    fun pushMessage(text: String) {
        messages.addLast(text)
        while (messages.size > 8) {
            messages.removeFirst()
        }
    }

    fun count(name: String) {
        opcodeCounts[name] = (opcodeCounts[name] ?: 0) + 1
    }

    /** Top [n] opcodes by frequency, `"NAME xN"` strings (diagnostics row). */
    fun topOpcodes(n: Int): List<String> =
        opcodeCounts.entries.sortedByDescending { it.value }.take(n).map { "${it.key} x${it.value}" }

    /** Compact skills row: `"Atk 3/3 Str 3/3 ..."`, first [n] with xp > 0-or-first. */
    fun statSummary(n: Int): String = (0 until minOf(n, statBase.size)).joinToString(" ") {
        "${GameSession.SKILL_NAMES[it].take(3)} ${statBase[it]}/${statEffective[it]}"
    }
}
