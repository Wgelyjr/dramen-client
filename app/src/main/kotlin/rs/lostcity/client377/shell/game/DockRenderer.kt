package rs.lostcity.client377.shell.game

import android.graphics.Bitmap
import rs.lostcity.client377.game.client.ChatModalRender
import rs.lostcity.client377.game.client.GameLoop
import rs.lostcity.client377.game.client.InterfaceRenderer
import rs.lostcity.client377.game.client.InterfaceState
import rs.lostcity.client377.game.config.ObjType
import rs.lostcity.client377.game.graphics.Pix2D

/**
 * Dock bitmaps for the live session (docs/android-ui-plan.md S1/S5): the
 * `sideicons` tab sprites, the selected menu's IfType panel drawn by the
 * ported `drawInterface` over the `invback` texture, and the quick-strip
 * inventory icons from [ObjType.getSprite]. All rendering runs under
 * [GameLoop.withPix2d] so Pix2D's global target is exclusive (the world pass
 * uses the same lock).
 */
class DockRenderer {

    private var tabIcons: Array<Bitmap?>? = null
    private var tabKey = 0

    /** Raw-interface offset of the cropped panel bitmap (tap remapping). */
    var panelOffX = 0
        private set
    var panelOffY = 0
        private set

    private var panel: Bitmap? = null
    private var panelKey = -1L

    /** Throttled panel re-render while item models are still on demand. */
    private var iconRetry = 0
    private var iconRetryAt = 0L

    private val iconCache = HashMap<Long, Bitmap?>()

    /**
     * Tab icons indexed by side-tab id (0..13, slot 7 has none); native
     * size, blit scales. The sprite pack is *not* tab-indexed: tab 7 is a
     * spacer with no sprite, so tabs 8..13 (friends, ignore, logout, options,
     * controls, music) carry sprites 7..12 (TS `drawUI` 4222-4243 draws
     * sideIcon[8]←sideicons[7] … sideIcon[13]←sideicons[12]). Indexing by
     * sprite number instead shifted the whole right rail by one and dropped
     * the friends icon entirely.
     */
    fun tabIcons(loop: GameLoop, ifaces: InterfaceState): Array<Bitmap?> {
        val key = System.identityHashCode(ifaces)
        tabIcons?.let { if (tabKey == key) return it }
        val out = arrayOfNulls<Bitmap>(14)
        for (tab in 0 until 14) {
            if (tab == 7) continue
            val sprite = ifaces.sideIcons.getOrNull(if (tab < 7) tab else tab - 1) ?: continue
            if (sprite.wi <= 0 || sprite.hi <= 0) continue
            out[tab] = loop.withPix2d {
                // The pack stores each sprite cropped to its content box; draw
                // it onto the full original canvas at its offset so the icon
                // keeps its margins and never clips.
                val cw = maxOf(sprite.xof + sprite.wi, sprite.owi, 1)
                val ch = maxOf(sprite.yof + sprite.hi, sprite.ohi, 1)
                val buf = IntArray(cw * ch)
                Pix2D.setPixels(buf, cw, ch)
                sprite.plotSprite(0, 0)
                stampAlpha(buf)
                val raw = Bitmap.createBitmap(buf, cw, ch, Bitmap.Config.ARGB_8888)
                liftLuminance(raw)
            }
        }
        tabIcons = out
        tabKey = key
        return out
    }

