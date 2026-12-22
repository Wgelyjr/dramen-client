package rs.lostcity.client377.shell.fold

import android.graphics.Rect

/**
 * Framework-free viewport placement (plan §5.3 / phase 6): letterbox a fixed
 * aspect source into a canvas, optionally avoiding a hinge band so no game UI
 * falls under the crease on a folded device. Pure math — unit-testable on the
 * JVM without a device or `android.graphics`.
 */
data class FloatRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val area: Float get() = if (width <= 0f || height <= 0f) 0f else width * height
}

object LayoutMath {

    /** Centered aspect-fit of [srcW]x[srcH] into a [canvasW]x[canvasH] canvas. */
    fun fit(srcW: Int, srcH: Int, canvasW: Int, canvasH: Int): FloatRect {
        if (srcW <= 0 || srcH <= 0 || canvasW <= 0 || canvasH <= 0) {
            return FloatRect(0f, 0f, 0f, 0f)
        }
        val scale = minOf(canvasW.toFloat() / srcW, canvasH.toFloat() / srcH)
        val dw = srcW * scale
        val dh = srcH * scale
        val left = (canvasW - dw) / 2f
        val top = (canvasH - dh) / 2f
        return FloatRect(left, top, left + dw, top + dh)
    }

    /**
     * Wide layout (v0.31.27, user spec for landscape/fold-open): any canvas
     * at least ~square gets the split-dock shell (floating rails, a
     * rail-anchored popup for the interface panel, chat overlaid top-left),
     * and the world fills the whole surface. An open foldable's inner screen
     * (~0.8 aspect) qualifies; a portrait phone (≤0.5) does not.
     */
    fun isWideLayout(canvasW: Int, canvasH: Int): Boolean =
        canvasW > 0 && canvasH > 0 && canvasW.toFloat() >= canvasH * 0.75f

    /**
     * Render viewport for a canvas (v0.28.12 dynamic viewport). The legacy
     * 512×334 ratio is only the **seed**: portrait canvases keep the width and
     * get a taller camera frustum (more world above the player, the leftover
     * bottom becomes the UI dock); wide canvases (v0.31.27) match the canvas
     * aspect around the legacy size — wide screens widen sideways, square-ish
     * (fold-open) screens grow downward — so the full-bleed blit stays
     * distortion-free. Widths are quantized so surface animations (split
     * resize, fold hinge) do not thrash the visibility table.
     */
    fun chooseViewport(
        canvasW: Int,
        canvasH: Int,
        legacyW: Int = 512,
        legacyH: Int = 334,
        step: Int = 64,
    ): IntArray {
        if (canvasW <= 0 || canvasH <= 0 || legacyW <= 0 || legacyH <= 0) {
            return intArrayOf(legacyW, legacyH)
        }
        if (isWideLayout(canvasW, canvasH)) {
            // wide: frustum aspect == canvas aspect, never smaller than the
            // legacy window on either axis, each axis capped at 2x legacy
            val canvasA = canvasW.toFloat() / canvasH
            return if (canvasA >= legacyW.toFloat() / legacyH) {
                // wider than legacy: keep the legacy height, widen sideways
                val w = (legacyH * canvasA).toInt()
                intArrayOf(roundToStep(w, step, legacyW, 2 * legacyW), legacyH)
            } else {
                // square-ish (landscape-narrow / fold-open): keep the legacy
                // width and grow the frustum down to the canvas aspect
                val h = (legacyW / canvasA).toInt()
                intArrayOf(legacyW, roundToStep(h, step, legacyH, 2 * legacyH))
            }
        }
        // portrait: keep the legacy width, give the frustum the screen's
        // own aspect (so the dock is exactly the leftover band), clamped
        // to 0.65x..1.5x the legacy height and quantized to [step].
        val h = (legacyW.toFloat() * canvasH / canvasW).toInt()
        return intArrayOf(legacyW, roundToStep(h, step, (legacyH * 0.65f).toInt(), (legacyH * 1.5f).toInt()))
    }

    private fun roundToStep(v: Int, step: Int, lo: Int, hi: Int): Int {
        val q = (v + step / 2) / step * step
        // clamp to the nearest grid point *inside* [lo, hi] so the result is
        // always a multiple of step (stable under resize jitter)
        val loQ = (lo + step - 1) / step * step
        val hiQ = hi / step * step
        return when {
            q < loQ -> loQ
            q > hiQ -> hiQ
            else -> q
        }
    }

