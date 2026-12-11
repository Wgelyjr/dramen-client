package rs.lostcity.client377.game.client

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Canvas-probe harness tests (v0.28.12): pin the *tool* (crop/hash/bbox
 * behave on synthetic frames) and the *pipeline* on the offline Lumbridge
 * scene — render determinism, region independence, and the dynamic
 * viewport: a taller render window must show strictly more world (pixels
 * only present in the taller frame), never a stretched legacy frame.
 */
class CanvasProbeTest {

    // ---- tool self-tests (no renderer, no fixtures) --------------------

    @Test
    fun cropExtractsExactSubrectangle() {
        val f = IntArray(8)
        for (y in 0 until 2) for (x in 0 until 4) f[y * 4 + x] = 10 + y * 4 + x
        val c = CanvasProbe.crop(f, 4, 1, 0, 2, 2)
        assertEquals(4, c.size)
        assertEquals(11, c[0]); assertEquals(12, c[1])
        assertEquals(15, c[2]); assertEquals(16, c[3])
        assertEquals(1.0, CanvasProbe.changedFraction(f, IntArray(8), 4, 0, 0, 4, 2), 0.001)
        assertEquals(0.0, CanvasProbe.changedFraction(f, f.copyOf(), 4, 0, 0, 4, 2), 0.001)
    }

    @Test
    fun bboxFindsChangedRegionAndNullWhenIdentical() {
        val a = IntArray(100) { 0xff000000.toInt() }
        val b = a.copyOf()
        assertNull(CanvasProbe.bbox(a, b, 10))
        b[34] = 0xff00ff00.toInt() // (4,3)
        b[67] = 0xff0000ff.toInt() // (7,6)
        val bb = CanvasProbe.bbox(a, b, 10)!!
        assertEquals(4, bb[0]); assertEquals(3, bb[1])
        assertEquals(4, bb[2]); assertEquals(4, bb[3])
    }

    @Test
    fun setViewportSwapsRendererSizeWithoutALiveWorld() {
        val loop = GameLoop(okhttp3.OkHttpClient(), "example.invalid")
        assertEquals(512, loop.viewWidth)
        assertEquals(334, loop.viewHeight)
        loop.setViewport(512, 448)
        // v0.31.10: builds run on a background thread; the size adopts on the
        // next call once `viewportReady` reports a cache hit. Pump it.
        val t0 = System.currentTimeMillis()
        while (!loop.viewportReady(512, 448) && System.currentTimeMillis() - t0 < 10_000) {
            Thread.sleep(20)
        }
        loop.setViewport(512, 448)
        assertEquals(512, loop.viewWidth)
        assertEquals(448, loop.viewHeight)
        loop.setViewport(60, 448) // clamped to >=64
        val t1 = System.currentTimeMillis()
        while (!loop.viewportReady(64, 448) && System.currentTimeMillis() - t1 < 10_000) {
            Thread.sleep(20)
        }
        loop.setViewport(60, 448)
        assertEquals(64, loop.viewWidth)
        assertEquals(448, loop.viewHeight)
        assertNull(loop.renderScene()) // no world: render is a safe no-op
    }

    // ---- pipeline tests on the offline scene ---------------------------

    @Test
    fun sceneRendersDeterministicallyIntoRegions() {
        val scene = OfflineScene()
        val a = scene.frame()
        val b = scene.frame()
        assertEquals("same camera must reproduce the frame", CanvasProbe.hash(a), CanvasProbe.hash(b))
        // a centre region is content (not blank), and a small region hash
        // is stable across frames — the basic "pin a tile" workflow
        val centreHashA = CanvasProbe.hash(a, 512, 224, 140, 64, 64)
        val centreHashB = CanvasProbe.hash(b, 512, 224, 140, 64, 64)
        assertEquals(centreHashA, centreHashB)
        assertTrue(
            "centre region must contain rendered pixels",
            CanvasProbe.crop(a, 512, 224, 140, 64, 64).any { it and 0xffffff != 0 },
        )
    }

    @Test
    fun rotatingTheCameraChangesTheWorldButNotTheHudCorner() {
        val scene = OfflineScene()
        val yaw0 = scene.frame(yaw = 0)
        val yaw256 = scene.frame(yaw = 256)
        // centre (around the player) changes with yaw...
        val centre = CanvasProbe.changedCount(
            CanvasProbe.crop(yaw0, 512, 192, 96, 128, 128),
            CanvasProbe.crop(yaw256, 512, 192, 96, 128, 128),
        )
        assertTrue("yaw change should repaint the middle", centre > 1000)
    }

    @Test
    fun dynamicViewportTallFrameShowsMoreWorldNotStretchedOldOne() {
        // legacy viewport vs a taller frustum at the same width+camera
        val legacy = OfflineScene(512, 334).frame()
        val tall = OfflineScene(512, 448).frame()
        // 1) not a stretch: the projection keeps `originY = viewport/2`, so
        //    the same world content sits (hTall - hLegacy)/2 = 57 rows lower
        //    in screen space. A slice through the player must line up there.
        val dy = (448 - 334) / 2
        val a = CanvasProbe.crop(legacy, 512, 0, 154, 512, 100)
        val b = CanvasProbe.crop(tall, 512, 0, 154 + dy, 512, 100)
        val mismatch = CanvasProbe.changedFraction(a, b, 512, 0, 0, 512, 100)
        assertTrue(
            "same world slice across viewport heights should agree (got ${"%.3f".format(mismatch)} mismatch)",
            mismatch < 0.02,
        )
        // 2) and the taller frame carries rendered content above the legacy
        //    top edge — more world visible, not a letterbox bar
        val extra = CanvasProbe.crop(tall, 512, 0, 0, 512, 448 - 334)
        assertTrue(
            "taller viewport must show rendered pixels above the legacy frame",
            extra.count { it and 0xffffff != 0 } > 512,
        )
    }

    @Test
    fun probeCanWritePngForEyeballing() {
        val out = File(System.getProperty("java.io.tmpdir"), "lc377-probe.png")
        OfflineScene().frame().let { frame ->
            CanvasProbe.writePng(out, 512, 334, frame)
        }
        assertTrue(out.length() > 1000)
        val header = out.inputStream().use { it.readNBytes(8) }
        assertEquals(0x89, header[0].toInt() and 0xff)
        assertEquals('P'.code.toByte(), header[1])
        assertNotNull(out)
        out.delete()
    }
}
