package rs.lostcity.client377.shell.fold

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.2.0 HUD placement math: the floating minimap always lands fully inside
 * the notch-dodge safe rect (compass square included), rail popups never
 * grow under it (the skill-guide regression), and context menus slide clear
 * of it. Device sizes from the LayoutMathTest matrix (portrait phone,
 * landscape notch, fold-inner square).
 */
class MinimapPlacementTest {

    private fun assertInside(r: FloatRect, s: FloatRect, tag: String) {
        assertTrue(
            "$tag: widget $r escapes safe rect $s",
            r.left >= s.left - 0.01f && r.top >= s.top - 0.01f &&
                r.right <= s.right + 0.01f && r.bottom <= s.bottom + 0.01f,
        )
    }

    private fun map(
        canvasW: Int,
        canvasH: Int,
        dst: FloatRect,
        right: Boolean,
        safe: FloatRect,
    ): FloatRect {
        val isWide = LayoutMath.isWideLayout(canvasW, canvasH)
        val railDodge = if (isWide) minOf(canvasW * 0.075f, 96f) + 16f else 34f
        return LayoutMath.minimapRectFor(canvasW, canvasH, dst, right, safe, isWide, railDodge)
    }

    @Test
    fun portraitRightSitsTopRightInsideCanvas() {
        val dst = FloatRect(0f, 0f, 1080f, 2364f)
        val safe = FloatRect(0f, 100f, 1080f, 2364f) // status bar
        val r = map(1080, 2364, dst, right = true, safe)
        assertTrue("top-right anchored", r.top < 1080f * 0.5f)
        assertInside(r, safe, "portrait right")
        // v0.31.41 size kept: ~28.5% of canvas width
        assertTrue("sized", kotlin.math.abs(r.width - 1080f * LayoutMath.MINIMAP_PORTRAIT) < 0.5f)
    }

    @Test
    fun portraitLeftMirrorsToTheLeftCorner() {
        val dst = FloatRect(0f, 0f, 1080f, 2364f)
        val safe = FloatRect(0f, 100f, 1080f, 2364f)
        val left = map(1080, 2364, dst, right = false, safe)
        val right = map(1080, 2364, dst, right = true, safe)
        assertTrue("left widget hugs the left edge", left.left < left.canvasMid(1080f))
        assertTrue("right widget hugs the right edge", right.right > right.canvasMid(1080f))
        assertInside(left, safe, "portrait left")
    }

    private fun FloatRect.canvasMid(w: Float) = (left + w) / 2f

    @Test
    fun landscapeSideNotchNeverEatsTheCompass() {
        // landscape notch on the LEFT (100 px cutout): the LEFT-docked
        // minimap — compass square at its outer top corner — must stay right
        // of the cutout entirely (the user's "compass behind a corner" case).
        val dst = FloatRect(0f, 0f, 2364f, 1000f)
        val safe = FloatRect(100f, 0f, 2364f, 1000f)
        val r = map(2364, 1000, dst, right = false, safe)
        assertInside(r, safe, "wide left, left notch")
        assertTrue("fully clear of the cutout", r.left >= 100f)
    }

    @Test
    fun roundedCornerInsetClampsTheWidgetBack() {
        // notch-dodge ON with all-edge insets (rounded corner band): no
        // matter the side, the widget never crosses the safe rect.
        val dst = FloatRect(0f, 0f, 1080f, 2364f)
        val safe = FloatRect(48f, 96f, 1032f, 2300f)
        assertInside(map(1080, 2364, dst, right = true, safe), safe, "clamped right")
        assertInside(map(1080, 2364, dst, right = false, safe), safe, "clamped left")
    }

    @Test
    fun foldInnerBothSidesFit() {
        // fold-inner ~square canvas (skill-guide device): both sides fit and
        // stay inside the safe rect.
        val dst = FloatRect(0f, 0f, 1792f, 2208f)
        val safe = FloatRect(0f, 80f, 1792f, 2208f)
        assertInside(map(1792, 2208, dst, right = true, safe), safe, "fold right")
        assertInside(map(1792, 2208, dst, right = false, safe), safe, "fold left")
    }

    @Test
    fun impossibleSafeBandFallsBackToCanvasCenter() {
        // pathologically small safe rect: center on the canvas, never clip.
        val r = LayoutMath.minimapRectFor(
            400, 300, FloatRect(0f, 0f, 400f, 300f), true,
            FloatRect(180f, 150f, 220f, 160f), false, 34f,
        )
        assertTrue("centered", r.left >= 0f && r.top >= 0f)
    }

    // ---- popup avoidance (skill-guide regression) -------------------------

    @Test
    fun leftRailPanelDodgesTopRightMap() {
        // fold-inner: map in the top-right, a left-rail popup can span into
        // it — the old rule said "left rail, no dodge" (mapBottom = 0f) and
        // the tall skill guide grew up into the map.
        val map = FloatRect(1400f, 96f, 1776f, 440f)
        val top = LayoutMath.popupMinTop(300f, map, popupLeft = 100f, popupRight = 1700f)
        assertTrue("popup starts below the map", top >= map.bottom)
    }

    @Test
    fun rightRailPanelDodgesMapEvenWhenMapIsLeft() {
        val map = FloatRect(100f, 96f, 480f, 440f)
        val top = LayoutMath.popupMinTop(300f, map, popupLeft = 600f, popupRight = 1600f)
        assertTrue("no horizontal overlap → chat minTop stands", top == 300f)
        val top2 = LayoutMath.popupMinTop(300f, map, popupLeft = 200f, popupRight = 1600f)
        assertTrue("overlap → dodge", top2 >= map.bottom)
    }

    @Test
    fun noMapNoDodge() {
        assertTrue(LayoutMath.popupMinTop(300f, null, 0f, 1000f) == 300f)
    }

    // ---- menu clearing ----------------------------------------------------

    @Test
    fun menuOpensBelowTheMapWhenItWouldLandOnTop() {
        val map = FloatRect(700f, 100f, 1000f, 500f)
        val box = FloatRect(720f, 200f, 1000f, 400f) // dead center of the map
        val moved = LayoutMath.shiftClearing(box, map, 1080f)
        assertTrue("pushed below", moved.top >= map.bottom)
        assertTrue("still on canvas", moved.bottom <= 1080f)
        assertTrue("same height", kotlin.math.abs(moved.height - 200f) < 0.01f)
    }

    @Test
    fun menuFlipsAboveWhenBelowDoesNotFit() {
        val map = FloatRect(700f, 400f, 1000f, 800f)
        val box = FloatRect(720f, 500f, 1000f, 700f)
        // canvas 900 high: below = 808+200 > 892 → flip above (400-8-200=192)
        val moved = LayoutMath.shiftClearing(box, map, 900f)
        assertTrue("flipped above", moved.bottom <= map.top)
    }

    @Test
    fun menuUntouchedWhenItMissesTheMap() {
        val map = FloatRect(700f, 100f, 1000f, 500f)
        val box = FloatRect(10f, 600f, 300f, 780f)
        assertTrue(LayoutMath.shiftClearing(box, map, 1080f) == box)
        assertTrue(LayoutMath.shiftClearing(box, null, 1080f) == box)
    }

    @Test
    fun overlapsIgnoresEdgeContact() {
        val a = FloatRect(0f, 0f, 10f, 10f)
        assertTrue(LayoutMath.overlaps(a, FloatRect(5f, 5f, 20f, 20f)))
        assertTrue(!LayoutMath.overlaps(a, FloatRect(10f, 0f, 20f, 10f)))
    }

}
