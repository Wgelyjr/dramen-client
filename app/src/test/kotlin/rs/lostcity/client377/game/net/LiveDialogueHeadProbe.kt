// Probe for the dialogue-window / chat-head fix: log in as the dev account
// (church spawn, Pious Pete nearby), Talk-to the first NPC offering an op,
// and dump the chat-modal interface tree the engine drives — head model
// types/ids, background graphics, text comps — plus whether the head model
// actually loads. Gated on LC377_LIVE.
package rs.lostcity.client377.game.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.ChatModalRender
import rs.lostcity.client377.game.client.GameLoop
import rs.lostcity.client377.game.config.IfType
import rs.lostcity.client377.game.config.NpcType

class LiveDialogueHeadProbe {

    @Test
    fun dialogueDump() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)

        val loop = GameLoop(OkHttpClient(), host!!)
        try {
            for (tryNo in 0 until 20) {
                try {
                    loop.login(DEV_USER, DEV_PASS)
                    break
                } catch (e: Exception) {
                    if (!e.message.orEmpty().contains("responseCode=5") || tryNo == 19) throw e
                    delay(2000)
                }
            }
            loop.pumpToSpawn()
            loop.loadWorld()
            loop.pumpUntilSpawned()
            repeat(20) { loop.cycleAndRender() }
            // Park next to Lumbridge church — the talkable-neighborhood
            // lottery (guide-quest NPCs without opnpc1 triggers, swamp
            // crowd, unreachable dock customs) made nearby dialog random
            // (v0.31.18 probe runs). Pious Pete (head-capable) wanders
            // this beat; the church crowd all have real scripts.
            loop.say("::tele 3222 3226")
            repeat(150) { loop.cycleAndRender() }
            loop.entities?.let { e -> synchronized(e) { e.chatLines(3).forEach { println("TELECHAT| $it") } } }

            val st = loop.ifaces!!
            val ents = loop.entities!!
            synchronized(ents) {
                val lp = ents.localPlayer
                println("lp ready=${lp.ready} gender=${lp.gender} appearance=${lp.appearance.contentToString()} colour=${lp.colour.contentToString()}")
                for (v in lp.appearance) {
                    when {
                        v in 0x100 until 0x200 -> {
                            val idk = rs.lostcity.client377.game.config.IdkType.list[v - 0x100]
                            println("slot idk ${v - 0x100} head=${idk.head.contentToString()} checkHead=${idk.checkHead()} headModel=${idk.getHeadNoCheck() != null}")
                        }
                        v >= 0x200 -> {
                            val o = rs.lostcity.client377.game.config.ObjType.list(v - 0x200)
                            println("slot obj ${v - 0x200} manhead=${o.manhead} checkHeadModel=${o.checkHeadModel(lp.gender)}")
                        }
                    }
                }
                println("getHeadModel=${lp.getHeadModel()}")
                // Pump so on-demand js5 can land, then retest the head path.
            }
            repeat(250) { loop.cycleAndRender() }
            synchronized(ents) {
                val lp = ents.localPlayer
                println(
                    "after pump: head63=${rs.lostcity.client377.game.dash3d.Model.loadModel(63) != null} " +
                        "head77=${rs.lostcity.client377.game.dash3d.Model.loadModel(77) != null} " +
                        "lpHead=${lp.getHeadModel() != null} " +
                        "peteHead=${rs.lostcity.client377.game.config.NpcType.list(3207).getHead()}",
                )
            }
            val candidates = ArrayList<Pair<Int, Int>>()
            synchronized(ents) {
                val lx = ents.localPlayer.x
                val lz = ents.localPlayer.z
                for (i in 0 until ents.npcCount) {
                    val n = ents.npc[ents.npcIds[i]] ?: continue
                    val name = n.type?.name ?: ""
                    val dist = kotlin.math.abs(n.x - lx) + kotlin.math.abs(n.z - lz)
                    println("npc ${ents.npcIds[i]} [$name] at ${n.x},${n.z} d=$dist ops=${n.type?.op?.map { it ?: "-" }}")
                    val ops = n.type?.op
                    if (ops != null && !name.startsWith("Brave") &&
                        ops.any { it != null && it.equals("Talk-to", ignoreCase = true) } &&
                        dist < 4000
                    ) {
                        candidates += ents.npcIds[i] to dist
                    }
                }
            }
            candidates.sortBy { it.second }
            check(candidates.isNotEmpty()) { "no talkable npc" }
            outer@ for ((candId, _) in candidates.take(5)) {
                val type0 = ents.npc[candId]?.type?.id ?: continue
                println("TALKING TO npc=$candId type=$type0")
                loop.runMenuItem(GameLoop.WorldMenuItem(GameLoop.WorldAction.OP_NPC1, candId, 0, 0, "Talk-to"))
                for (i in 0 until 900) {
                    loop.cycleAndRender()
                    if (st.chatModalId != -1 || st.mainModalId != -1 || st.sideModalId != -1 || st.dialogInputOpen) break@outer
                    if (i > 0 && i % 150 == 0) {
                        loop.runMenuItem(
                            GameLoop.WorldMenuItem(GameLoop.WorldAction.OP_NPC1, candId, 0, 0, "Talk-to"),
                        )
                    }
                    if (i % 200 == 199) {
                        loop.entities?.let { e ->
                            synchronized(e) {
                                println("wait $i lp=(${e.localPlayer.x},${e.localPlayer.z}) chat=${st.chatModalId}")
                            }
                        }
                    }
                    delay(20)
                }
                loop.entities?.let { e -> synchronized(e) { e.chatLines(3).forEach { println("CHAT| $it") } } }
                println("candidate $candId failed; trying next")
            }
            println("after talk: main=${st.mainModalId} side=${st.sideModalId} chat=${st.chatModalId} dialogInput=${st.dialogInputOpen} pauseBtn=${st.resumedPauseButton}")
            run {
                loop.entities?.let { e -> synchronized(e) { e.chatLines(6).forEach { println("CHAT| $it") } } }
            }

            for (modalName in listOf("chat" to st.chatModalId, "main" to st.mainModalId, "side" to st.sideModalId)) {
                if (modalName.second == -1) continue
                walk(modalName.second, 0)
            }
            // Save the actual rendered frame (player-head turn).
            fun savePng(name: String) {
                val px = loop.renderScene() ?: return
                val w = 512
                val h = px.size / w
                // Bare PPM (java.awt is not on the unit-test JVM).
                val sb = StringBuilder()
                sb.append("P6\n$w $h\n255\n")
                java.io.DataOutputStream(java.io.FileOutputStream("/tmp/opencode/$name.ppm")).use { o ->
                    o.write(sb.toString().toByteArray())
                    val row = ByteArray(w * 3)
                    for (y in 0 until h) {
                        for (x in 0 until w) {
                            val c = px[y * w + x]
                            row[x * 3] = (c shr 16 and 0xff).toByte()
                            row[x * 3 + 1] = (c shr 8 and 0xff).toByte()
                            row[x * 3 + 2] = (c and 0xff).toByte()
                        }
                        o.write(row)
                    }
                }
                println("saved $name ${w}x$h")
            }
            // Render the dialogue frame headlessly and save it.
            repeat(200) { loop.cycleAndRender() }
            savePng("probe_dlg_ktdev")
            // Exercise the DOCK path (shell chatModal core, same pipeline,
            // transparent buffer) and count pixels inside the head rect —
            // the v0.31.17 "heads missing in the dialogue pane" report.
            dockProbe(loop, "ktdev-turn")
            // Click through three dialogue turns; dump each head state.
            for (turn in 1..4) {
                val sent = loop.resumeDialogClick()
                println("resumeClick $turn sent=$sent")
                repeat(80) { loop.cycleAndRender() }
                println("--- turn $turn chat=${st.chatModalId} pause=${st.pauseDialogOpen()} ---")
                if (st.chatModalId != -1) walk(st.chatModalId, 0)
                if (turn == 4) {
                    savePng("probe_dlg_pete")
                    dockProbe(loop, "pete-turn")
                }
            }
        } finally {
            loop.close()
        }
    }

    /** Render via the shell's chat-modal core and check the head pixels. */
    private fun dockProbe(loop: GameLoop, tag: String) {
        val root = loop.chatRoot()
        if (root == null) {
            println("DOCKRENDER[$tag]: no chat root")
            return
        }
        val rect = ChatModalRender.headRect(root)?.contentToString()
        val f = ChatModalRender.render(loop, 0, boost = true)
        if (f == null) {
            println("DOCKRENDER[$tag]: empty frame")
            return
        }
        println("DOCKRENDER[$tag] ${f.w}x${f.h} bbox=(${f.minX},${f.minY})-(${f.maxX},${f.maxY}) headRect=$rect")
        val hr = ChatModalRender.headRect(root)
        if (hr != null) {
            var n = 0
            for (y in hr[1] until (hr[1] + hr[3]).coerceAtMost(f.h)) {
                for (x in hr[0] until (hr[0] + hr[2]).coerceAtMost(f.w)) {
                    if (f.buf[y * f.w + x] != 0) n++
                }
            }
            println("DOCKRENDER[$tag] headPixels=$n of ${hr[2] * hr[3]}")
        }
        // Save the cropped band for eyeballing.
        val cw = f.maxX - f.minX + 1
        val chh = f.maxY - f.minY + 1
        val sb = StringBuilder()
        sb.append("P6\n$cw $chh\n255\n")
        java.io.DataOutputStream(java.io.FileOutputStream("/tmp/opencode/probe_dock_$tag.ppm")).use { o ->
            o.write(sb.toString().toByteArray())
            val row = ByteArray(cw * 3)
            for (y in 0 until chh) {
                for (x in 0 until cw) {
                    val c = f.buf[(y + f.minY) * f.w + f.minX + x]
                    row[x * 3] = (c shr 16 and 0xff).toByte()
                    row[x * 3 + 1] = (c shr 8 and 0xff).toByte()
                    row[x * 3 + 2] = (c and 0xff).toByte()
                }
                o.write(row)
            }
        }
        println("DOCKRENDER[$tag] saved probe_dock_$tag.ppm ${cw}x$chh")
    }

    private fun walk(id: Int, depth: Int) {
        if (depth > 8) return
        val c = IfType.list.getOrNull(id) ?: return
        val extra = buildString {
            if (c.model1Type != 0) {
                append(" m1=${c.model1Type}:${c.model1Id}")
                if (c.model1Type == 2 && c.model1Id in 0 until NpcType.numDefinitions) {
                    val nt = NpcType.list(c.model1Id)
                    append("(head=${nt.head?.contentToString()} loadable=${nt.getHead() != null})")
                }
            }
            if (c.model2Type != 0) append(" m2=${c.model2Type}:${c.model2Id}")
            if (c.graphic != null) append(" gfx")
            if (c.modelZoom != 0) append(" zoom=${c.modelZoom}")
            if (c.modelAnim != 0) append(" anim=${c.modelAnim}")
            if (c.text != null) append(" txt='${c.text}'")
            if (c.centre) append(" centre")
            if (c.hide) append(" HIDDEN")
        }
        println("${"  ".repeat(depth)}#${c.id} t=${c.type} bt=${c.buttonType} @${c.x},${c.y} ${c.width}x${c.height}$extra")
        val cx = c.childX
        val cy = c.childY
        c.children?.forEachIndexed { i, kid ->
            walk(kid, depth + 1)
            // annotate packed position on the child line we just printed
            if (cx != null && cy != null) println("${"  ".repeat(depth + 1)}   (packed @${cx.getOrElse(i) { 0 }},${cy.getOrElse(i) { 0 }})")
        }
    }
}
