package rs.lostcity.client377.game.client

/**
 * Live camera orientation (plan K10 / phase 4): drag-to-orbit state shared
 * between the touch thread and the render thread. Engine units — yaw 0..2047
 * (`Pix3D.sinTable` domain, wraps), pitch 128..575 (the `World.resetVisCalc`
 * table domain: 15 bands starting at pitch+15, each 32 wide ⇒ max 576).
 *
 * Fields are `@Volatile`: touch events write on the main thread, the render
 * loop reads on [kotlinx.coroutines.Dispatchers.Default].
 */
class CameraState {
    @Volatile var yaw: Int = 0
    @Volatile var pitch: Int = MIN_PITCH

    /**
     * Apply a single-finger drag of ([dx], [dy]) view pixels: dragging right
     * orbits the view right (yaw decreases), dragging up raises the camera
     * (pitch increases) — the classic mobile drag-camera feel.
     */
    fun orbit(dx: Float, dy: Float) {
        yaw = ((yaw - (dx * YAW_PER_PX).toInt()) and 0x7ff)
        val p = pitch + (dy * PITCH_PER_PX).toInt()
        pitch = p.coerceIn(MIN_PITCH, MAX_PITCH)
    }

    companion object {
        const val MIN_PITCH = 128

        /** TS `camMaxPitch` for the follow camera (Client.ts 3375) is 383;
         *  the shell allows the full `resetVisCalc` table domain so a drag
         *  can put the camera nearly over the player (v0.31.1 request). */
        const val MAX_PITCH = 512

        /** Engine angle units per dragged pixel. */
        const val YAW_PER_PX = 2f
        const val PITCH_PER_PX = 1f
    }
}
