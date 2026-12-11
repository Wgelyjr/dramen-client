package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.io.Packet

/**
 * One animation frame's bone transforms (port of `dash3d/AnimFrame.ts`): a
 * sparse per-group (tx, ty, tz) triple against the shared [AnimBase] skeleton,
 * applied by [Model.animate]/[Model.maskAnimate].
 */
class AnimFrame {
    var delay: Int = -1
    var base: AnimBase? = null
    var size: Int = 0
    var ti: IntArray = IntArray(0) // transform index
    var tx: IntArray = IntArray(0) // transform x
    var ty: IntArray = IntArray(0) // transform y
    var tz: IntArray = IntArray(0) // transform z

    companion object {
        var list: Array<AnimFrame?> = arrayOfNulls(1)
        var opaque: BooleanArray = BooleanArray(1)

        fun init(total: Int) {
            list = arrayOfNulls(total + 1)
            opaque = BooleanArray(total + 1) { true }
        }

        fun animateTransparencies(frame: Int): Boolean = frame == -1

        fun unpack(data: ByteArray) {
            val buf = Packet(data)
            buf.pos = data.size - 8

            val headLength = buf.g2()
            val tran1Length = buf.g2()
            val tran2Length = buf.g2()
            val delLength = buf.g2()
            var pos = 0

            val head = Packet(data)
            head.pos = pos
            pos += headLength + 2

            val tran1 = Packet(data)
            tran1.pos = pos
            pos += tran1Length

            val tran2 = Packet(data)
            tran2.pos = pos
            pos += tran2Length

            val del = Packet(data)
            del.pos = pos
            pos += delLength

            val baseBuf = Packet(data)
            baseBuf.pos = pos
            val base = AnimBase(baseBuf)

            val total = head.g2()
            val tempTi = IntArray(500)
            val tempTx = IntArray(500)
            val tempTy = IntArray(500)
            val tempTz = IntArray(500)

            for (i in 0 until total) {
                val id = head.g2()

                val frame = AnimFrame()
                // TS `AnimFrame.list` is a sparse JS array that auto-grows;
                // keep frames from arriving in any id order vs init() size
                if (id >= list.size) {
                    list = list.copyOf(id + 1)
                }
                list[id] = frame
                frame.delay = del.g1()
                frame.base = base

                val groupCount = head.g1()
                var lastGroup = -1
                var current = 0

                for (j in 0 until groupCount) {
                    val btype = base.type ?: error("anim base")

                    val flags = tran1.g1()
                    if (flags > 0) {
                        if (btype[j].toInt() != 0) {
                            var group = j - 1
                            while (group > lastGroup) {
                                if (btype[group].toInt() == 0) {
                                    tempTi[current] = group
                                    tempTx[current] = 0
                                    tempTy[current] = 0
                                    tempTz[current] = 0
                                    current++
                                    break
                                }
                                group--
                            }
                        }

                        tempTi[current] = j

                        var defaultValue = 0
                        if (btype[tempTi[current]].toInt() == AnimTransform.SCALE) {
                            defaultValue = 128
                        }

                        tempTx[current] = if (flags and 0x1 == 0) defaultValue else tran2.gsmarts()
                        tempTy[current] = if (flags and 0x2 == 0) defaultValue else tran2.gsmarts()
                        tempTz[current] = if (flags and 0x4 == 0) defaultValue else tran2.gsmarts()

                        lastGroup = j
                        current++

                        if (btype[j].toInt() == AnimTransform.TRANSPARENCY) {
                            opaque[id] = false
                        }
                    }
                }

                frame.size = current
                frame.ti = tempTi.copyOf(current)
                frame.tx = tempTx.copyOf(current)
                frame.ty = tempTy.copyOf(current)
                frame.tz = tempTz.copyOf(current)
            }
        }
    }
}