    /**
     * World frame placement on the canvas (v0.28.12): portrait runs **full
     * width flush to the top edge**, the leftover bottom band is the UI dock;
     * landscape fills the canvas (the dock collapses, chat overlays). With a
     * hinge the legacy hinge-aware centered fit still wins — no game UI may
     * fall under the crease.
     */
    fun worldView(
        srcW: Int,
        srcH: Int,
        canvasW: Int,
        canvasH: Int,
        hinge: FloatRect?,
    ): FloatRect {
        if (hinge != null && hinge.area > 0f) {
            return fitAvoidingHinge(srcW, srcH, canvasW, canvasH, hinge)
        }
        if (canvasW <= 0 || canvasH <= 0 || srcW <= 0 || srcH <= 0) {
            return FloatRect(0f, 0f, 0f, 0f)
        }
        if (isWideLayout(canvasW, canvasH)) {
            // v0.31.27 wide layout: the world is full-bleed (no dock band);
            // the shell floats rails/chat/minimap over it. chooseViewport
            // matches the frustum to the canvas aspect, so the fill is
            // distortion-free. (Hinge devices keep the crease-avoiding fit
            // above — the classic dock path still drives them.)
            return FloatRect(0f, 0f, canvasW.toFloat(), canvasH.toFloat())
        }
        return if (canvasW >= canvasH) {
            // fill only when the frame is actually landscape-shaped (one frame
            // after a rotation the old portrait frame must not be stretched)
            val srcA = srcW.toFloat() / srcH
            val canvasA = canvasW.toFloat() / canvasH
            if (srcA >= canvasA / 1.25f) {
                FloatRect(0f, 0f, canvasW.toFloat(), canvasH.toFloat())
            } else {
                fit(srcW, srcH, canvasW, canvasH)
            }
        } else {
            val fillH = canvasW.toFloat() * srcH / srcW
            if (fillH in 1f..canvasH.toFloat()) {
                FloatRect(0f, 0f, canvasW.toFloat(), fillH)
            } else {
                fit(srcW, srcH, canvasW, canvasH)
            }
        }
    }

    /**
     * Aspect-fit of [srcW]x[srcH] that keeps clear of [hinge] (window/canvas
     * coords, or null on a flat device). The canvas is split into the two panes
     * the crease leaves; the source is fit inside the larger pane, so it never
     * overlaps the hinge band and stays fully on screen.
     */
    fun fitAvoidingHinge(
        srcW: Int,
        srcH: Int,
        canvasW: Int,
        canvasH: Int,
        hinge: FloatRect?,
    ): FloatRect {
        if (hinge == null || hinge.area <= 0f) {
            return fit(srcW, srcH, canvasW, canvasH)
        }
        val cw = canvasW.toFloat()
        val ch = canvasH.toFloat()
        val band = FloatRect(
            hinge.left.coerceIn(0f, cw),
            hinge.top.coerceIn(0f, ch),
            hinge.right.coerceIn(0f, cw),
            hinge.bottom.coerceIn(0f, ch),
        )
        // A thin VERTICAL band (tall, narrow) splits left/right; HORIZONTAL splits top/bottom.
        val splitVertically = band.height >= band.width
        val panes = if (splitVertically) {
            FloatRect(0f, 0f, band.left, ch) to FloatRect(band.right, 0f, cw, ch)
        } else {
            FloatRect(0f, 0f, cw, band.top) to FloatRect(0f, band.bottom, cw, ch)
        }
        val pane = if (panes.first.area >= panes.second.area) panes.first else panes.second
        if (pane.area <= 0f) {
            // Hinge spans the whole canvas (pathological): fall back to plain fit.
            return fit(srcW, srcH, canvasW, canvasH)
        }
        return fitWithin(srcW, srcH, pane)
    }

    // ---- v1.2.0 floating minimap + HUD placement --------------------------

    /** MiniMap frame aspect source (game/client/MiniMap.FRAME_W/H, 171×156). */
    const val MINIMAP_FRAME_W = 171f
    const val MINIMAP_FRAME_H = 156f

    /** Minimap width as a fraction of the canvas (slimmer on wide screens). */
    const val MINIMAP_WIDE = 0.21f
    const val MINIMAP_PORTRAIT = 0.285f

