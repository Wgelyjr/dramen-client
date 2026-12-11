package rs.lostcity.client377.game.config

import rs.lostcity.client377.game.dash3d.AnimFrame
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/** Port of `config/SeqType.ts` (PreanimMove/PostanimMove enums included). */
class SeqType {

    var numFrames = 0
    var frames: ShortArray? = null
    var iframes: ShortArray? = null
    var delay: ShortArray? = null
    var loops = -1
    var walkmerge: IntArray? = null
    var reachforward = false
    var priority = 5
    var replaceheldleft = -1
    var replaceheldright = -1
    var maxloops = 99
    var preanimMove = -1
    var postanimMove = -1
    var duplicatebehaviour = 0

    companion object {
        object PreanimMove {
            const val DELAYMOVE = 0
            const val DELAYANIM = 1
            const val MERGE = 2
        }

        object PostanimMove {
            const val DELAYMOVE = 0
            const val ABORTANIM = 1
            const val MERGE = 2
        }

        object RestartMode {
            const val RESET = 1
            const val RESETLOOP = 2
        }

        var numDefinitions = 0
            private set
        lateinit var list: Array<SeqType>

        fun init(config: JagFile) {
            val dat = Packet(config.read("seq.dat") ?: throw IllegalArgumentException("missing seq.dat"))
            numDefinitions = dat.g2()
            list = Array(numDefinitions) { SeqType() }
            for (id in 0 until numDefinitions) {
                list[id].decode(dat)
            }
        }
    }

    /**
     * TS consults `AnimFrame.get(frames[frame])` to fill zero delays from the
     * transform; dash3d not ported yet, so zero delays fall back to 1
     * (PORTING.md deviation).
     */
    fun getDelay(frame: Int): Int {
        val delay = this.delay ?: return 0
        val frames = this.frames ?: return 0

        var d = delay[frame].toInt()
        if (d == 0) {
            // TS: a zero frame delay falls back to the AnimFrame transform's
            // own delay (cached back into `delay`); a missing transform keeps 0.
            d = AnimFrame.list.getOrNull(frames[frame].toInt() and 0xffff)?.delay ?: 0
            if (d != 0) {
                delay[frame] = d.toShort() // TS caches the resolved delay back
            }
        }

        if (d == 0) {
            d = 1
        }
        return d
    }

    fun decode(dat: Packet) {
        while (true) {
            val code = dat.g1()
            if (code == 0) {
                break
            }

            if (code == 1) {
                numFrames = dat.g1()
                val frames = ShortArray(numFrames).also { this.frames = it }
                val iframes = ShortArray(numFrames).also { this.iframes = it }
                val delay = ShortArray(numFrames).also { this.delay = it }

                for (i in 0 until numFrames) {
                    frames[i] = dat.g2().toShort()

                    iframes[i] = dat.g2().toShort()
                    if (iframes[i].toInt() == 65535) {
                        iframes[i] = -1
                    }

                    delay[i] = dat.g2().toShort()
                }
            } else if (code == 2) {
                loops = dat.g2()
            } else if (code == 3) {
                val count = dat.g1()
                val walkmerge = IntArray(count + 1).also { this.walkmerge = it }

                for (i in 0 until count) {
                    walkmerge[i] = dat.g1()
                }

                walkmerge[count] = 9999999
            } else if (code == 4) {
                reachforward = true
            } else if (code == 5) {
                priority = dat.g1()
            } else if (code == 6) {
                replaceheldleft = dat.g2()
            } else if (code == 7) {
                replaceheldright = dat.g2()
            } else if (code == 8) {
                maxloops = dat.g1()
            } else if (code == 9) {
                preanimMove = dat.g1()
            } else if (code == 10) {
                postanimMove = dat.g1()
            } else if (code == 11) {
                duplicatebehaviour = dat.g1()
            } else if (code == 12) {
                dat.pos += 4
            }
        }

        if (numFrames == 0) {
            numFrames = 1
            frames = ShortArray(1).also { it[0] = -1 }
            iframes = ShortArray(1).also { it[0] = -1 }
            delay = ShortArray(1).also { it[0] = -1 }
        }

        if (preanimMove == -1) {
            preanimMove = if (walkmerge == null) PreanimMove.DELAYMOVE else PreanimMove.MERGE
        }

        if (postanimMove == -1) {
            postanimMove = if (walkmerge == null) PostanimMove.DELAYMOVE else PostanimMove.MERGE
        }
    }
}