    /**
     * The active tab panel (or side modal) rendered at native size with the
     * `invback` background, cached per (panel, revision). Null when no panel
     * is open. [revision] is [InterfaceState.revision] (bumped per packet).
     */
    fun panel(loop: GameLoop, revision: Int): Bitmap? {
        val st = loop.ifaces ?: return null
        val root = loop.panelContentRoot() ?: run { panel = null; return null }
        val w = root.width.coerceIn(1, 1024)
        val h = root.height.coerceIn(1, 1024)
        val key = root.id.toLong() * 1_000_003L + revision.toLong() * 17L + w * 4096L + h
        panel?.let {
            if (panelKey == key && !it.isRecycled) {
                // Missing icons are (mostly) models still streaming in; drop
                // the cached bitmap so the next frames redraw, throttled and
                // capped so a genuinely broken item cannot thrash the GPU.
                if (InterfaceRenderer.pendingIconRetry) {
                    InterfaceRenderer.pendingIconRetry = false
                    val now = System.currentTimeMillis()
                    if (iconRetry < 40 && now - iconRetryAt > 350L) {
                        iconRetry++
                        iconRetryAt = now
                    } else {
                        return it
                    }
                } else {
                    return it
                }
            }
        }
        if (panelKey != key) iconRetry = 0
        val bm = loop.withPix2d {
            val buf = IntArray(w * h) { DOCK_BG }
            Pix2D.setPixels(buf, w, h)
            // TS drawSide(): the invback plate is the backdrop for EVERY side
            // tab, painted first at the area origin. (The old `bg.wi >= w`
            // guard never passed — the plate is ~253 wide, the buffer is the
            // 512-wide toplevel — which left only the icons to crop, bug #15.)
            st.invBack?.plotSprite(0, 0)
            InterfaceRenderer.contrastBoost = true
            try {
                InterfaceRenderer.drawInterface(st, root, 0, 0, 0, revision and 0x7fff)
            } finally {
                InterfaceRenderer.contrastBoost = false
            }
            // Root layers span the whole 512x334 screen; crop to the pixels the
            // interface actually painted so the dock blit FILLS with the panel
            // instead of a tiny inset (bbox of non-background pixels).
            var minX = w; var maxX = -1; var minY = h; var maxY = -1
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    if (buf[row + x] != DOCK_BG) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            if (maxX < 0 || maxY < 0) {
                panelOffX = 0; panelOffY = 0
                stampAlpha(buf)
                return@withPix2d Bitmap.createBitmap(buf, w, h, Bitmap.Config.ARGB_8888)
            }
            panelOffX = minX
            panelOffY = minY
            val cw = maxX - minX + 1
            val ch = maxY - minY + 1
            val crop = IntArray(cw * ch)
            for (y in 0 until ch) {
                System.arraycopy(buf, (y + minY) * w + minX, crop, y * cw, cw)
            }
            stampAlpha(crop)
            Bitmap.createBitmap(crop, cw, ch, Bitmap.Config.ARGB_8888)
        }
        panel?.takeIf { it !== bm && !it.isRecycled }?.recycle()
        panel = bm
        panelKey = key
        return bm
    }

    /** Raw-interface offset of the cropped chat-modal bitmap (tap remapping). */
    var chatOffX = 0
        private set
    var chatOffY = 0
        private set

    private var chatBm: Bitmap? = null
    private var chatPix: IntArray? = null

