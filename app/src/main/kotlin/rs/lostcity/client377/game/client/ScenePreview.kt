package rs.lostcity.client377.game.client

import rs.lostcity.client377.game.dash3d.World

/**
 * One deterministic perspective frame of a built [World] into an ARGB8888
 * buffer, for the shell's on-device "scene preview". Mirrors the golden camera
 * in `scripts/capture-scene.ts` / [rs.lostcity.client377.game.client.SceneParityTest]
 * (eye at the map centre, classic 317 `pitch 128, yaw 0` tilt), so what the
 * phone draws is the exact renderer the parity test pins — except the live
 * build has loc models loaded, so those render too.
 *
 * Uses the process-wide `Pix2D.pixels` target (only one preview runs at a
 * time); returns the freshly rendered buffer.
 */
object ScenePreview {
    const val WIDTH = 512
    const val HEIGHT = 334

    private const val EYE_TILE = 52 // map centre (BuildArea.SIZE / 2)
    private const val EYE_HEIGHT = 50
    private const val MAX_LEVEL = 3
    private const val CAM_YAW = 0
    private const val CAM_PITCH = 128

    fun render(world: World, groundh: Array<Array<IntArray>>): IntArray {
        val renderer = WorldRenderer(WIDTH, HEIGHT)
        val camX = EYE_TILE * 128 + 64
        val camZ = EYE_TILE * 128 + 64
        val camY = groundh[0][EYE_TILE][EYE_TILE] - EYE_HEIGHT
        // copy: WorldRenderer.pixels is the shared target and reused next frame
        return renderer.render(world, camX, camY, camZ, MAX_LEVEL, CAM_YAW, CAM_PITCH).copyOf()
    }
}
