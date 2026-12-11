package rs.lostcity.client377.shell.fold

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hinge-avoidance viewport placement (plan §5.3 / phase 6), pinned against the
 * plan's test targets: Pixel 10 Fold inner screen (~2551x2800 px at 480dpi —
 * the exact density does not matter, only the geometry).
 */
class LayoutMathTest {

    private fun assertNoHingeOverlap(fit: FloatRect, hinge: FloatRect) {
        val ox = minOf(fit.right, hinge.right) - maxOf(fit.left, hinge.left)
        val oy = minOf(fit.bottom, hinge.bottom) - maxOf(fit.top, hinge.top)
        assertTrue("viewport overlaps hinge ($fit vs $hinge)", ox <= 0.01f || oy <= 0.01f)
    }

    @Test
    fun plainFitIsCenteredAndAspectCorrect() {
        val r = LayoutMath.fit(765, 503, 1080, 2000)
        val scale = 1080f / 765f
        assertEquals(0f, r.left, 0.01f)
        assertEquals(1080f, r.right, 0.01f)
        assertEquals((2000 - 503 * scale) / 2f, r.top, 0.01f)
        assertEquals(503 * scale, r.height, 0.01f)
    }

    @Test
    fun worldViewFillsWidthFlushTopOnPortrait() {
        // 512x334 world on a tall portrait panel: full width, flush to the top
        // edge, aspect exact; the rest is the dock (leftover bottom).
        val r = LayoutMath.worldView(512, 334, 1080, 2364, null)
        assertEquals(0f, r.left, 0.01f)
        assertEquals(0f, r.top, 0.01f)
        assertEquals(1080f, r.right, 0.01f)
        assertEquals(1080f * 334f / 512f, r.bottom, 0.5f)
        assertTrue("world leaves a dock band", r.bottom < 2364f)
        // aspect exactly preserved (no crop, no stretch)
        assertEquals(512f / 334f, r.width / r.height, 0.01f)
    }

    @Test
    fun worldViewFillsCanvasInLandscape() {
        // landscape canvas: the (landscape-shaped) world fills it entirely,
        // the dock collapses and chat overlays.
        val r = LayoutMath.worldView(832, 334, 2364, 1000, null)
        assertEquals(0f, r.left, 0.01f)
        assertEquals(0f, r.top, 0.01f)
        assertEquals(2364f, r.right, 0.01f)
        assertEquals(1000f, r.bottom, 0.01f)
    }

    @Test
    fun chooseViewportKeepsLegacySizeWhenUnchangedAspect() {
        // a canvas with the legacy aspect renders at exactly the legacy size
        val v = LayoutMath.chooseViewport(512, 334)
        assertEquals(512, v[0])
        assertEquals(334, v[1])
    }

    @Test
    fun chooseViewportGrowsFrustumHeightOnPortraitPhones() {
        // Pixel-class portrait: full legacy width, taller frustum, clamped
        // and quantized; the leftover becomes the dock band.
        val v = LayoutMath.chooseViewport(1080, 2364)
        assertEquals(512, v[0])
        assertTrue("frustum taller than legacy", v[1] > 334)
        assertTrue("clamped at 1.5x legacy", v[1] <= 501)
        assertEquals(0, v[1] % 64)
        // worldView places this frame at exactly w*vh/vw — full width, dock below
        val r = LayoutMath.worldView(v[0], v[1], 1080, 2364, null)
        assertEquals(1080f, r.width, 0.01f)
        assertEquals(1080f * v[1] / v[0], r.bottom, 0.5f)
    }

    @Test
    fun chooseViewportGrowsWidthInLandscape() {
        val v = LayoutMath.chooseViewport(2364, 1000)
        assertTrue("wider frustum", v[0] > 512)
        assertTrue(v[0] <= 1024)
        assertEquals(334, v[1])
    }

    @Test
    fun wideLayoutCoversLandscapeAndFoldOpen() {
        // v0.31.27: landscape AND open-folding-phone aspect (≈0.8) both get
        // the split-dock layout; a portrait phone (0.46) does not.
        assertTrue(LayoutMath.isWideLayout(2364, 1000))
        assertTrue(LayoutMath.isWideLayout(1792, 2208)) // Pixel Fold inner
        assertTrue(!LayoutMath.isWideLayout(1080, 2364))
        assertTrue(!LayoutMath.isWideLayout(0, 100))
    }

