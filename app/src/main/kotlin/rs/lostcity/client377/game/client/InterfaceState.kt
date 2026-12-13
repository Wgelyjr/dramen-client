package rs.lostcity.client377.game.client

import rs.lostcity.client377.game.config.ButtonType
import rs.lostcity.client377.game.config.IdkType
import rs.lostcity.client377.game.config.IfType
import rs.lostcity.client377.game.config.ObjType
import rs.lostcity.client377.game.config.VarBitType
import rs.lostcity.client377.game.config.VarpType
import rs.lostcity.client377.game.constants.ClientProt
import rs.lostcity.client377.game.constants.ServerProt
import rs.lostcity.client377.game.dash3d.EntityUpdates
import rs.lostcity.client377.game.net.GameSession
import rs.lostcity.client377.game.graphics.Pix8
import rs.lostcity.client377.game.graphics.Pix32
import rs.lostcity.client377.game.graphics.PixFont
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet
import kotlin.math.sin

/**
 * Interface engine state (docs/android-ui-plan.md §4): the server-driven
 * IfType runtime the TS client keeps on `Client` — the var store
 * (`var`/`varServ` + `clientVar` side effects), which interface is open in
 * each slot (chat/side/modal/overlay), the active tab, tab panel map, pause
 * dialog state — plus the packet surface ([handle]) and the click sends the
 * UI layer invokes. Threading follows [GameLoop]: all access runs under the
 * [EntityUpdates] monitor the caller holds.
 */
