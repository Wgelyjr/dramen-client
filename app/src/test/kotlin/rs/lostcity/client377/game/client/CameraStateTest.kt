package rs.lostcity.client377.game.client

import org.junit.Assert.assertEquals
import org.junit.Test

/** Drag-to-orbit camera math (plan K10) — pure JVM, no device needed. */
class CameraStateTest {

    @Test
    fun dragRightOrbitsViewRight() {
        val cam = CameraState()
        cam.orbit(50f, 0f)
        assertEquals((2048 - (50 * CameraState.YAW_PER_PX).toInt()) and 0x7ff, cam.yaw)
    }

    @Test
    fun yawWraps() {
        val cam = CameraState()
        // two 1280-unit (227°) turns: 2560 mod 2048 = 512
        cam.orbit(-640f, 0f)
        cam.orbit(-640f, 0f)
        assertEquals(2560 and 0x7ff, cam.yaw)
        // two 1024-unit left drags = one full turn, but wrap is mod 2048 throughout
        cam.yaw = 0
        cam.orbit(-512f, 0f) // 512 px × 2 units/px = 1024 units
        assertEquals(1024, cam.yaw)
        cam.orbit(-512f, 0f)
        assertEquals(0, cam.yaw)
    }

    @Test
    fun dragUpRaisesCameraWithinLimits() {
        val cam = CameraState()
        assertEquals(CameraState.MIN_PITCH, cam.pitch)
        cam.orbit(0f, 100f)
        assertEquals(CameraState.MIN_PITCH + 100, cam.pitch)
        cam.orbit(0f, 10_000f)
        assertEquals(CameraState.MAX_PITCH, cam.pitch)
        cam.orbit(0f, -10_000f)
        assertEquals(CameraState.MIN_PITCH, cam.pitch)
    }
}
