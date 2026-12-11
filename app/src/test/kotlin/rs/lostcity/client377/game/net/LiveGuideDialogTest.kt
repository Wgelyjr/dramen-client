package rs.lostcity.client377.game.net

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.GameLoop
import rs.lostcity.client377.game.config.ComponentType

/**
 * Live tutorial-island dialog probe: log in with the dev account, find the
 * `RuneScape Guide` NPC at the TI spawn, run his Talk-to op, pump cycles and
 * report the interface state the engine drove (modal/chat/side ids + any
 * text the dialog wrote). This pins the S7 "NPC dialogs" acceptance: the
 * dialog must reach the client's interface layer (chat modal / main modal /
 * side modal) after a Talk-to. Gated on `LC377_LIVE`.
 */
class LiveGuideDialogTest {

    @Test
    fun talkToGuideDrivesInterface() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)

        val loop = GameLoop(OkHttpClient(), host!!)
        try {
            loop.login(DEV_USER, DEV_PASS)
            assertTrue("no spawn zone", loop.pumpToSpawn())
            loop.loadWorld()
            assertTrue("player never positioned", loop.pumpUntilSpawned())
            repeat(10) { loop.cycleAndRender() }

            val st = loop.ifaces!!
            println(
                "before: main=${st.mainModalId} side=${st.sideModalId} chat=${st.chatModalId} " +
                    "overlay=${st.mainOverlayId} tut=${st.tutComId}",
            )

            // Dump the spawn roster, then pick the guide by exact name.
            repeat(50) { loop.cycleAndRender() }
            val ents0 = loop.entities!!
            synchronized(ents0) {
                for (i in 0 until ents0.npcCount) {
                    val n = ents0.npc[ents0.npcIds[i]] ?: continue
                    println("npc ${ents0.npcIds[i]} [${n.type?.name}] at ${n.x},${n.z}")
                }
                val lp = ents0.localPlayer
                println("local at ${lp.routeX[0]},${lp.routeZ[0]}")
            }
            var npcId = -1
            synchronized(ents0) {
                for (i in 0 until ents0.npcCount) {
                    val n = ents0.npc[ents0.npcIds[i]] ?: continue
                    val name = n.type?.name ?: ""
                    if (name.replace(" ", "").contains("runescaperguide", true) ||
                        name.equals("RuneScape Guide", true)
                    ) {
                        npcId = ents0.npcIds[i]
                        println("guide npc $npcId [${n.type?.name}] at ${n.x},${n.z}")
                        break
                    }
                }
            }
            assertTrue("no guide/wizard NPC near TI spawn", npcId != -1)

            run {
                val g = synchronized(loop.entities!!) { loop.entities!!.npc[npcId] }
                println("guide ops: " + g?.type?.op?.contentToString())
            }

            // Run the Talk-to op exactly as the world menu would (walk-in-
            // range MOVE_OPCLICK + OPNPC1): first non-examine NPC op.
            val talk = GameLoop.WorldMenuItem(
                GameLoop.WorldAction.OP_NPC1, npcId, 0, 0, "Talk-to",
            )
            // The engine drops ops while the player is still `delayed`
            // right after the spawn rebuild — settle, then retry-fire.
            repeat(30) { loop.cycleAndRender() }
            var fired = false
            for (attempt in 0 until 6) {
                loop.runMenuItem(talk)
                for (i in 0 until 120) {
                    loop.cycleAndRender()
                    if (st.dialogInputOpen || (st.chatModalId != -1 && st.pauseDialogOpen())) {
                        fired = true
                        break
                    }
                }
                if (fired) break
                println("talk-to attempt $attempt: no dialog yet")
            }
            println("dialog fired=$fired")

            // Pump ~12s: the engine walk-ranges, fires [opnpc1,...] and IF_SETTEXTs
            // the tutorial text components (6179/6181.. children of the base
            // chat window — no modal root involved in 377).
            var changed = false
            for (i in 0 until 600) {
                loop.cycleAndRender()
                if (st.mainModalId != -1 || st.chatModalId != -1 || st.sideModalId != -1 || st.tutComId != -1) {
                    changed = true
                    break
                }
                val t = 6179..6184
                for (cid in t) {
                    val tx = rs.lostcity.client377.game.config.IfType.list.getOrNull(cid)?.text
                    if (!tx.isNullOrEmpty()) {
                        println("com DTEXT $cid: ${tx.take(160)}")
                        changed = true
                        break
                    }
                }
                if (changed) break
            }
            // The guide's welcome chains through message/countdialog procs:
            // each RESUME_P_COUNTDIALOG click advances one line; after the
            // chain the tutorial varp advances and the panel text moves on.
            var dialogSeen = fired
            for (i in 0 until 300) {
                loop.cycleAndRender()
                if (st.dialogInputOpen || st.chatModalId != -1) {
                    dialogSeen = true
                    break
                }
            }
            println("countdialog opened: $dialogSeen")
            val title0 = rs.lostcity.client377.game.config.IfType.list.getOrNull(6180)?.text.orEmpty()
            var clicks = 0
            var optClick = -1
            val seenTexts = LinkedHashSet<String>()
            for (i in 0 until 4000) {
                loop.cycleAndRender()
                val title = rs.lostcity.client377.game.config.IfType.list.getOrNull(6180)?.text.orEmpty()
                if (title.isNotEmpty() && title != title0) break
                if ((st.dialogInputOpen || st.pauseDialogOpen()) && clicks < 40) {
                    val sent = loop.resumeDialogClick()
                    if (sent) {
                        clicks++
                        println("click $clicks: resumed (modal=" + st.chatModalId + ")")
                        // remember any option modal that followed (click once)
                        st.chatModalId.takeIf { it != -1 }?.let { root ->
                            val opts = ArrayList<rs.lostcity.client377.game.config.IfType>()
                            collectOptions(rs.lostcity.client377.game.config.IfType.list.getOrNull(root), opts)
                            opts.firstOrNull { it.text?.contains("No", true) == true }
                                ?.let { optClick = it.id }
                        }
                    }
                    if (optClick == -1) {
                        st.chatModalId.takeIf { it != -1 }?.let { root ->
                            val opts = ArrayList<rs.lostcity.client377.game.config.IfType>()
                            collectOptions(rs.lostcity.client377.game.config.IfType.list.getOrNull(root), opts)
                            opts.firstOrNull { it.text?.contains("No", true) == true }
                                ?.let { optClick = it.id }
                        }
                    }
                    val t = rs.lostcity.client377.game.config.IfType.list.getOrNull(4885)?.text
                    if (t != null && t.isNotEmpty() && t !in seenTexts) {
                        seenTexts += t
                        println("dialog text: " + t.take(90))
                    }
                }
                // Option modal ("Select an Option"): click an entry (prefer
                // the one that keeps the tutorial running).
                val opt = optClick
                if (opt != -1) {
                    val optCom = rs.lostcity.client377.game.config.IfType.list.getOrNull(opt)
                    if (optCom != null) {
                        println("option click: ${optCom.text}")
                        synchronized(loop.entities!!) { loop.ifaces!!.pressButton(optCom) }
                        optClick = -1
                        repeat(5) { loop.cycleAndRender() }
                    }
                }
            }
            run {
                val rootC = st.chatModalId.takeIf { it != -1 }?.let { rs.lostcity.client377.game.config.IfType.list.getOrNull(it) }
                println("final chat modal: " + st.chatModalId + " pauseOpen=" + st.pauseDialogOpen())
                rootC?.let { dumpCom(it, 0) }
            }
            val title1 = rs.lostcity.client377.game.config.IfType.list.getOrNull(6180)?.text.orEmpty()
            println("dialog clicks: $clicks, title '$title0' -> '$title1'")

            val chat = synchronized(loop.entities!!) { loop.entities!!.chatLines(5) }
            println("chat lines: $chat")
            val tutOk = st.tutComId != -1
            val textOk = rs.lostcity.client377.game.config.IfType.list.getOrNull(6180)?.text?.isNotEmpty() == true
            assertTrue("TUT_OPEN never arrived (tutComId=${st.tutComId})", tutOk)
            assertTrue("no tutorial title text after Talk-to", textOk)
            assertTrue("engine never opened a dialogue (countdialog or chat modal)", dialogSeen)
            // Title advance proves the full chain only from a fresh save;
            // mid-TI saves legitimately stop at the next action step.
            assertTrue(
                "no dialog advance at all (no resume accepted)",
                (title1.isNotEmpty() && title1 != title0) || clicks > 0,
            )
        } finally {
            loop.close()
        }
    }

    private fun collectOptions(
        com: rs.lostcity.client377.game.config.IfType?,
        out: ArrayList<rs.lostcity.client377.game.config.IfType>,
    ) {
        if (com == null) return
        if (com.buttonType == 1 && !com.text.isNullOrEmpty()) out += com
        val kids = com.children ?: return
        for (cid in kids) {
            collectOptions(rs.lostcity.client377.game.config.IfType.list.getOrNull(cid), out)
        }
    }

    private fun dumpCom(com: rs.lostcity.client377.game.config.IfType, depth: Int) {
        println("  ".repeat(depth) + "#" + com.id + " type=" + com.type + " btn=" + com.buttonType + " txt=" + com.text?.take(40))
        val kids = com.children ?: return
        for (cid in kids) {
            val c = rs.lostcity.client377.game.config.IfType.list.getOrNull(cid) ?: continue
            dumpCom(c, depth + 1)
        }
    }

    private fun dumpTexts(com: rs.lostcity.client377.game.config.IfType, out: ArrayList<String>) {
        if (com.type == ComponentType.TYPE_TEXT && com.text != null && com.text!!.isNotEmpty()) {
            out += "#${com.id} \"${com.text}\""
        }
        val kids = com.children ?: return
        for (cid in kids) {
            val child = rs.lostcity.client377.game.config.IfType.list.getOrNull(cid) ?: continue
            dumpTexts(child, out)
        }
    }
}
