package rs.lostcity.client377.game.client

import rs.lostcity.client377.game.dash3d.Pix3D
import rs.lostcity.client377.game.dash3d.World
import rs.lostcity.client377.game.graphics.Pix2D

/**
 * Reusable perspective scene renderer (plan K2 / phase 4): prepares the shared
 * `Pix2D` target + the `World` visibility table **once**, then draws arbitrary
 * frames (camera yaw/pitch/eye) cheaply with [render]. The one-time
 * [World.resetVisCalc] fills the whole (pitch, yaw, tile) table, so switching
 * camera angles between frames costs only a `cls` + `renderAll` — what a live
 * game loop needs.
 *
 * Backed by the process-wide `Pix2D.pixels`; keep one active renderer per
 * viewport (the client has a single game surface).
 */
class WorldRenderer(
    val width: Int,
    val height: Int,
    /**
     * False builds the pixels buffer + visibility table without touching the
     * process-wide `Pix2D`/`Pix3D`/`World` state, so a new viewport size can
     * be prepared on a background thread while frames keep rendering with
     * the current renderer (v0.31.5). [render] rebinds everything per frame.
     */
    bindGlobals: Boolean = true,
) {
    val pixels: IntArray = IntArray(width * height)

    /** The visibility table built for this size (cache payload). */
    val visTable: ByteArray

    init {
        val distance = IntArray(15)
        for (x in 0 until 15) {
            val angle = x * 32 + 128 + 15
            val offset = angle * 3 + 600
            val sin = Pix3D.sinTable[angle]
            distance[x] = (offset * sin) shr 16
        }
        if (bindGlobals) {
            Pix2D.setPixels(pixels, width, height)
            Pix3D.setRenderClipping()
            World.resetVisCalc(distance, 500, 800, width, height)
            visTable = World.visBackingSnapshot()
        } else {
            visTable = World.buildVisTable(distance, 500, 800, width, height)
        }
    }

    /** One frame from an explicit eye; returns the shared [pixels] buffer. */
    fun render(
        world: World,
        camX: Int, camY: Int, camZ: Int,
        maxLevel: Int, camYaw: Int, camPitch: Int,
        pre: (() -> Unit)? = null,
    ): IntArray {
        // `Pix2D.pixels` is a process-global and several draw paths re-point it
        // (login title `Pix32`s, the overlay arrow pass drawing into its frame
        // copy). Without rebinding here every later frame would render into
        // whoever claimed the global last while this renderer returned its own
        // stale buffer — the frozen/two-tone canvas. TS re-selects the drawing
        // area per pass in `mainredraw` for the same reason.
        Pix2D.setPixels(pixels, width, height)
        Pix3D.setRenderClipping()
        Pix2D.cls()
        pre?.invoke() // entity scene-injection runs after ground-bake bookkeeping, before draw
        world.renderAll(camX, camY, camZ, maxLevel, camYaw and 0x7ff, camPitch)
        return pixels
    }
}