    @Test
    fun chooseViewportFoldOpenGrowsHeightToAspect() {
        // fold-open square-ish canvas: legacy width kept, frustum grows DOWN
        // to the canvas aspect (world fills, no giant dock band)
        val v = LayoutMath.chooseViewport(1792, 2208)
        assertEquals(512, v[0])
        assertTrue("taller than legacy", v[1] > 334)
        assertTrue("capped at 2x legacy", v[1] <= 668)
        assertEquals(0, v[1] % 64)
        val r = LayoutMath.worldView(v[0], v[1], 1792, 2208, null)
        assertEquals(1792f, r.width, 0.01f)
        assertEquals(2208f, r.bottom, 0.01f) // full bleed
    }

    @Test
    fun foldOpenViewportIsStableUnderHingeJitter() {
        val a = LayoutMath.chooseViewport(1792, 2208)
        val b = LayoutMath.chooseViewport(1788, 2200)
        assertArrayEquals(a, b)
    }

    @Test
    fun chooseViewportIsStableUnderSmallSurfaceChanges() {
        // fold-hinge / split-screen resize must not thrash the vis table:
        // nearby sizes quantize to the same viewport
        val a = LayoutMath.chooseViewport(1080, 2364)
        val b = LayoutMath.chooseViewport(1076, 2350)
        assertArrayEquals(a, b)
    }

    @Test
    fun worldViewAvoidsHingeLikeFit() {
        val hinge = FloatRect(0f, 1400f, 2551f, 1460f)
        val r = LayoutMath.worldView(512, 334, 2551, 2800, hinge)
        assertNoHingeOverlap(r, hinge)
    }

    @Test
    fun noHingeBehavesLikePlainFit() {
        assertEquals(
            LayoutMath.fit(765, 503, 1080, 2000),
            LayoutMath.fitAvoidingHinge(765, 503, 1080, 2000, null),
        )
    }

    @Test
    fun verticalHingePicksLargerSidePane() {
        // book posture: 100px-wide crease a little left of centre on the fold's
        // inner screen — the right pane is larger, so the view lives there
        val hinge = FloatRect(1180f, 0f, 1280f, 2800f)
        val r = LayoutMath.fitAvoidingHinge(765, 503, 2551, 2800, hinge)
        assertNoHingeOverlap(r, hinge)
        assertTrue("expected right of the hinge, got $r", r.left >= hinge.right - 0.01f)
        // aspect preserved
        assertEquals(765f / 503f, r.width / r.height, 0.01f)
    }

    @Test
    fun horizontalHingePicksLargerTopOrBottomPane() {
        // tabletop posture: full-width crease band near the bottom — view on top
        val hinge = FloatRect(0f, 2200f, 2551f, 2320f)
        val r = LayoutMath.fitAvoidingHinge(765, 503, 2551, 2800, hinge)
        assertNoHingeOverlap(r, hinge)
        assertTrue("expected above the hinge, got $r", r.bottom <= hinge.top + 0.01f)
        assertEquals(765f / 503f, r.width / r.height, 0.01f)
    }

    @Test
    fun fitStaysOnCanvasWithEdgeHinge() {
        val hinge = FloatRect(0f, 900f, 60f, 1900f) // crease at the left edge
        val r = LayoutMath.fitAvoidingHinge(765, 503, 1080, 2000, hinge)
        assertNoHingeOverlap(r, hinge)
        assertTrue(r.left >= -0.01f && r.top >= -0.01f)
        assertTrue(r.right <= 1080.01f && r.bottom <= 2000.01f)
    }

    @Test
    fun degenerateInputsDontCrash() {
        // hinge across the whole canvas falls back to the plain fit
        val full = FloatRect(0f, 0f, 1080f, 2000f)
        assertEquals(
            LayoutMath.fit(765, 503, 1080, 2000),
            LayoutMath.fitAvoidingHinge(765, 503, 1080, 2000, full),
        )
        assertEquals(FloatRect(0f, 0f, 0f, 0f), LayoutMath.fit(0, 503, 1080, 2000))
        assertEquals(FloatRect(0f, 0f, 0f, 0f), LayoutMath.fit(765, 503, 0, 0))
    }
}
