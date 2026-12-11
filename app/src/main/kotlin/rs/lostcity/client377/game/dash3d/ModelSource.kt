package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.datastruct.Linkable2

/**
 * Port of `dash3d/ModelSource.ts`: base for anything world-renderable
 * ([Model], [ClientLocAnim]). [minY] mirrors the shared baseLevel used by
 * the occlusion code; [getTempModel] resolves animation/multiloc variants.
 */
open class ModelSource : Linkable2() {
    var pointNormal: Array<PointNormal?>? = null
    var minY: Int = 1000

    /**
     * TS `ModelSource.worldRender`: resolve the frame-variant model
     * ([getTempModel]) and draw it, mirroring `minY` for occlusion tests.
     */
    open fun worldRender(
        yaw: Int,
        sinEyePitch: Int, cosEyePitch: Int,
        sinEyeYaw: Int, cosEyeYaw: Int,
        relativeX: Int, relativeY: Int, relativeZ: Int,
        typecode: Int,
    ) {
        val model = getTempModel() ?: return
        minY = model.minY
        model.worldRender(yaw, sinEyePitch, cosEyePitch, sinEyeYaw, cosEyeYaw, relativeX, relativeY, relativeZ, typecode)
    }

    open fun getTempModel(): Model? = null
}
