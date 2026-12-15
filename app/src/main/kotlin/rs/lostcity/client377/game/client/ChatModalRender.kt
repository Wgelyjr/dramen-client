package rs.lostcity.client377.game.client

import rs.lostcity.client377.game.config.ComponentType
import rs.lostcity.client377.game.config.IfType
import rs.lostcity.client377.game.graphics.Pix2D

/**
 * Pure-Kotlin core of the docked chat-modal (dialogue) render, shared by
 * the shell (`DockRenderer.chatModal` composites the result over the chat
 * box) and the live JVM probe (which cannot touch android.graphics).
 * Renders [GameLoop.chatRoot] on a TRANSPARENT buffer via the exact
 * `InterfaceRenderer.drawInterface` path the world pass uses, then reports
 * the painted bounding box so the caller can crop.
 */
object ChatModalRender {

    /**
     * v0.32.7: LOCKED dialogue window rect, in modal-logical (512x334)
     * coordinates. Every chat choice/speech interface (the multiN roots:
     * 139/2459/2469/2480/2492/8207/8219/13758/13768/13901/13960/14443 —
     * surveyed live) is 512x334 with its children union fitting
     * x 0..480, y 0..110. Cropping/anchoring to this constant instead of
     * the per-frame painted bbox stops the window resizing and re-centering
     * between dialogue beats (user: "the window bounces around a lot, and
     * the size of the window changes").
     */
    const val PLATE_X = 0
    const val PLATE_Y = 0
    const val PLATE_W = 480
    const val PLATE_H = 110

    /** Full render buffer plus the bbox of pixels the interface painted. */
    class Frame(
        val buf: IntArray,
        val w: Int,
        val h: Int,
        val minX: Int,
        val minY: Int,
        val maxX: Int,
        val maxY: Int,
    )

    /** Screen rect of [root]'s MODEL component (the chat head) — the same
     * childX/childY packing `drawInterface` uses — or null if none. */
    fun headRect(root: IfType): IntArray? {
        val kids = root.children ?: return null
        for (i in kids.indices) {
            val c = IfType.list.getOrNull(kids[i]) ?: continue
            if (c.type == ComponentType.TYPE_MODEL && (c.model1Type != 0 || c.model2Type != 0)) {
                val cx = (root.childX?.getOrNull(i) ?: 0) + c.x
                val cy = (root.childY?.getOrNull(i) ?: 0) + c.y
                return intArrayOf(cx, cy, c.width, c.height)
            }
        }
        return null
    }

    fun render(loop: GameLoop, cycle: Int, boost: Boolean): Frame? {
        val st = loop.ifaces ?: return null
        val root = loop.chatRoot() ?: return null
        val w = root.width.coerceIn(1, 1024)
        val h = root.height.coerceIn(1, 1024)
        return loop.withPix2d {
            val buf = IntArray(w * h)
            Pix2D.setPixels(buf, w, h)
            InterfaceRenderer.contrastBoost = boost
            try {
                InterfaceRenderer.drawInterface(st, root, 0, 0, 0, cycle)
            } finally {
                InterfaceRenderer.contrastBoost = false
            }
            var minX = w; var maxX = -1; var minY = h; var maxY = -1
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    if (buf[row + x] != 0) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            // Center horizontally on the modal's OWN midline: the speech
            // comps centre their text at w/2, so a painted-content bbox
            // (head at one edge) would skew the lines off-centre when the
            // crop is aspect-fit into the chat box (user: "text should be
            // centered in the dialogue box"). Pad to a symmetric crop.
            if (maxX >= 0 && maxY >= 0) {
                val cx = w / 2
                val half = maxOf(maxX - cx, cx - 1 - minX)
                minX = (cx - half).coerceAtLeast(0)
                maxX = (cx + half).coerceAtMost(w - 1)
            }
            if (maxX < 0 || maxY < 0) null else Frame(buf, w, h, minX, minY, maxX, maxY)
        }
    }
}
