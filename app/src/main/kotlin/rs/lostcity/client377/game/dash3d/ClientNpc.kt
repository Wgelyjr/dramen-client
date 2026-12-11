package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.config.NpcType
import rs.lostcity.client377.game.config.SeqType
import rs.lostcity.client377.game.config.SpotType

/** TS `NpcUpdate` block masks (`dash3d/ClientNpc.ts`). */
object NpcUpdate {
    const val CHANGETYPE = 1
    const val ANIM = 2
    const val SPOTANIM = 4
    const val FACESQUARE = 8
    const val HITMARK2 = 16
    const val SAY = 32
    const val FACEENTITY = 64
    const val HITMARK = 128
}

/**
 * Live NPC entity (port of `dash3d/ClientNpc.ts`): type-driven model with
 * primary/secondary bone animation plus optional spotanim overlay.
 */
class ClientNpc : ClientEntity() {
    var type: NpcType? = null

    override fun getTempModel(): Model? {
        if (type == null) {
            return null
        }

        var model = getTempModel2() ?: return null

        height = model.minY

        if (spotanimId != -1 && spotanimFrame != -1) {
            val spot = SpotType.list[spotanimId]
            val spotModel = spot.getTempModel2()

            if (spotModel != null) {
                val spotFrames = spot.seq?.frames
                val temp = Model.copyForAnim(
                    spotModel,
                    true,
                    AnimFrame.animateTransparencies(spotFrames?.getOrNull(spotanimFrame)?.toInt() ?: -1),
                    false,
                )
                temp.translate(-spotanimHeight, 0, 0)
                temp.prepareAnim()
                if (spotFrames != null) {
                    temp.animate(spotFrames[spotanimFrame].toInt())
                }

                temp.labelFaces = null
                temp.labelVertices = null

                if (spot.resizeh != 128 || spot.resizev != 128) {
                    temp.resize(spot.resizeh, spot.resizev, spot.resizeh)
                }

                temp.calculateNormals(spot.ambient + 64, spot.contrast + 850, -30, -50, -30, true)

                model = Model.combineForAnim(arrayOf(model, temp), 2)
            }
        }

        if (type!!.size == 1) {
            model.useAABBMouseCheck = true
        }

        return model
    }

    private fun getTempModel2(): Model? {
        val type = type ?: return null

        if (primaryAnim < 0 || primaryAnimDelay != 0) {
            val secondarySeq = SeqType.list[secondaryAnim]
            var secondaryTransform = -1
            if (secondaryAnim >= 0) {
                secondaryTransform = secondarySeq.frames?.getOrNull(secondaryAnimFrame)?.toInt() ?: -1
            }

            return type.getTempModel(secondaryTransform, -1, null)
        } else {
            val primarySeq = SeqType.list[primaryAnim]
            var primaryTransform = -1
            primarySeq.frames?.let {
                primaryTransform = it[primaryAnimFrame].toInt()
            }

            val secondarySeq = SeqType.list[secondaryAnim]
            var secondaryTransform = -1
            if (secondaryAnim >= 0 && secondaryAnim != readyanim) {
                secondaryTransform = secondarySeq.frames?.getOrNull(secondaryAnimFrame)?.toInt() ?: -1
            }

            return type.getTempModel(primaryTransform, secondaryTransform, primarySeq.walkmerge)
        }
    }

    override fun isReady(): Boolean = type != null
}
