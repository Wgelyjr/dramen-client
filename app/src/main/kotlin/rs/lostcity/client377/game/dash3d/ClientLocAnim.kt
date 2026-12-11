package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.config.LocType
import rs.lostcity.client377.game.config.SeqType

/**
 * Port of `dash3d/ClientLocAnim.ts`: a loc model source whose variant model
 * depends on a running sequence and/or a multiloc varbit.
 *
 * Parity pin: like the TS capture, the random starting frame uses
 * `randomValue = 0.5` (the capture pins `Math.random`); [loopCycle] stands
 * in for `Client.loopCycle` and is driven by the game loop once wired.
 */
class ClientLocAnim(
    val index: Int,
    val shape: Int,
    val angle: Int,
    val heightSW: Int,
    val heightSE: Int,
    val heightNE: Int,
    val heightNW: Int,
    seq: Int,
    randomFrame: Boolean,
    randomValue: Double = 0.5,
) : ModelSource() {
    val multivarbit: Int
    val multiloc: IntArray?
    var anim: SeqType? = null
    var animFrame: Int = 0
    var animCycle: Int = 0

    init {
        if (seq != -1) {
            anim = SeqType.list[seq]
            animFrame = 0
            animCycle = loopCycle

            if (randomFrame && anim!!.loops != -1) {
                animFrame = (randomValue * anim!!.numFrames).toInt()
                animCycle -= (randomValue * anim!!.getDelay(animFrame)).toInt()
            }
        }

        val loc = LocType.list(index)
        multivarbit = loc.multivarbit
        multiloc = loc.multiloc
    }

    override fun getTempModel(): Model? {
        // TS `ClientLocAnim.getTempModel`: advance the running sequence by the
        // loop cycles elapsed, pick the frame, then resolve the loc (multiloc
        // varbit, else the base index) and build its model.
        var anim = this.anim
        if (anim != null) {
            val a = anim // stable non-null view of the running sequence
            var delta = loopCycle - animCycle
            if (delta > 100 && a.loops > 0) {
                delta = 100
            }
            while (delta > a.getDelay(animFrame)) {
                delta -= a.getDelay(animFrame)
                animFrame++
                if (animFrame < a.numFrames) {
                    continue
                }
                animFrame -= a.loops
                if (animFrame < 0 || animFrame >= a.numFrames) {
                    anim = null
                    this.anim = null
                    break
                }
            }
            animCycle = loopCycle - delta
        }

        var frame = -1
        val frames = anim?.frames
        if (anim != null && frames != null && animFrame in frames.indices) {
            frame = frames[animFrame].toInt()
        }

        val loc: LocType
        if (multiloc == null) {
            loc = LocType.list(index)
        } else {
            // TS `Client.readbit[e - s]` = (1 shl (e - s + 1)) - 1. The varp
            // table (`Client.app.var`) arrives with the game state machine;
            // 0 matches the TS capture (no Client app).
            val varbit = rs.lostcity.client377.game.config.VarBitType.list[multivarbit]
            val basevar = varbit.basevar
            val startbit = varbit.startbit
            val endbit = varbit.endbit
            val mask = (1 shl (endbit - startbit + 1)) - 1
            val index = ((varps?.getOrNull(basevar) ?: 0) shr startbit) and mask
            if (index < 0 || index >= multiloc.size || multiloc[index] == -1) {
                return null
            }
            loc = LocType.list(multiloc[index])
        }

        return loc.getModel(shape, angle, heightSW, heightSE, heightNE, heightNW, frame)
    }

    companion object {
        /** Stand-in for `Client.loopCycle` (advanced by the game loop). */
        var loopCycle: Int = 0

        /** Stand-in for the `Client.var` varp table (game state phase). */
        var varps: IntArray? = null
    }
}