class InterfaceState(
    private val session: GameSession,
    private val entities: EntityUpdates?,
) {
    /**
     * The avatar interface head components render (TS passes `localPlayer`
     * into `IfType.getTempModel` for model1Type 3).
     */
    val headPlayer: rs.lostcity.client377.game.dash3d.ClientPlayer?
        get() = entities?.localPlayer?.takeIf { it.ready }

    // === var store (TS Client.var / varServ / stringConstants) ===========
    val vars = IntArray(VAR_COUNT)
    val varServ = IntArray(VAR_COUNT) { -1 }
    val stringConstants = arrayOfNulls<String>(2000)

    fun getVar(id: Int): Int {
        if (id in varServ.indices && varServ[id] >= 0) {
            return varServ[id]
        }
        return vars.getOrElse(id) { 0 }
    }

    /** TS `clientVar`: side effects a var change triggers (brightness, chat fx). */
    fun clientVar(id: Int) {
        if (id < 0 || id >= VarpType.numDefinitions) {
            return
        }
        val clientCode = VarpType.list[id].clientcode
        if (clientCode != 0) {
            android.util.Log.i("LC377DBG", "clientVar varp=$id code=$clientCode value=${vars[id]}")
        }
        when (clientCode) {
            0 -> Unit
            1 -> {
                when (vars[id]) {
                    1 -> rs.lostcity.client377.game.dash3d.Pix3D.initColourTable(0.9)
                    2 -> rs.lostcity.client377.game.dash3d.Pix3D.initColourTable(0.8)
                    3 -> rs.lostcity.client377.game.dash3d.Pix3D.initColourTable(0.7)
                    4 -> rs.lostcity.client377.game.dash3d.Pix3D.initColourTable(0.6)
                }
                revision++
            }
            3 -> rs.lostcity.client377.game.sound.AudioEngine.setMusicSetting(vars[id])
            4 -> rs.lostcity.client377.game.sound.AudioEngine.setSfxSetting(vars[id])
            6 -> chatEffects = vars[id]
            else -> Unit
        }
    }

    /** VARP_SYNC (TS 7372): snap all vars to the authoritative set. */
    fun varpSync() {
        for (i in vars.indices) {
            if (vars[i] != varServ[i]) {
                vars[i] = varServ[i]
                clientVar(i)
                revision++
            }
        }
    }

    /** Chat colour-effects flag (clientcode 6). */
    var chatEffects = 0

    /** 289 fork protocol: packet field order/variants follow the 289 wire. */
    var legacy: Boolean = false

    // === interface slots (TS mainModalId, activeIcon, ...) ===============
    var mainModalId = -1
    var mainOverlayId = -1
    var sideModalId = -1
    var chatModalId = -1
    var activeIcon = 3 // TS default: inventory tab (Client.ts 476)
    val sideIcon = IntArray(14) { -1 }
    var tutComId = -1

    /** Hovered component per draw area (TS overMain/Side/ChatComId). */
    var overMainComId = -1
    var overSideComId = -1
    var overChatComId = -1

    /** Pause dialog (TS pauseButtonName/pauseButtonParam/pauseButtonCom). */
    var resumedPauseButton = false
    private var pauseButtonName: String? = null
    private var pauseButtonParam = 0
    private var pauseButtonCom = -1

    /** Numeric dialog input active (TS dialogInputOpen, P_COUNTDIALOG). */
    var dialogInputOpen = false
    var dialogInput = ""

    /** Item "use" mode (TS useMode/objSelected*): name shown in menus. */
    var usedItemName: String? = null

    /** Obj id of the held (Use-armed) item, for OPHELDU. */
    var usedItemObj = -1

    /** Drop the Use-armed state (target sent or cancelled). */
    fun clearHeldItem() {
        usedItemName = null
        usedItemObj = -1
        usedItemSlot = -1
        usedItemCom = -1
    }
    var usedItemSlot = -1
    var usedItemCom = -1

    /**
     * Spell target mode (TS `targetMode`/`targetComId`/`targetMask`/
     * `targetOp`, set by a `buttontype=target` press — TS TGT_BUTTON). The
     * world menu swaps to "Cast X on Y" entries while armed; a tap outside
     * the viewport disarms (mobile cancel, TS right-click equivalent).
     */
    var targetMode = false
        private set
    var targetComId = -1
        private set
    var targetMask = 0
        private set

    /** Spell op phrase, e.g. "Cast Wind Strike at" (TS `targetOp`). */
    var targetOp = ""
        private set

    /** Arm a spell target (TS TGT_BUTTON: verb split around its space). */
    fun startTarget(com: IfType) {
        val verb = com.targetVerb ?: "Cast"
        val prefix = verb.substringBefore(' ')
        val suffix = verb.substringAfter(' ', "")
        targetOp = (
            prefix + " " + (com.targetBase ?: "") +
                if (suffix.isNotEmpty()) " $suffix" else ""
            ).trim()
        targetComId = com.id
        targetMask = com.targetMask
        targetMode = true
        clearHeldItem() // TS: useMode = 0 when a target mode arms
        revision++
    }

    /** Disarm the spell target (TS `targetMode = 0` on pick/cancel). */
    fun clearTarget() {
        if (!targetMode) return
        targetMode = false
        targetComId = -1
        targetMask = 0
        revision++
    }

    /** Redraw bookkeeping the shell polls (TS redrawSide/chat/icons). */
    var revision = 0
        private set

    fun bump() {
        revision++
    }

    /** Local player absolute tile (route head + zone base; getIfVar coordx/z). */
    private fun tileX(): Int = entities?.let { (it.localPlayer.routeX[0] + session.snapshot.zoneX * 64) shr 7 } ?: 0

    private fun tileZ(): Int = entities?.let { (it.localPlayer.routeZ[0] + session.snapshot.zoneZ * 64) shr 7 } ?: 0

    /** Media sprites the interface layer draws directly. */
    var invBack: Pix8? = null
        private set
    var chatBack: Pix8? = null
        private set
    var scrollbar1: Pix8? = null
        private set
    var scrollbar2: Pix8? = null
        private set

    /** Tab sprites (`sideicons` pack, TS 331/1054); slot 7 has no sprite. */
    val sideIcons = arrayOfNulls<Pix8>(14)

    /** TS `Client.p11` — font for inventory slot counts (TS IfType.init fonts[0]). */
    var invCountFont: PixFont? = null
        private set

    /** Load interface definitions + media sprites + fonts (TS 1227/1084). */
    fun loadMedia(interfaces: JagFile, media: JagFile, fonts: Array<PixFont?>?, config: JagFile) {
        IfType.init(interfaces, media, fonts)
        // v0.31.37 (user: "volume setting does nothing"): varp.dat was never
        // loaded, so numDefinitions stayed 0 and `clientVar` early-returned —
        // every clientcode side effect (music/sfx volume 3/4, brightness 1,
        // chat fx 6) was dead on every server. TS loads VarPlayerType from
        // the CONFIG master's `varp.dat` in p200.
        runCatching { VarpType.init(config) }.onFailure {
            android.util.Log.w("LC377", "VarpType.init failed", it)
        }
        if (VarpType.numDefinitions > 0) {
            val cc = ArrayList<String>()
            for (i in 0 until VarpType.numDefinitions) {
                if (VarpType.list[i].clientcode != 0) cc.add("$i:${VarpType.list[i].clientcode}")
            }
            android.util.Log.i("LC377", "varp defs=${VarpType.numDefinitions} clientcodes=$cc")
        }
        // TS IfType.init order: [p11, p12, b12, q8] — index 0 is p11, the
        // font inventory counts draw with (TS 10578 this.p11).
        invCountFont = fonts?.getOrNull(0)
        runCatching { invBack = Pix8.depack(media, "invback") }
        runCatching { chatBack = Pix8.depack(media, "chatback") }
        runCatching { scrollbar1 = Pix8.depack(media, "scrollbar1") }
        runCatching { scrollbar2 = Pix8.depack(media, "scrollbar2") }
        for (i in 0 until 13) {
            runCatching { sideIcons[i] = Pix8.depack(media, "sideicons", i) } // TS 1054
        }
    }

    // === packets (GameSession routes the IF_*/INV_*/VARP_* opcodes) ======
    @Suppress("CyclomaticComplexMethod", "LongMethod")
    fun handle(opcode: Int, pkt: Packet): Boolean {
        when (opcode) {
            ServerProt.TUT_OPEN -> {
                // 377: p2_alt1(component) — tutorial overlay root (TUT_OPEN
                // from start_tutorial; 65535/-1 closes it, TS 6557/1933)
                // 289: p2(component)
                var comId = if (legacy) pkt.g2() else pkt.g2_alt1()
                if (comId == 65535) {
                    comId = -1
                }
                tutComId = comId
                revision++
            }
            ServerProt.IF_OPENCHAT -> {
                val comId = pkt.g2()
                android.util.Log.i("LC377DBG", "if OPENCHAT modal=$comId")
                ifAnimReset(comId)
                sideModalId = -1
                chatModalId = comId
                mainModalId = -1
                resumedPauseButton = false
            }
            ServerProt.IF_OPENMAIN_SIDE -> {
                // 289: p2(main), p2(side)
                val mainComId = if (legacy) pkt.g2() else pkt.g2_alt2()
                val sideComId = if (legacy) pkt.g2() else pkt.g2_alt3()
                android.util.Log.i("LC377DBG", "if OPENMAIN_SIDE main=$mainComId side=$sideComId")
                chatModalId = -1
                dialogInputOpen = false
                mainModalId = mainComId
                sideModalId = sideComId
                resumedPauseButton = false
            }
            ServerProt.IF_CLOSE -> {
                android.util.Log.i("LC377DBG", "if CLOSE (chat was $chatModalId)")
                sideModalId = -1
                chatModalId = -1
                dialogInputOpen = false
                mainModalId = -1
                resumedPauseButton = false
            }
            ServerProt.IF_OPENMAIN -> {
                // 289: p2(component)
                val comId = if (legacy) pkt.g2() else pkt.g2_alt3()
                android.util.Log.i("LC377DBG", "if OPENMAIN $comId")
                ifAnimReset(comId)
                sideModalId = -1
                chatModalId = -1
                dialogInputOpen = false
                mainModalId = comId
                resumedPauseButton = false
            }
            ServerProt.IF_OPENSIDE -> {
                // 289: p2(component)
                val comId = if (legacy) pkt.g2() else pkt.g2_alt3()
                android.util.Log.i("LC377DBG", "if OPENSIDE $comId")
                ifAnimReset(comId)
                chatModalId = -1
                dialogInputOpen = false
                sideModalId = comId
                mainModalId = -1
                resumedPauseButton = false
            }
            ServerProt.IF_OPENOVERLAY -> {
                val comId = pkt.g2b()
                if (comId >= 0) {
                    ifAnimReset(comId)
                }
                mainOverlayId = comId
            }
            ServerProt.IF_OPENFULL -> {
                // 377: p2_alt1(overlay), p2_alt2(main)
                val overlayComId = pkt.g2_alt1()
                val mainComId = pkt.g2_alt2()
                ifAnimReset(mainComId)
                mainModalId = mainComId
                mainOverlayId = overlayComId
            }
            ServerProt.IF_SETTAB -> {
                // 377: p1_alt3(tab), p2_alt2(comId); 65535 -> none
                // 289: p2(comId), p1(tab)
                val icon: Int
                var comId: Int
                if (legacy) {
                    comId = pkt.g2()
                    icon = pkt.g1()
                } else {
                    icon = pkt.g1_alt3()
                    comId = pkt.g2_alt2()
                }
                if (comId == 65535) {
                    comId = -1
                }
                if (icon in sideIcon.indices) {
                    sideIcon[icon] = comId
                }
            }
            ServerProt.IF_SETTAB_ACTIVE -> // 289: p1(tab)
                activeIcon = if (legacy) pkt.g1() else pkt.g1_alt2()
            ServerProt.IF_SETCOLOUR -> {
                val com = IfType.list[pkt.g2()] ?: return true
                // 289: p2(colour)
                val colour = if (legacy) pkt.g2() else pkt.g2_alt2()
                val r = (colour shr 10) and 0x1f
                val g = (colour shr 5) and 0x1f
                val b = colour and 0x1f
                com.colour = (r shl 19) + (g shl 11) + (b shl 3)
            }
            ServerProt.IF_SETHIDE -> {
                // 377: pbool first, then com; 289: p2(com), pbool(hidden)
                if (legacy) {
                    val com = IfType.list[pkt.g2()] ?: return true
                    com.hide = pkt.g1() == 1
                } else {
                    val hide = pkt.g1() == 1
                    val com = IfType.list[pkt.g2()] ?: return true
                    com.hide = hide
                }
            }
            ServerProt.IF_SETOBJECT -> {
                // 377: p2(zoom), p2_alt1(obj), p2_alt3(com); 289: p2(com), p2(obj), p2(scale)
                val com: IfType
                val objId: Int
                val zoom: Int
                if (legacy) {
                    com = IfType.list[pkt.g2()] ?: return true
                    objId = pkt.g2()
                    zoom = pkt.g2()
                } else {
                    zoom = pkt.g2()
                    objId = pkt.g2_alt1()
                    com = IfType.list[pkt.g2_alt3()] ?: return true
                }
                if (objId != 65535) {
                    val type = ObjType.list(objId)
                    com.model1Type = 4
                    com.model1Id = objId
                    com.modelXAn = type.xan2d
                    com.modelYAn = type.yan2d
                    com.modelZoom = (type.zoom2d * 100) / zoom
                } else {
                    com.model1Type = 0
                }
            }
            ServerProt.IF_SETMODEL -> {
                // 377: p2_alt3(model), p2_alt3(com); 289: p2(com), p2(model)
                val modelId: Int
                val com: IfType
                if (legacy) {
                    com = IfType.list[pkt.g2()] ?: return true
                    modelId = pkt.g2()
                } else {
                    modelId = pkt.g2_alt3()
                    com = IfType.list[pkt.g2_alt3()] ?: return true
                }
                com.model1Type = 1
                com.model1Id = modelId
            }
            ServerProt.IF_SETANIM -> {
                // 289: p2(com), p2(seq)
                val com = IfType.list[if (legacy) pkt.g2() else pkt.g2_alt3()] ?: return true
                val seqId = if (legacy) pkt.g2() else pkt.g2b_alt2()
                com.modelAnim = seqId
                if (seqId == -1) {
                    com.animFrame = 0
                    com.animCycle = 0
                }
            }
            ServerProt.IF_SETPLAYERHEAD -> {
                // 289: p2(component)
                val com = IfType.list[if (legacy) pkt.g2() else pkt.g2_alt3()] ?: return true
                val lp = entities?.localPlayer
                if (lp != null) {
                    com.model1Type = 3
                    com.model1Id =
                        (lp.colour[0] shl 24) + (lp.colour[4] shl 18) +
                            (lp.appearance[0] shl 12) + (lp.appearance[8] shl 6) + lp.appearance[11]
                }
            }
            ServerProt.IF_SETTEXT -> {
                // 289: p2(component), pjstr(text)
                val com = IfType.list[if (legacy) pkt.g2() else pkt.g2_alt3()] ?: return true
                com.text = pkt.gjstr()
            }
            ServerProt.IF_SETNPCHEAD -> {
                // 377: p2_alt2(npc), p2_alt1(com); 289: p2(com), p2(npc)
                val npcId: Int
                val com: IfType
                if (legacy) {
                    com = IfType.list[pkt.g2()] ?: return true
                    npcId = pkt.g2()
                } else {
                    npcId = pkt.g2_alt2()
                    com = IfType.list[pkt.g2_alt1()] ?: return true
                }
                com.model1Type = 2
                com.model1Id = npcId
            }
            ServerProt.IF_SETPOSITION -> {
                // 377: p2_alt1(y), p2_alt1(x), p2(com); 289: p2(com), p2(x), p2(y)
                val x: Int
                val y: Int
                val com: IfType
                if (legacy) {
                    com = IfType.list[pkt.g2()] ?: return true
                    x = pkt.g2()
                    y = pkt.g2()
                } else {
                    y = pkt.g2b_alt1()
                    x = pkt.g2b_alt1()
                    com = IfType.list[pkt.g2()] ?: return true
                }
                com.x = x
                com.y = y
            }
            ServerProt.IF_SETSCROLLPOS -> {
                val com = IfType.list[pkt.g2()] ?: return true
                // 289: p2(y)
                var pos = if (legacy) pkt.g2() else pkt.g2_alt3()
                if (com.type == rs.lostcity.client377.game.config.ComponentType.TYPE_LAYER) {
                    if (pos < 0) {
                        pos = 0
                    }
                    if (pos > com.scrollHeight - com.height) {
                        pos = com.scrollHeight - com.height
                    }
                    com.scrollPos = pos
                }
            }
            ServerProt.IF_SETANGLE -> {
                // 377: p2_alt2(xan), p2_alt3(com), p2_alt2(zoom), p2_alt1(yan)
                val xan = pkt.g2_alt2()
                val com = IfType.list[pkt.g2_alt3()] ?: return true
                val zoom = pkt.g2_alt2()
                val yan = pkt.g2_alt1()
                com.modelXAn = xan
                com.modelYAn = yan
                com.modelZoom = zoom
            }
            ServerProt.UPDATE_INV_FULL -> {
                val com = IfType.list[pkt.g2()] ?: return true
                val invType = com.linkObjType ?: return true
                val invNumber = com.linkObjNumber ?: return true
                val size = pkt.g2()
                for (i in 0 until size) {
                    // 377: p2_alt3(id+1), p1_alt2(count), 255 -> p4_alt1
                    // 289: p2(id, 0 = empty), p1(count), 255 -> p4
                    if (legacy) {
                        invType[i] = pkt.g2()
                        var count = pkt.g1()
                        if (count == 255) {
                            count = pkt.g4()
                        }
                        invNumber[i] = count
                    } else {
                        invType[i] = pkt.g2_alt3()
                        var count = pkt.g1_alt2()
                        if (count == 255) {
                            count = pkt.g4_alt1()
                        }
                        invNumber[i] = count
                    }
                }
                for (i in size until invType.size) {
                    invType[i] = 0
                    invNumber[i] = 0
                }
            }
            ServerProt.UPDATE_INV_PARTIAL -> {
                val com = IfType.list[pkt.g2()] ?: return true
                val invType = com.linkObjType ?: return true
                val invNumber = com.linkObjNumber ?: return true
                while (pkt.pos < pkt.data.size) {
                    val slot = pkt.g2Smart()
                    val id = pkt.g2()
                    var count = pkt.g1()
                    if (count == 255) {
                        count = pkt.g4()
                    }
                    if (slot in invType.indices) {
                        invType[slot] = id
                        invNumber[slot] = count
                    }
                }
            }
            ServerProt.UPDATE_INV_STOP_TRANSMIT -> {
                // 289: p2(component)
                val com = IfType.list[if (legacy) pkt.g2() else pkt.g2_alt1()] ?: return true
                val invType = com.linkObjType ?: return true
                for (i in invType.indices) {
                    invType[i] = 0
                }
            }
            ServerProt.VARP_SMALL -> {
                // 377: p2_alt2(varp), p1_alt3(value); 289: p2(varp), p1(value)
                val varp = if (legacy) pkt.g2() else pkt.g2_alt2()
                val value = if (legacy) pkt.g1b() else pkt.g1b_alt3()
                if (varp in vars.indices) {
                    varServ[varp] = value
                    if (vars[varp] != value) {
                        vars[varp] = value
                        clientVar(varp)
                    }
                }
            }
            ServerProt.VARP_LARGE -> {
                // 377: p4_alt3(value) FIRST, then p2_alt1(varp)
                // 289: p2(varp), p4(value)
                val value: Int
                val varp: Int
                if (legacy) {
                    varp = pkt.g2()
                    value = pkt.g4()
                } else {
                    value = pkt.g4_alt3()
                    varp = pkt.g2_alt1()
                }
                if (varp in vars.indices) {
                    varServ[varp] = value
                    if (vars[varp] != value) {
                        vars[varp] = value
                        clientVar(varp)
                    }
                }
            }
            ServerProt.P_COUNTDIALOG -> {
                dialogInputOpen = true
                dialogInput = ""
            }
            else -> return false
        }
        revision++
        return true
    }

    /** TS `ifAnimReset`: park a panel's animations. */
    private fun ifAnimReset(id: Int) {
        val parent = IfType.list.getOrNull(id) ?: return
        val children = parent.children ?: return
        for (child in children) {
            IfType.list[child]?.animFrame = 0
        }
    }

    // === var bit / VM =====================================================
    /** VarBit value for getIfVar opcode 14 / getIfActive opcode 31. */
    private fun getVarbit(id: Int): Int {
        val varbit = VarBitType.list.getOrNull(id) ?: return 0
        val value = getVar(varbit.basevar)
        val start = varbit.startbit
        val end = varbit.endbit
        var mask = 0
        for (i in 0..(end - start)) {
            mask = (mask shl 1) or 1
        }
        return (value shr start) and mask
    }

    /**
     * TS `getIfVar`: the tiny numeric opcode stream carried on a component
     * (`%1`..`%5` text substitution, scriptComparator conditions).
     */
    @Suppress("CyclomaticComplexMethod")
    fun getIfVar(com: IfType, scriptId: Int): Int {
        val scripts = com.scripts ?: return -2
        if (scriptId >= scripts.size) {
            return -2
        }
        val script = scripts[scriptId] ?: return -1
        var acc = 0
        var pc = 0
        var arithmetic = 0
        try {
            while (pc < script.size) {
                var register = 0
                var nextArithmetic = 0
                when (val op = script[pc++]) {
                    0 -> return acc
                    1 -> register = session.snapshot.statEffective[script[pc++]]
                    2 -> register = session.snapshot.statBase[script[pc++]]
                    3 -> register = session.snapshot.statXp[script[pc++]]
                    4 -> {
                        // inv_count {com} {obj}
                        val inv = IfType.list.getOrNull(script[pc++])
                        val obj = script[pc++]
                        if (inv != null && obj >= 0 && obj < ObjType.numDefinitions && !ObjType.list(obj).members) {
                            val type = inv.linkObjType ?: IntArray(0)
                            val number = inv.linkObjNumber ?: IntArray(0)
                            for (i in type.indices) {
                                if (type[i] == obj + 1) {
                                    register += number.getOrElse(i) { 0 }
                                }
                            }
                        }
                    }
                    5 -> register = getVar(script[pc++])
                    6 -> register = GameSession.LEVEL_EXPERIENCE[session.snapshot.statBase[script[pc++]] - 1]
                    7 -> register = (getVar(script[pc++]) * 100) / 46875
                    8 -> register = entities?.localPlayer?.combatLevel ?: 0
                    9 -> for (i in 0 until GameSession.SKILL_COUNT) {
                        register += session.snapshot.statBase[i]
                    }
                    10 -> {
                        // inv_contains {com} {obj}
                        val inv = IfType.list.getOrNull(script[pc++])
                        val obj = script[pc++] + 1
                        if (inv != null && obj >= 0 && obj < ObjType.numDefinitions && !ObjType.list(obj - 1).members) {
                            val type = inv.linkObjType ?: IntArray(0)
                            for (i in type.indices) {
                                if (type[i] == obj) {
                                    register = 999999999
                                    break
                                }
                            }
                        }
                    }
                    11 -> register = session.snapshot.runEnergy
                    12 -> register = session.snapshot.runWeight
                    13 -> {
                        val varp = getVar(script[pc++])
                        val lsb = script[pc++]
                        register = if (varp and (1 shl lsb) == 0) 0 else 1
                    }
                    14 -> register = getVarbit(script[pc++])
                    15 -> nextArithmetic = 1
                    16 -> nextArithmetic = 2
                    17 -> nextArithmetic = 3
                    18 -> register = tileX()
                    19 -> register = tileZ()
                    20 -> register = script[pc++]
                    else -> throw IllegalArgumentException("getIfVar opcode $op")
                }
                if (nextArithmetic == 0) {
                    acc = when (arithmetic) {
                        0 -> acc + register
                        1 -> acc - register
                        2 -> if (register != 0) acc / register else acc
                        3 -> acc * register
                        else -> acc
                    }
                    arithmetic = 0
                } else {
                    arithmetic = nextArithmetic
                }
            }
        } catch (_: RuntimeException) {
            return -1
        } catch (_: IndexOutOfBoundsException) {
            return -1
        }
        return -1
    }

    /** TS `getIfActive`: comparator semantics return false on mismatch. */
    fun getIfActive(com: IfType): Boolean {
        val cmp = com.scriptComparator ?: return false
        for (i in cmp.indices) {
            val operand = com.scriptOperand ?: return false
            val value = getIfVar(com, i)
            when (cmp[i]) {
                2 -> if (value >= operand[i]) return false
                3 -> if (value <= operand[i]) return false
                4 -> if (value == operand[i]) return false
                else -> if (value != operand[i]) return false
            }
        }
        return true
    }

    /**
     * TS `inf` / `invNumber` / `niceNumber` display helpers for interface text.
     */
    fun inf(value: Int): String = if (value < 999999999) value.toString() else "*"

    fun invNumber(amount: Int): String = when {
        amount < 100000 -> amount.toString()
        amount < 10000000 -> (amount / 1000).toString() + "K"
        else -> (amount / 1000000).toString() + "M"
    }

    // === sends (TS doAction equivalents for interface actions) ============
    private fun out(opcode: Int): Packet? {
        val login = session.login ?: return null
        return login.beginOut(opcode)
    }

    private fun flush() {
        session.login?.flushOut()
    }

    /**
     * IF_BUTTON for [com] (TS 11837-11848): a clientcode component runs
     * through [clientButton] FIRST — the packet rides out unless the handler
     * suppresses it (logout-confirm). Exactly one [clientButton] call per
     * press: kit/recolour arrows and Accept mutate state (and Accept sends
     * IDK_SAVEDESIGN), so double-invocation would double-step them.
     */
    fun sendIfButton(com: IfType) {
        if (com.clientCode > 0 && !clientButton(com)) {
            return
        }
        android.util.Log.i("LC377DBG", "-> IF_BUTTON com=${com.id}")
        out(ClientProt.IF_BUTTON)?.p2(com.id)
        flush()
    }

    /** OPHELD[1..5] on an inventory slot (TS 9451-9471 field variants). */
    fun sendOpHeld(op: Int, comId: Int, slot: Int, objId: Int) {
        val pkt = out(
            when (op) {
                1 -> ClientProt.OPHELD1
                2 -> ClientProt.OPHELD2
                3 -> ClientProt.OPHELD3
                4 -> ClientProt.OPHELD4
                else -> ClientProt.OPHELD5
            },
        ) ?: return
        // TS doAction 9449-9470: each OPHELDn uses its own byte-order variant
        // AND field order (a=objId, b=slot, c=comId) — plain p2 mis-encodes.
        // 289 fork: obj, slot, com plain for every op.
        if (legacy) {
            pkt.p2(objId); pkt.p2(slot); pkt.p2(comId)
            flush()
            return
        }
        when (op) {
            1 -> { pkt.p2_alt2(comId); pkt.p2_alt1(slot); pkt.p2_alt1(objId) }
            2 -> { pkt.p2_alt1(comId); pkt.p2_alt1(objId); pkt.p2_alt2(slot) }
            3 -> { pkt.p2_alt3(slot); pkt.p2_alt3(objId); pkt.p2_alt1(comId) }
            4 -> { pkt.p2_alt1(slot); pkt.p2_alt2(objId); pkt.p2(comId) }
            else -> { pkt.p2_alt1(slot); pkt.p2_alt3(objId); pkt.p2_alt3(comId) }
        }
        flush()
    }

    /** INV_BUTTON[1..5] on an inventory slot. */
    fun sendInvButton(op: Int, comId: Int, slot: Int, objId: Int) {
        android.util.Log.i("LC377DBG", "-> INV_BUTTON op=$op com=$comId slot=$slot obj=$objId")
        val pkt = out(
            when (op) {
                1 -> ClientProt.INV_BUTTON1
                2 -> ClientProt.INV_BUTTON2
                3 -> ClientProt.INV_BUTTON3
                4 -> ClientProt.INV_BUTTON4
                else -> ClientProt.INV_BUTTON5
            },
        ) ?: return
        // 289 fork: obj, slot, com plain for every op
        if (legacy) {
            pkt.p2(objId); pkt.p2(slot); pkt.p2(comId)
            flush()
            return
        }
        // 377 fork wire (device forensics 2026-12-13, vs the live world's
        // InvButtonDecoder): the per-op FIELD ORDER + variant encoding is
        //   op1: obj=alt2, com, slot
        //   op2: slot=alt2, obj=alt1, com=alt1
        //   op3: obj=alt1, slot=alt3, com
        //   op4: com=alt3, slot=alt1, obj
        //   op5: slot=alt3, obj=alt3, com=alt1
        // The old (289-webclient-era TS line reference) layout decoded to
        // garbage here — the server rejected every bank deposit/withdraw as
        // "item not in inventory" (silently) on :8889.
        when (op) {
            1 -> { pkt.p2_alt2(objId); pkt.p2(comId); pkt.p2(slot) }
            2 -> { pkt.p2_alt2(slot); pkt.p2_alt1(objId); pkt.p2_alt1(comId) }
            3 -> { pkt.p2_alt1(objId); pkt.p2_alt3(slot); pkt.p2(comId) }
            4 -> { pkt.p2_alt3(comId); pkt.p2_alt1(slot); pkt.p2(objId) }
            else -> { pkt.p2_alt3(slot); pkt.p2_alt3(objId); pkt.p2_alt1(comId) }
        }
        flush()
    }

    /** INV_BUTTOND: drop the item in a slot (TS 2325-2340). */
    fun sendDrop(comId: Int, slot: Int, objId: Int) {
        val pkt = out(ClientProt.INV_BUTTOND) ?: return
        if (legacy) {
            // 289: com, slot, targetSlot, mode (7 B); drop = no target
            pkt.p2(comId); pkt.p2(slot); pkt.p2(65535); pkt.p1(0)
            flush()
            return
        }
        // 377 wire is 7 B too (targetSlot p2_alt3, mode p1_alt1, com p2_alt2,
        // slot p2_alt1); the previous 6-byte write desynced the stream.
        pkt.p2_alt3(65535)
        pkt.p1_alt1(0)
        pkt.p2_alt2(comId)
        pkt.p2_alt1(slot)
        flush()
    }

    /** CLOSE_MODAL (TS closeModal). */
    fun sendCloseModal() {
        android.util.Log.i("LC377DBG", "-> CLOSE_MODAL")
        // TS `closeModal` semantics: clear the local ids AND tell the server.
        // The 2004Scape login welcome screen (IF_OPENFULL inter_313) listens
        // to NOTHING — its CLICK HERE TO PLAY close button only closes
        // client-side (teavm closeInterfaces()), so without the local clear
        // the modal would swallow every tap forever (v0.31.33).
        if (out(ClientProt.CLOSE_MODAL) == null) return
        flush()
        sideModalId = -1
        chatModalId = -1
        dialogInputOpen = false
        mainModalId = -1
        mainOverlayId = -1
        resumedPauseButton = false
        revision++
    }

    /**
     * Click-to-continue while a script is paused on P_PAUSEBUTTON (the 377
     * NPC dialogue flow: chatnpc opens a chat modal whose continue button
     * sends RESUME_PAUSEBUTTON once per pause, TS MiniMenuAction.PAUSE_BUTTON).
     */
    fun resumePauseDialog(comId: Int = -1) {
        if (resumedPauseButton) return
        val id = if (comId != -1) comId else continueButtonId()
        sendResumePauseButton(id)
        resumedPauseButton = true
        revision++
    }

    /** The open chat modal's BUTTON_CONTINUE component id (engine resume key). */
    fun continueButtonId(): Int {
        val id = chatModalId
        if (id == -1) return -1
        val root = IfType.list.getOrNull(id) ?: return -1
        return findContinueButtonId(root)
    }

    private fun findContinueButtonId(com: IfType): Int {
        if (com.buttonType == 6) return com.id
        val kids = com.children ?: return -1
        for (cid in kids) {
            val c = IfType.list.getOrNull(cid) ?: continue
            val f = findContinueButtonId(c)
            if (f != -1) return f
        }
        return -1
    }

    /** True when the open chat modal carries a BUTTON_CONTINUE component. */
    fun pauseDialogOpen(): Boolean {
        val id = chatModalId
        if (id == -1) return false
        val root = IfType.list.getOrNull(id) ?: return false
        return hasContinueButton(root)
    }

    private fun hasContinueButton(com: IfType): Boolean {
        if (com.buttonType == 6) return true
        val kids = com.children ?: return false
        for (cid in kids) {
            val child = IfType.list.getOrNull(cid) ?: continue
            if (hasContinueButton(child)) return true
        }
        return false
    }

    /** RESUME_PAUSEBUTTON for the active pause dialog (TS 9696: p2 only). */
    fun sendResumePauseButton(comId: Int = -1) {
        android.util.Log.i("LC377DBG", "-> RESUME_PAUSEBUTTON com=$comId")
        val pkt = out(ClientProt.RESUME_PAUSEBUTTON) ?: return
        pkt.p2(comId)
        flush()
    }

    /**
     * RESUME_P_COUNTDIALOG: continue/resume the open script dialog (engine
     * ResumePCountDialogDecoder reads g4 only; wire is p4(value), 4 bytes).
     * Dialogue chains (message/countdialog procs) advance one line per send.
     */
    fun sendCountDialog(value: Int) {
        val pkt = out(ClientProt.RESUME_P_COUNTDIALOG) ?: return
        pkt.p4(value)
        flush()
        dialogInputOpen = false
        revision++
    }

    /** TUT_CLICKSIDE for a side-tab click while tutorial island is active. */
    fun sendTutClickSide(tab: Int) {
        if (tutComId != -1) {
            out(ClientProt.TUT_CLICKSIDE)?.p1(tab)
            flush()
        }
    }

    fun rememberPauseDialog(comId: Int, param: Int) {
        pauseButtonCom = comId
        pauseButtonParam = param
    }

    /** The pause dialog component id (0 when none). */
    fun pauseButtonComId(): Int = pauseButtonCom

    /** Pause dialog title text (TS `Client.dialogTitle`). */
    fun dialogTitle(): String? = pauseButtonName

    /**
     * Client-side pause-dialog flow (TS `P_COUNTDIALOG`/`RESUME_P_*` pair):
     * a CONTINUE button submits 0; a count dialog switches the input to
     * numeric mode and returns false (the UI then collects the number and
     * calls [sendCountDialog]).
     */
    fun submitPauseTap(): Boolean {
        if (dialogInputOpen) {
            return false
        }
        sendResumePauseButton()
        return true
    }

    /** Numeric dialog submit from the UI keyboard path. */
    fun submitDialogValue(text: String) {
        val value = text.toIntOrNull() ?: 0
        sendCountDialog(value)
    }

    /**
     * TS `clientComponent` equivalents that drive the settings/friend panels:
     * the TOGGLE and SELECT button var updates (TS doAction 9652-9682).
     */
    fun pressButton(com: IfType) {
        when (com.buttonType) {
            ButtonType.BUTTON_TARGET -> startTarget(com) // TS TGT_BUTTON (no IF_BUTTON)
            3 -> sendCloseModal() // BUTTON_CLOSE
            6 -> resumePauseDialog(com.id) // BUTTON_CONTINUE: TS 575 p2 = the button's com id
            4 -> { // BUTTON_TOGGLE: xor the script-selected bit
                val scripts = com.scripts
                if (scripts != null && scripts.isNotEmpty() && scripts[0] != null && scripts[0]!!.isNotEmpty()) {
                    val varp = scripts[0]!![0]
                    val flip = if (getIfActive(com)) 0 else 1
                    vars[varp] = vars[varp] xor (1 shl flip)
                    clientVar(varp)
                    revision++
                }
                sendIfButton(com)
            }
            5 -> { // BUTTON_SELECT: assign the comparator operand
                val scripts = com.scripts
                if (scripts != null && scripts.isNotEmpty() && scripts[0] != null && scripts[0]!!.isNotEmpty()) {
                    val varp = scripts[0]!![0]
                    vars[varp] = com.scriptOperand?.getOrNull(0) ?: 0
                    clientVar(varp)
                    revision++
                }
                sendIfButton(com)
            }
            else -> sendIfButton(com)
        }
    }

    /**
     * Item-menu composition for a component press — the TS
     * `addComponentOptions` TYPE_INV branch (Client 10278-10385). The
     * container's scripted verbs (`com.iop` → INV_BUTTON) and the object's
     * own verbs (`obj.iop` → OPHELD) are MERGED, each entry remembering the
     * packet it rides; `objOps` adds the Drop default and `objUse` the
     * "Use" held-item arm, with Examine always last.
     *
     * ORDER — the reference renders menus through `buildMinimenu`: a bubble
     * sort moves priority-`MiniMenuAction` entries (the >1000 examine /
     * cancel class, see the enum's classic priority values) to the front of
     * the array and the draw loop paints the array in reverse, so the
     * visible top-to-bottom order is the insertion order reversed with
     * examine pinned at the bottom:
     * `iop[0..2]`, "Use" (it is inserted between the TS iop3/iop2 loops),
     * `iop[3]`, `iop[4]`/Drop, the container verbs (op1 first), Examine —
     * i.e. Eat/Wield first, then Use, Drop, Examine. A future menu swap
     * (cf. webclient289 `qol/plugins/MenuSwapper.ts`) should permute THIS
     * list only after this default composition, keeping every entry's
     * action+op intact.
     */
    fun runItemMenuEntries(com: IfType, slot: Int): List<ItemMenuEntry> {
        val invType = com.linkObjType ?: return emptyList()
        if (slot < 0 || slot >= invType.size || invType[slot] <= 0) {
            return emptyList()
        }
        val obj = ObjType.list(invType[slot] - 1)
        val name = obj.name ?: ""
        val entries = ArrayList<ItemMenuEntry>()
        val held = usedItemName
        if (held != null) {
            // TS use-mode: the menu collapses to the single use-with entry.
            entries.add(ItemMenuEntry("Use $held with $name", ItemMenuAction.USE_HELD_ON, 0))
            return entries
        }
        val iop = obj.iop
        fun verb(op: Int): String? =
            iop?.getOrNull(op)?.takeUnless { it.isEmpty() || it == "Hidden" }
        if (com.objOps) {
            // Visible: iop0, iop1, iop2, then "Use", then iop3, iop4/Drop.
            for (op in 0..2) {
                val v = verb(op) ?: continue
                entries.add(ItemMenuEntry(verbLabel(v, name), ItemMenuAction.OPHELD, op + 1))
            }
        }
        if (com.objUse) {
            entries.add(ItemMenuEntry("Use @lre@$name", ItemMenuAction.USE_ARM, 0))
        }
        if (com.objOps) {
            verb(3)?.let {
                entries.add(ItemMenuEntry(verbLabel(it, name), ItemMenuAction.OPHELD, 4))
            }
            val v4 = verb(4)
            if (v4 != null) {
                entries.add(ItemMenuEntry(verbLabel(v4, name), ItemMenuAction.OPHELD, 5))
            } else {
                // TS 10313: items with no op5 verb still offer Drop.
                entries.add(ItemMenuEntry("Drop @lre@$name", ItemMenuAction.OPHELD, 5))
            }
        }
        for (op in 0..4) {
            val v = com.iop?.getOrNull(op)?.takeUnless { it.isEmpty() || it == "Hidden" } ?: continue
            entries.add(ItemMenuEntry(verbLabel(v, name), ItemMenuAction.INV_BUTTON, op + 1))
        }
        entries.add(ItemMenuEntry("Examine @lre@$name", ItemMenuAction.EXAMINE, 0))
        return itemMenuSwap?.invoke(entries) ?: entries
    }

    /**
     * Optional menu-entry swap hook — the touch-shell seam for a QoL menu
     * swapper (TS `qol/plugins/MenuSwapper.ts`). Applied only to the
     * composed list, whose entries are self-describing (each carries its
     * packet action + op), so a permutation can never split a label from
     * its dispatch. `null` (the default) keeps menus exactly as the TS
     * client composes them; see [MenuSwapper] for the rule engine.
     */
    var itemMenuSwap: ((List<ItemMenuEntry>) -> List<ItemMenuEntry>)? = null

    /** Verb + highlighted object name (TS `iop[op] + ' @lre@' + obj.name`). */
    private fun verbLabel(verb: String, name: String): String =
        if (verb.contains("%col")) verb.replace("%col", name) else "$verb @lre@$name"

    /** Menu labels top-to-bottom for display (TS menu order). */
    fun runItemMenuLabels(com: IfType, slot: Int): List<String> =
        runItemMenuEntries(com, slot).map { it.label }

    /**
     * Run the item-menu entry the user picked (TS `doAction`): object verbs
     * ride OPHELD[op], container verbs INV_BUTTON[op], "Use" arms the
     * held-item selection client-side, and any pick while an item is held
     * rides OPHELDU (USEHELD_ONHELD). Examine is client-local (the caller
     * prints the description).
     */
    fun runItemMenu(com: IfType, slot: Int, menuIndex: Int, label: String? = null) {
        val invType = com.linkObjType ?: return
        com.linkObjNumber ?: return
        if (slot < 0 || slot >= invType.size) {
            return
        }
        val objId = invType[slot] - 1
        val entry = runItemMenuEntries(com, slot).getOrNull(menuIndex) ?: return
        if (entry.action != ItemMenuAction.USE_ARM && usedItemName != null && usedItemSlot != -1) {
            // USEHELD_ONHELD: 377 rides OPHELDU, TS 9565 field order:
            // p2(targetObj) p2_alt1(heldSlot) p2_alt1(heldObj) p2_alt3(heldCom)
            // p2_alt2(targetSlot) p2_alt2(targetCom)
            val pkt = out(ClientProt.OPHELDU) ?: return
            if (legacy) {
                // 289: obj, slot, com, useObj, useSlot, useCom all plain
                pkt.p2(objId); pkt.p2(slot); pkt.p2(com.id)
                pkt.p2(usedItemObj); pkt.p2(usedItemSlot); pkt.p2(usedItemCom)
            } else {
                pkt.p2(objId)
                pkt.p2_alt1(usedItemSlot)
                pkt.p2_alt1(usedItemObj)
                pkt.p2_alt3(usedItemCom)
                pkt.p2_alt2(slot)
                pkt.p2_alt2(com.id)
            }
            flush()
            usedItemName = null
            usedItemSlot = -1
            usedItemCom = -1
            usedItemObj = -1
            return
        }
        when (entry.action) {
            ItemMenuAction.USE_ARM -> {
                // TS USEHELD_START: arm the held-item selection, client-local.
                usedItemName = ObjType.list(objId).name
                usedItemObj = objId
                usedItemSlot = slot
                usedItemCom = com.id
            }
            ItemMenuAction.OPHELD -> sendOpHeld(entry.op, com.id, slot, objId)
            ItemMenuAction.INV_BUTTON -> sendInvButton(entry.op, com.id, slot, objId)
            ItemMenuAction.EXAMINE, ItemMenuAction.USE_HELD_ON -> Unit // caller / handled above
        }
    }

    /** Drop via drag-out semantics (TS `mouseDropItemLoop` INV_BUTTOND). */
    fun dropFromSlot(com: IfType, slot: Int) {
        val invType = com.linkObjType ?: return
        if (slot in invType.indices && invType[slot] > 0) {
            sendDrop(com.id, slot, invType[slot] - 1)
        }
    }

    /**
     * The component under a press inside [root] at (px, py), or null (TS
     * mouse-loop hover walk + the `over*ComId` bookkeeping).
     */
    fun press(x: Int, y: Int, root: IfType, px: Int, py: Int): IfType? {
        // Root-and-children union bounds: 2004Scape's full-screen interfaces
        // (IF_OPENFULL inter_313 = the login welcome screen) root at 512x334
        // but place their children — including the CLICK HERE TO PLAY close
        // button — below the root's own height, exactly as on the 765x503
        // 2004 screen. Rejecting at the root rect makes such buttons
        // un-tappable while the draw layer still shows them (v0.31.33).
        val span = rootChildSpan(root)
        if (x < px + span[0] || y < py + span[1] || x >= px + span[2] || y >= py + span[3]) {
            return null
        }
        val com = InterfaceRenderer.hitComponent(root, x, y, px, py, 0)
        pressedCom = com?.id ?: -1
        return com
    }

    /** Root bounds ∪ direct children bounds (left, top, right, bottom). */
    fun rootChildSpan(root: IfType): IntArray {
        var minX = 0
        var minY = 0
        var maxX = root.width
        var maxY = root.height
        val kids = root.children
        if (kids != null) {
            for (i in kids.indices) {
                val c = IfType.list.getOrNull(kids[i]) ?: continue
                val cx = (root.childX?.getOrNull(i) ?: 0) + c.x
                val cy = (root.childY?.getOrNull(i) ?: 0) + c.y
                // TYPE_INV width/height are slot COLUMNS/ROWS (289 cache),
                // like hitComponent — the bank grid (8x36) is 427x374 px,
                // not 8x36 px; treating them as pixels clipped every bank
                // item out of the topLevel draw span (v0.31.33).
                val cw = if (c.type == rs.lostcity.client377.game.config.ComponentType.TYPE_INV) {
                    c.width * (c.marginX + 32)
                } else {
                    c.width
                }
                val ch = if (c.type == rs.lostcity.client377.game.config.ComponentType.TYPE_INV) {
                    c.height * (c.marginY + 32)
                } else {
                    c.height
                }
                if (cx < minX) minX = cx
                if (cy < minY) minY = cy
                if (cx + cw > maxX) maxX = cx + cw
                if (cy + ch > maxY) maxY = cy + ch
            }
        }
        return intArrayOf(minX, minY, maxX, maxY)
    }

    /** Last pressed component id (menu actions resolve against it). */
    var pressedCom: Int = -1

    /** Slot of the last item-menu press (menu picks resolve against it). */
    var pressedSlot: Int = -1

    /** Execute a press: item menus open in the UI layer, buttons fire now.
     * Returns the item-menu labels when a slot press opened a menu instead. */
    fun act(com: IfType, slot: Int): List<String>? {
        if (com.type == rs.lostcity.client377.game.config.ComponentType.TYPE_INV) {
            return runItemMenuLabels(com, slot)
        }
        pressButton(com)
        return null
    }

    /** Inventory slot at a press inside an inv component (-1 outside). */
    fun slotAt(com: IfType, x: Int, y: Int, rootX: Int, rootY: Int, scrollY: Int): Int {
        val invType = com.linkObjType ?: return -1
        var slot = 0
        for (row in 0 until com.height) {
            for (col in 0 until com.width) {
                var slotX = rootX
                var slotY = rootY - scrollY
                // Cell pitch = sprite + margin (bank_main:inv: 47x38 with
                // margin 15,6). A 32px window leaves gaps between cells the
                // eye reads as the slot (tap lands there, deposit misses).
                val cellW = com.marginX + 32
                val cellH = com.marginY + 32
                slotX += col * cellW + (com.invBackgroundX?.getOrNull(slot)?.toInt() ?: 0)
                slotY += row * cellH + (com.invBackgroundY?.getOrNull(slot)?.toInt() ?: 0)
                if (x >= slotX && x < slotX + cellW && y >= slotY && y < slotY + cellH) {
                    return if (slot < invType.size) slot else -1
                }
                slot++
            }
        }
        return -1
    }

    /** TS `niceNumber`: bank-style grouped item counts. */
    fun niceNumber(amount: Int): String {
        var s = amount.toString()
        var i = s.length - 3
        while (i > 0) {
            s = s.substring(0, i) + "," + s.substring(i)
            i -= 3
        }
        if (s.length > 8) {
            s = "@gre@" + s.substring(0, s.length - 8) + " million @whi@($s)"
        } else if (s.length > 4) {
            s = "@cya@" + s.substring(0, s.length - 4) + "K @whi@($s)"
        }
        return " $s"
    }


    /**
     * TS `clientComponent` (12659 per-component draw pass): the logout-confirm
     * panel text, the "Please wait..." placeholder, the design preview spin
     * (modelXAn/modelYAn — the preview MODEL itself is composed and cached by
     * the renderer, which owns the model LRU) and the gender-switch button
     * graphics. Friends/ignore lists need the friend server (out of slice).
     */
    fun clientComponent(com: IfType, worldCycle: Int = 0) {
        when (com.clientCode) {
            130 -> {
                com.text = "Would you like to log out?"
                com.buttonType = 6
            }
            2 -> {
                com.text = "Please wait..."
                com.buttonType = 0
            }
            CC_DESIGN_PREVIEW -> {
                if (designParts.all { it == -1 }) {
                    validateDesign() // configs loaded after construction
                }
                com.modelXAn = 150
                com.modelYAn = (sin(worldCycle / 40.0) * 256.0).toInt() and 0x7ff
            }
            CC_SWITCH_TO_MALE -> {
                if (designButton1 == null) {
                    designButton1 = com.graphic
                    designButton2 = com.graphic2
                }
                com.graphic = if (designGender) designButton2 else designButton1
            }
            CC_SWITCH_TO_FEMALE -> {
                if (designButton1 == null) {
                    designButton1 = com.graphic
                    designButton2 = com.graphic2
                }
                com.graphic = if (designGender) designButton1 else designButton2
            }
            else -> Unit
        }
    }

    // === character design (TS idkDesign*) ================================

    /** TS `idkDesignGender`: true = male (the IDK_SAVEDESIGN p1 inverts). */
    var designGender = true
    val designParts = IntArray(7) { -1 }
    val designColours = IntArray(5)

    /** TS `idkDesignRedraw` as a revision counter; drives preview rebuilds. */
    var designRevision = 0L
        private set

    /** TS `idkDesignButton1/2`: the gender toggle's original graphics. */
    var designButton1: Pix32? = null
    var designButton2: Pix32? = null

    /** TS `validateIdkDesign`: snap every slot to the first legal kit. */
    fun validateDesign() {
        designRevision++
        if (IdkType.numDefinitions == 0) {
            return
        }
        for (i in 0 until 7) {
            designParts[i] = -1
            for (j in 0 until IdkType.numDefinitions) {
                val idk = IdkType.list[j]
                if (!idk.disable && idk.part == i + (if (designGender) 0 else 7)) {
                    designParts[i] = j
                    break
                }
            }
        }
    }

    /** TS `clientButton` CC_CHANGE_*: step one kit through the idk list. */
    private fun designKitShift(part: Int, direction: Int) {
        var kit = designParts.getOrElse(part) { -1 }
        if (kit == -1) {
            return
        }
        val n = IdkType.numDefinitions
        while (true) {
            kit += if (direction == 0) -1 else 1
            if (kit < 0) {
                kit = n - 1
            }
            if (kit >= n) {
                kit = 0
            }
            val idk = IdkType.list.getOrNull(kit) ?: continue
            if (!idk.disable && idk.part == part + (if (designGender) 0 else 7)) {
                designParts[part] = kit
                designRevision++
                return
            }
        }
    }

    /** TS `clientButton` CC_RECOLOUR_*: step one colour through recol1d. */
    private fun designColourShift(part: Int, direction: Int) {
        val n = rs.lostcity.client377.game.dash3d.ClientPlayer.RECOL_1D[part].size
        var colour = designColours.getOrElse(part) { 0 } + (if (direction == 0) -1 else 1)
        if (colour < 0) {
            colour = n - 1
        }
        if (colour >= n) {
            colour = 0
        }
        designColours[part] = colour
        designRevision++
    }

    /**
     * TS `clientButton` CC_ACCEPT_DESIGN: IDK_SAVEDESIGN — gender byte (male
     * sends 0, TS `p1(gender ? 0 : 1)`), 7 kit ids (−1 → 0xFF, the engine's
     * decoder maps 255 back to −1), 5 colour indices. Fixed payload 13, so
     * the fork wire (opcode 27) frames without a size byte.
     */
    private fun sendIdkSaveDesign() {
        val pkt = out(ClientProt.IDK_SAVEDESIGN) ?: return
        pkt.p1(if (designGender) 0 else 1)
        for (i in 0 until 7) {
            pkt.p1(designParts[i])
        }
        for (i in 0 until 5) {
            pkt.p1(designColours[i])
        }
        flush()
    }

    init {
        resetDesign()
    }

    /** TS world-reset design init (Client.ts 4372). */
    fun resetDesign() {
        designGender = true
        validateDesign()
        for (i in 0 until 5) {
            designColours[i] = 0
        }
    }

    /**
     * TS `clientButton` (13706; design-panel scope): run the clientcode's
     * local handler. The return is the TS `notify` flag gating the IF_BUTTON
     * send; every in-scope code falls through to true, as in TS — the logout
     * pair keeps the 377-scope dialog bookkeeping.
     */
    fun clientButton(com: IfType): Boolean {
        if (pauseButtonName == null && com.clientCode == CC_LOGOUT) {
            closeDialog()
            return true
        }
        when (com.clientCode) {
            CC_LOGOUT -> session.close()
            in CC_CHANGE_HEAD_L..CC_CHANGE_FEET_R ->
                designKitShift((com.clientCode - CC_CHANGE_HEAD_L) / 2, com.clientCode and 1)
            in CC_RECOLOUR_HAIR_L..CC_RECOLOUR_SKIN_R ->
                designColourShift((com.clientCode - CC_RECOLOUR_HAIR_L) / 2, com.clientCode and 1)
            CC_SWITCH_TO_MALE -> if (!designGender) {
                designGender = true
                validateDesign()
            }
            CC_SWITCH_TO_FEMALE -> if (designGender) {
                designGender = false
                validateDesign()
            }
            CC_ACCEPT_DESIGN -> sendIdkSaveDesign()
            else -> Unit
        }
        // (BUTTON_TARGET does NOT belong here — TS clientButton has no target
        // branch; the old resumedPauseButton write suppressed dialog resumes.)
        return true
    }

    /** Close a pause dialog and clear its state (TS closeModal bookkeeping). */
    fun closeDialog() {
        pauseButtonName = null
        pauseButtonParam = 0
        pauseButtonCom = -1
        resumedPauseButton = false
        dialogInputOpen = false
        mainModalId = -1
        revision++
    }

    companion object {
        const val VAR_COUNT = 2600

        /** ClientCode.CC_LOGOUT (logout button on the settings panel). */
        const val CC_LOGOUT = 205

        /** ClientCode design-panel codes (ClientCode.ts 300-327). */
        const val CC_CHANGE_HEAD_L = 300
        const val CC_CHANGE_FEET_R = 313
        const val CC_RECOLOUR_HAIR_L = 314
        const val CC_RECOLOUR_SKIN_R = 323
        const val CC_SWITCH_TO_MALE = 324
        const val CC_SWITCH_TO_FEMALE = 325
        const val CC_ACCEPT_DESIGN = 326
        const val CC_DESIGN_PREVIEW = 327
    }
}

/** What an item-menu entry sends when picked (TS `MiniMenuAction` subset). */
enum class ItemMenuAction {
    /** obj.iop verb (or the Drop default) → OPHELD[op]. */
    OPHELD,

    /** Container scripted verb (com.iop) → INV_BUTTON[op]. */
    INV_BUTTON,

    /** "Use item" → arm the held-item selection (USEHELD_START). */
    USE_ARM,

    /** "Use held with item" while an item is selected (USEHELD_ONHELD). */
    USE_HELD_ON,

    /** Examine — client-local, the caller prints the description. */
    EXAMINE,
}

/** One composed item-slot menu entry (see [InterfaceState.runItemMenuEntries]). */
data class ItemMenuEntry(
    /** Display label, RS colour tags included (TS menuOption format). */
    val label: String,
    val action: ItemMenuAction,
    /** OPHELD/INV_BUTTON number (1..5); 0 for the local actions. */
    val op: Int,
)