    /**
     * The chat modal (character dialogue — NPC/player head + speech lines)
     * rendered on a TRANSPARENT background, cropped to its painted extent.
     * The shell composites it over the dock's chat box (user: "dialogue
     * should overlay on top of the chat box"), so unlike [panel] there is
     * no invback plate and no background fill — undrawn pixels stay 0 and
     * [stampAlpha] leaves them transparent.
     *
     * Re-rendered EVERY frame, never cached: a chat head's model arrives
     * over js5 on demand (loadModel fires the request, then returns null),
     * and that arrival bumps no interface revision — a revision-keyed
     * bitmap cache would pin the headless first frame until the next
     * dialog line (v0.31.17 shipped the heads "missing" exactly this way).
     * Cost is one 512x334 interface pass + bbox scan per frame, allocation
     * steady-state (reused crop buffer + Bitmap.setPixels).
     */
    fun chatModal(loop: GameLoop): Bitmap? {
        // v0.32.1: boost off — the plate under this crop is now the classic
        // KHAKI chat panel (light), so the data's own text colours read;
        // the boost only washes them out (it existed for the dark plate).
        val f = ChatModalRender.render(loop, 0, boost = false) ?: run {
            chatBm?.takeIf { !it.isRecycled }?.recycle()
            chatBm = null
            return null
        }
        // v0.32.7: crop the LOCKED window rect, not the painted bbox — a
        // content-driven crop resized and re-centred the dialogue per beat
        // (user: "the window bounces around a lot"). The bitmap is now a
        // constant size, so the shell's fit-scale and centring are constant.
        val cw = ChatModalRender.PLATE_W.coerceAtMost(f.w)
        val ch = ChatModalRender.PLATE_H.coerceAtMost(f.h)
        chatOffX = ChatModalRender.PLATE_X
        chatOffY = ChatModalRender.PLATE_Y
        val pix = chatPix?.takeIf { it.size == cw * ch } ?: IntArray(cw * ch).also { chatPix = it }
        for (y in 0 until ch) {
            System.arraycopy(f.buf, (y + chatOffY) * f.w + chatOffX, pix, y * cw, cw)
        }
        stampAlpha(pix)
        // v0.31.22 FIX (dialogue "flashes then goes black", user report):
        // Bitmap.createBitmap(int[], w, h, cfg) returns an IMMUTABLE bitmap on
        // this Android (13/Pixel 7) — the steady-state bm.setPixels() below
        // then threw IllegalStateException on EVERY frame, and the render
        // loop's per-frame catch meant the dialogue never composited at all
        // after the first frame (the "black window" the user saw). Allocate
        // a guaranteed-mutable bitmap and fill it via setPixels.
        val cur = chatBm
        var bm = if (cur == null || cur.isRecycled || cur.width != cw || cur.height != ch) {
            cur?.takeIf { !it.isRecycled }?.recycle()
            Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888).also { chatBm = it }
        } else {
            cur
        }
        try {
            bm.setPixels(pix, 0, cw, 0, 0, cw, ch)
        } catch (_: IllegalStateException) {
            // size/config hiccup: rebuild once instead of killing the frame
            if (!bm.isRecycled) bm.recycle()
            bm = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888).also { chatBm = it }
            bm.setPixels(pix, 0, cw, 0, 0, cw, ch)
        }
        return bm
    }

    /** Item icon for a quick-strip slot (cached); null for empty slots. */
    fun itemIcon(loop: GameLoop, objId: Int, count: Int): Bitmap? {
        val key = (objId.toLong() shl 24) or (count.toLong() and 0xffffffL)
        if (iconCache.containsKey(key)) return iconCache[key]
        val sprite = runCatching { loop.withPix2d { ObjType.getSprite(objId, count, 0) } }.getOrNull()
        val bm = sprite?.let {
            loop.withPix2d {
                val buf = IntArray(it.wi * it.hi)
                Pix2D.setPixels(buf, it.wi, it.hi)
                it.plotSprite(0, 0)
                // Pix32: 0 = transparent → keep alpha 0 there, opaque else
                for (i in buf.indices) {
                    if (buf[i] != 0) buf[i] = buf[i] or 0xff000000.toInt()
                }
                Bitmap.createBitmap(buf, it.wi, it.hi, Bitmap.Config.ARGB_8888)
            }
        }
        // null = model still on demand: cache only successes so the strip
        // re-asks (TS parity; a frozen null hid icons forever).
        if (bm != null) iconCache[key] = bm
        return bm
    }

    companion object {
    /**
     * The Pix2D sprite plots write 24-bit RGB with alpha 0 — stamp opaque
     * alpha so the bitmaps composite (0 stays the transparent marker).
     */
    private fun stampAlpha(buf: IntArray) {
        for (i in buf.indices) {
            val px = buf[i]
            if (px != 0 && (px ushr 24) == 0) {
                buf[i] = px or -0x1000000
            }
        }
    }

    /** Sprite sheets are dark; lift them so icons read on the dock plate. */
    private fun liftLuminance(src: android.graphics.Bitmap): android.graphics.Bitmap {
        val out = android.graphics.Bitmap.createBitmap(src.width, src.height, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val paint = android.graphics.Paint().apply {
            colorFilter = android.graphics.ColorMatrixColorFilter(
                android.graphics.ColorMatrix(
                    floatArrayOf(
                        1f, 0f, 0f, 0f, 52f,
                        0f, 1f, 0f, 0f, 44f,
                        0f, 0f, 1f, 0f, 30f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        src.recycle()
        return out
    }

        private const val DOCK_BG = 0xff362717.toInt() // dock plate brown
    }
}

