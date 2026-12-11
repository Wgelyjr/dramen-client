package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.config.SpotType

/**
 * Port of `dash3d/MapSpotAnim.ts`: a ground spot animation (fire, portal,
 * smoke) ticking its sequence once; unlinks when the sequence loops.
 */
class MapSpotAnim(
    id: Int,
    val level: Int,
    val x: Int,
    val z: Int,
    val y: Int,
    cycle: Int,
    delay: Int,
) : ModelSource() {

    val type: SpotType = SpotType.list[id]
    val startCycle: Int = cycle + delay

    var animComplete: Boolean = false
    var animFrame: Int = 0
    var animCycle: Double = 0.0

    fun update(delta: Double) {
        val seq = type.seq ?: return

        animCycle += delta
        while (animCycle > seq.getDelay(animFrame)) {
            animCycle -= seq.getDelay(animFrame).toDouble() + 1
            animFrame++

            if (animFrame >= seq.numFrames) {
                animFrame = 0
                animComplete = true
            }
        }
    }

    override fun getTempModel(): Model? {
        val tmp = type.getTempModel2() ?: return null

        var frame = -1
        val frames = type.seq?.frames
        if (type.seq != null && frames != null) {
            frame = frames[animFrame].toInt()
        }

        val model = Model.copyForAnim(tmp, true, AnimFrame.animateTransparencies(frame), false)

        if (!animComplete) {
            model.prepareAnim()
            model.animate(frame)
            model.labelFaces = null
            model.labelVertices = null
        }

        if (type.resizeh != 128 || type.resizev != 128) {
            model.resize(type.resizeh, type.resizev, type.resizeh)
        }

        if (type.angle != 0) {
            when (type.angle) {
                90 -> model.rotate90()
                180 -> {
                    model.rotate90()
                    model.rotate90()
                }
                270 -> {
                    model.rotate90()
                    model.rotate90()
                    model.rotate90()
                }
            }
        }

        model.calculateNormals(64 + type.ambient, 850 + type.contrast, -30, -50, -30, true)
        return model
    }
}
