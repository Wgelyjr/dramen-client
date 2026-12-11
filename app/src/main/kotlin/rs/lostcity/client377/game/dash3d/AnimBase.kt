package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.io.Packet

/** TS `AnimTransform` (`dash3d/AnimBase.ts`). */
object AnimTransform {
    const val ORIGIN = 0
    const val TRANSLATE = 1
    const val ROTATE = 2
    const val SCALE = 3
    const val TRANSPARENCY = 5
}

/**
 * Bone-label table shared by every frame of one animation
 * (port of `dash3d/AnimBase.ts`). [type] is kept as raw bytes to mirror the
 * TS `Uint8Array`; index with `.toInt()`.
 */
class AnimBase(buf: Packet) {
    var size: Int = 0
    var type: ByteArray? = null
    var labels: Array<ByteArray?>? = null

    init {
        size = buf.g1()

        type = ByteArray(size) { buf.g1().toByte() }

        val labelsArr = arrayOfNulls<ByteArray>(size)
        for (i in 0 until size) {
            val count = buf.g1()
            labelsArr[i] = ByteArray(count) { buf.g1().toByte() }
        }
        labels = labelsArr
    }
}