    /**
     * Placement rect for the floating minimap widget (v1.2.0): the scaled
     * 171×156 frame docked to the top corner of [side] inside the world
     * frame [dst], dodging the rails by [railDodge] and — decisively —
     * clamped FULLY inside the safe rect (canvas minus notch/bar insets, or
     * the plain canvas when notch-dodge is off) so neither the disc nor the
     * compass square riding the widget's outer top corner can hide behind a
     * rounded screen corner or the cutout, for either side.
     *
     * [safe] is expected inside [0..canvasW]x[0..canvasH]; when the widget
     * cannot fit the safe band it centers on the canvas instead of clipping.
     */
    fun minimapRectFor(
        canvasW: Int,
        canvasH: Int,
        dst: FloatRect,
        rightSide: Boolean,
        safe: FloatRect,
        isWide: Boolean,
        railDodge: Float,
    ): FloatRect {
        if (canvasW <= 0 || canvasH <= 0) return FloatRect(0f, 0f, 0f, 0f)
        val mw = canvasW * (if (isWide) MINIMAP_WIDE else MINIMAP_PORTRAIT)
        val mh = mw * MINIMAP_FRAME_H / MINIMAP_FRAME_W
        // Corner anchor (mirrored by side): hug the world frame, dodge the rail.
        var ox = if (rightSide) dst.right - mw - railDodge else dst.left + railDodge
        var oy = dst.top + 16f
        // Clamp fully inside the safe rect; center on the canvas if it cannot
        // fit (tiny windows) so nothing ever lands off-screen or notch-bound.
        ox = if (mw <= safe.width) {
            ox.coerceIn(safe.left + 4f, safe.right - mw - 4f)
        } else {
            (canvasW - mw) / 2f
        }
        oy = if (mh <= safe.height) {
            oy.coerceIn(safe.top + 4f, safe.bottom - mh - 4f)
        } else {
            (canvasH - mh) / 2f
        }
        return FloatRect(ox, oy, ox + mw, oy + mh)
    }

    /** True when two rects share area (shared-edge contact does NOT count). */
    fun overlaps(a: FloatRect, b: FloatRect): Boolean =
        a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    /**
     * Top edge a rail-anchored popup plate must start below so it never hides
     * under the floating minimap (v1.2.0 — replaces the old right-rail-only
     * `mapBottom` with its silent `coerceAtMost` caps that let tall panels
     * like the skill guide grow up into the map). Applies to EITHER side:
     * [popupLeft]/[popupRight] are the popup's horizontal span, and the map
     * only matters when that span can reach it.
     */
    fun popupMinTop(chatMinTop: Float, map: FloatRect?, popupLeft: Float, popupRight: Float): Float {
        if (map == null) return chatMinTop
        val xTouch = popupLeft < map.right && map.left < popupRight
        return if (xTouch) maxOf(chatMinTop, map.bottom + 12f) else chatMinTop
    }

    /**
     * Menu box nudged clear of an obstacle (the minimap): push fully below
     * it, else fully above, else leave (menus are short; moving is cheap).
     * The returned rect always fits within [0..canvasH] when possible.
     */
    fun shiftClearing(box: FloatRect, obstacle: FloatRect?, canvasH: Float): FloatRect {
        if (obstacle == null || !overlaps(box, obstacle)) return box
        val below = obstacle.bottom + 8f
        if (below + box.height <= canvasH - 8f) {
            return FloatRect(box.left, below, box.right, below + box.height)
        }
        val above = obstacle.top - 8f - box.height
        if (above >= 8f) {
            return FloatRect(box.left, above, box.right, obstacle.top - 8f)
        }
        return box
    }

    /** Aspect-fit of a source inside an arbitrary rect (centered within it). */
    fun fitWithin(srcW: Int, srcH: Int, bounds: FloatRect): FloatRect {
        if (srcW <= 0 || srcH <= 0 || bounds.area <= 0f) {
            return FloatRect(0f, 0f, 0f, 0f)
        }
        val scale = minOf(bounds.width / srcW, bounds.height / srcH)
        val dw = srcW * scale
        val dh = srcH * scale
        val left = bounds.left + (bounds.width - dw) / 2f
        val top = bounds.top + (bounds.height - dh) / 2f
        return FloatRect(left, top, left + dw, top + dh)
    }
}

/** [Rect] → [FloatRect] (the hinge bounds arrive as a framework `Rect`). */
fun Rect.toLayout(): FloatRect = FloatRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
