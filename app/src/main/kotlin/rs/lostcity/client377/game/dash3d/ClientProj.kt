package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.config.SpotType
import kotlin.math.atan2
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Port of `dash3d/ClientProj.ts`: a flying spell/graphic projectile between
 * two points, arcs with the config angle, target-tracks entities.
 */
@Suppress("MagicNumber")
class ClientProj(
    val spotanim: SpotType,
    val level: Int,
    val srcX: Int,
    val h1: Double,
    val srcZ: Int,
    val t1: Int,
    val t2: Int,
    val angle: Int,
    val startpos: Int,
    val target: Int,
    val h2: Int,
) : ModelSource() {

    var mobile: Boolean = false
    var x: Double = 0.0
    var z: Double = 0.0
    var y: Double = 0.0
    var velocityX: Double = 0.0
    var velocityZ: Double = 0.0
    var velocity: Double = 0.0
    var velocityY: Double = 0.0
    var accelerationY: Double = 0.0
    var yaw: Int = 0
    var pitch: Int = 0
    var animFrame: Int = 0
    var animCycle: Double = 0.0

    fun setTarget(dstX: Int, dstY: Double, dstZ: Int, cycle: Int) {
        if (!mobile) {
            val dx = dstX - srcX
            val dz = dstZ - srcZ
            val d = sqrt((dx * dx + dz * dz).toDouble())

            x = srcX + dx * startpos / d
            z = srcZ + dz * startpos / d
            y = h1
        }

        val dt = (t2 + 1 - cycle).toDouble()
        velocityX = (dstX - x) / dt
        velocityZ = (dstZ - z) / dt
        velocity = sqrt(velocityX * velocityX + velocityZ * velocityZ)
        if (!mobile) {
            velocityY = -velocity * tan(angle * 0.02454369)
        }
        accelerationY = (dstY - y - velocityY * dt) * 2.0 / (dt * dt)
    }

    fun move(delta: Double) {
        mobile = true
        x += velocityX * delta
        z += velocityZ * delta
        y += velocityY * delta + accelerationY * 0.5 * delta * delta
        velocityY += accelerationY * delta
        yaw = ((atan2(velocityX, velocityZ) * 325.949).toInt() + 1024) and 0x7ff
        pitch = (atan2(velocityY, velocity) * 325.949).toInt() and 0x7ff

        val seq = spotanim.seq
        if (seq != null) {
            animCycle += delta

            while (animCycle > seq.getDelay(animFrame)) {
                animCycle -= seq.getDelay(animFrame).toDouble() + 1
                animFrame++
                if (animFrame >= seq.numFrames) {
                    animFrame = 0
                }
            }
        }
    }

    override fun getTempModel(): Model? {
        val spotModel = spotanim.getTempModel2() ?: return null

        var frame = -1
        val frames = spotanim.seq?.frames
        if (spotanim.seq != null && frames != null) {
            frame = frames[animFrame].toInt()
        }

        val model = Model.copyForAnim(spotModel, true, AnimFrame.animateTransparencies(frame), false)

        if (frame != -1) {
            model.prepareAnim()
            model.animate(frame)
            model.labelFaces = null
            model.labelVertices = null
        }

        if (spotanim.resizeh != 128 || spotanim.resizev != 128) {
            model.resize(spotanim.resizeh, spotanim.resizev, spotanim.resizeh)
        }

        model.rotateXAxis(pitch)
        model.calculateNormals(64 + spotanim.ambient, 850 + spotanim.contrast, -30, -50, -30, true)
        return model
    }
}
