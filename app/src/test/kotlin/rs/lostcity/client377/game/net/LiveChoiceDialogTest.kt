// Regression test for the v0.32.1-0.32.5 "NPC choice dialogue shows only
// 'Select an Option'" bug: the p_choice* chat interfaces (chat.rs2) set the
// option lines via IF_SETTEXT, and their config text colour is 0 (black) —
// which meant "unpainted" in every client pixel buffer, so the choices
// rendered nowhere and the modal bbox crop clipped them out entirely (the
// user saw only the header). The fake below drives multi3 through the exact
// dock render path and asserts the option bands contain pixels.
// LC377_LIVE=10.55.1.24:8889 ./gradlew testDebugUnitTest --tests "*LiveChoiceDialogTest*"
package rs.lostcity.client377.game.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.client.ChatModalRender
import rs.lostcity.client377.game.client.GameLoop
import rs.lostcity.client377.game.config.IfType

class LiveChoiceDialogTest {

    /** Static config survey: every chat-modal root that carries a
     * "Select an Option" header (multiN) — child union extents — used to
     * derive the FIXED dialogue plate rect (one size, locked position). */
    @Test
    fun chatModalRectDump() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)
        val loop = GameLoop(OkHttpClient(), host!!)
        val out = StringBuilder()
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
            val roots = LinkedHashSet<Int>()
            for (id in IfType.list.indices) {
                val c = IfType.list[id] ?: continue
                if (c.text == "Select an Option") c.parent?.let { roots.add(it.id) }
            }
            var ux0 = Int.MAX_VALUE; var uy0 = Int.MAX_VALUE; var ux1 = -1; var uy1 = -1
            for (r in roots.sorted()) {
                val root = IfType.list[r] ?: continue
                var x0 = Int.MAX_VALUE; var y0 = Int.MAX_VALUE; var x1 = -1; var y1 = -1
                val kids = root.children ?: intArrayOf()
                for (i in kids.indices) {
                    val c = IfType.list.getOrNull(kids[i]) ?: continue
                    val cx = (root.childX?.getOrNull(i) ?: 0) + c.x
                    val cy = (root.childY?.getOrNull(i) ?: 0) + c.y
                    if (cx < x0) x0 = cx
                    if (cy < y0) y0 = cy
                    if (cx + c.width > x1) x1 = cx + c.width
                    if (cy + c.height > y1) y1 = cy + c.height
                }
                out.appendLine("root $r ${root.width}x${root.height} kids union $x0,$y0..$x1,$y1")
                if (x0 < ux0) ux0 = x0
                if (y0 < uy0) uy0 = y0
                if (x1 > ux1) ux1 = x1
                if (y1 > uy1) uy1 = y1
            }
            out.appendLine("UNION $ux0,$uy0..$ux1,$uy1  (w=${ux1 - ux0} h=${uy1 - uy0})")
            java.io.File("/tmp/opencode/modalrect.txt").writeText(out.toString())
        } finally {
            loop.close()
        }
    }

    /**
     * Real-protocol variant: talk to the (stationary) RuneScape Guide at the
     * TI spawn, click through his dialogue beats with resume clicks, and
     * report every chat-modal the engine drives — child texts AND hide flags
     * exactly as they arrived on the wire (IF_SETTEXT / IF_SETHIDE). If the
     * option lines have text on the wire but the phone shows blank, it is a
     * render bug; empty text or hide=true means a protocol decode bug.
     */
    @Test
    fun realChoiceChainDumpsWireState() = runBlocking {
        val host = System.getenv("LC377_LIVE")
        Assume.assumeNotNull(host)
        val loop = GameLoop(OkHttpClient(), host!!)
        val out = StringBuilder()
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
            val st = loop.ifaces!!
            val ents = loop.entities!!

            var npcId = -1
            synchronized(ents) {
                for (i in 0 until ents.npcCount) {
                    val n = ents.npc[ents.npcIds[i]] ?: continue
                    if ((n.type?.name ?: "").contains("Guide", true)) npcId = ents.npcIds[i]
                }
            }
            out.appendLine("guide npc=$npcId\n")
            if (npcId != -1) {
                val talk = GameLoop.WorldMenuItem(GameLoop.WorldAction.OP_NPC1, npcId, 0, 0, "Talk-to")
                loop.runMenuItem(talk)
                var lastRoot = -2
                for (i in 0 until 2400) {
                    loop.cycleAndRender()
                    if (st.chatModalId != lastRoot) {
                        lastRoot = st.chatModalId
                        out.appendLine("--- cycle $i chat=$lastRoot ---")
                        if (lastRoot != -1) {
                            val root = IfType.list.getOrNull(lastRoot) ?: continue
                            val kids = root.children ?: continue
                            for (k in kids.indices) {
                                val c = IfType.list.getOrNull(kids[k]) ?: continue
                                out.appendLine("  ${kids[k]} hide=${c.hide} type=${c.type} text=${c.text?.take(50)}")
                            }
                        }
                    }
                    // Keep the dialogue moving: click continue whenever offered.
                    if (st.dialogInputOpen || st.pauseDialogOpen()) loop.resumeDialogClick()
                }
            }
            java.io.File("/tmp/opencode/realchoice.txt").writeText(out.toString())
        } finally {
            loop.close()
        }
    }

    @Test
    fun choiceOptionsRenderThroughDockPath() = runBlocking {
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
            repeat(30) { loop.cycleAndRender() }
            val st = loop.ifaces!!

            // Emulate `p_choice3` (chat.rs2) on multi3 (root 2459): header
            // com_0 stays, com_1..3 get the option texts, com_6 shown,
            // com_9 hidden. The engine sends no colours — 0/black is what
            // the render path must cope with.
            fun set(id: Int, t: String) {
                IfType.list.getOrNull(id)?.text = t
            }
            set(2461, "I'm looking for whoever is in charge.")
            set(2462, "I have come to kill everyone here!")
            set(2463, "I'm lost. Where am I?")
            st.chatModalId = 2459

            val f = ChatModalRender.render(loop, 100, boost = false)
            assertTrue("no chat modal render", f != null)
            val frame = f!!
            // The bbox must cover the option rows, not just the header band
            // (pre-fix it was y 1..17).
            assertTrue(
                "modal bbox too short: ${frame.minY}..${frame.maxY}",
                frame.maxY - frame.minY > 60,
            )

            // Lit-pixel census per option row band (multi3 child ys).
            for (band in listOf("opt1" to 24..48, "opt2" to 56..80)) {
                var lit = 0
                for (y in band.second) {
                    if (y >= frame.h) break
                    for (x in 0 until frame.w) if (frame.buf[y * frame.w + x] != 0) lit++
                }
                assertTrue("band ${band.first} empty (black text dropped?)", lit > 50)
            }
        } finally {
            loop.close()
        }
    }
}
