package rs.lostcity.client377.game.dash3d

import rs.lostcity.client377.game.config.IdkType
import rs.lostcity.client377.game.config.NpcType
import rs.lostcity.client377.game.config.ObjType
import rs.lostcity.client377.game.config.SeqType
import rs.lostcity.client377.game.config.SpotType
import rs.lostcity.client377.game.datastruct.JString
import rs.lostcity.client377.game.datastruct.LruCache
import rs.lostcity.client377.game.io.Packet

/** TS `PlayerUpdate` block masks (`dash3d/ClientPlayer.ts`). */
object PlayerUpdate {
    const val FACEENTITY = 1
    const val FACESQUARE = 2
    const val APPEARANCE = 4
    const val ANIM = 8
    const val BIG_UPDATE = 32
    const val SAY = 16
    const val CHAT = 64
    const val HITMARK2 = 128
    const val EXACTMOVE = 256
    const val SPOTANIM = 512
    const val HITMARK = 1024
}

/**
 * Live player entity (port of `dash3d/ClientPlayer.ts`): appearance decode →
 * idk/obj body composition with bone animation. `getHeadModel` (clickmark
 * heads) deferred with the interface layer; transmog honoured in
 * [setAppearance]/[getTempModel2] like the reference.
 */
class ClientPlayer : ClientEntity() {
    private var spotErrLogged = false
    var name: String? = null
    var ready: Boolean = false
    var gender: Int = 0
    var headicons: Int = 0
    var appearance: IntArray = IntArray(12)
    var colour: IntArray = IntArray(5)
    var combatLevel: Int = 0
    var team: Int = 0
    var baseId: Long = 0L
    var lowMemory: Boolean = false
    var modelCacheKey: Long = -1L
    var y: Int = 0
    var locStartCycle: Int = 0
    var locStopCycle: Int = 0
    var locOffsetX: Int = 0
    var locOffsetY: Int = 0
    var locOffsetZ: Int = 0
    var locModel: Model? = null
    var minTileX: Int = 0
    var minTileZ: Int = 0
    var maxTileX: Int = 0
    var maxTileZ: Int = 0
    var transmog: NpcType? = null
    var skillLevel: Int = 0

    fun setAppearance(buf: Packet) {
        buf.pos = 0

        // Wire format verified against the live engine: gender(1),
        // prayer(1), skull(1), 12 varint parts (0 -> none, else msb<<8|lsb),
        // colours(5), anims(7×p2), username37(p8), combat(1), skill(2).
        // 289 forks: gender(1) + headicons(1) (an icon INDEX, not two icon
        // bytes), then the same 12 varint parts onward (webclient
        // ClientPlayer.setAppearance).
        if (legacyEntityWire) {
            gender = buf.g1()
            headicons = buf.g1()
            transmog = null
            team = 0
            readAppearanceParts(buf)
            readAppearanceTail(buf)
            return
        }
        gender = buf.g1()
        val prayerIcon = buf.g1()
        val skullIcon = buf.g1()
        headicons = (if (skullIcon == 0xff) 0 else 1) or (if (prayerIcon == 0xff) 0 else 2)
        transmog = null
        team = 0

        readAppearanceParts(buf)
        readAppearanceTail(buf)
    }

    private fun readAppearanceParts(buf: Packet) {
        for (part in 0 until 12) {
            val msb = buf.g1()
            if (msb == 0) {
                appearance[part] = 0
            } else {
                appearance[part] = (msb shl 8) + buf.g1()
                if (part == 0 && appearance[0] == 65535) {
                    transmog = NpcType.list(buf.g2())
                    break
                }

                if (appearance[part] >= 512 && appearance[part] - 512 < ObjType.numDefinitions) {
                    val team = ObjType.list(appearance[part] - 512).team
                    if (team != 0) {
                        this.team = team
                    }
                }
            }
        }
    }

    private fun readAppearanceTail(buf: Packet) {
        for (part in 0 until 5) {
            var c = buf.g1()
            if (c < 0 || c >= RECOL_1D[part].size) {
                c = 0
            }
            colour[part] = c
        }

        readyanim = buf.g2().let { if (it == 65535) -1 else it }
        turnanim = buf.g2().let { if (it == 65535) -1 else it }
        walkanim = buf.g2().let { if (it == 65535) -1 else it }
        walkanim_b = buf.g2().let { if (it == 65535) -1 else it }
        walkanim_l = buf.g2().let { if (it == 65535) -1 else it }
        walkanim_r = buf.g2().let { if (it == 65535) -1 else it }
        runanim = buf.g2().let { if (it == 65535) -1 else it }

        name = JString.toScreenName(JString.toRawUsername(buf.g8()))
        combatLevel = buf.g1()
        skillLevel = buf.g2()
        ready = true

        baseId = 0L
        for (part in 0 until 12) {
            baseId = baseId shl 0x4
            if (appearance[part] >= 256) {
                baseId += appearance[part].toLong() - 256L
            }
        }
        if (appearance[0] >= 256) {
            baseId += (appearance[0].toLong() - 256L) shr 4
        }
        if (appearance[1] >= 256) {
            baseId += (appearance[1].toLong() - 256L) shr 8
        }
        for (part in 0 until 5) {
            baseId = baseId shl 0x3
            baseId += colour[part].toLong()
        }
        baseId = baseId shl 0x1
        baseId += gender.toLong()
    }

    override fun getTempModel(): Model? {
        if (!ready) {
            return null
        }

        var model = getTempModel2() ?: return null

        height = model.minY
        model.useAABBMouseCheck = true

        if (lowMemory) {
            return model
        }

        if (spotanimId != -1 && spotanimFrame != -1) {
            val spot = SpotType.list[spotanimId]
            val spotModel = spot.getTempModel2()

            if (spotModel != null) {
              try {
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

                model = Model.combine(arrayOf(model, temp), 2)
              } catch (e: Exception) {
                // TS parity: a model draw that throws must not hide the whole
                // tile (Model.renderAll catches at the same seam); log once so
                // a composite regression can't turn into a vanishing entity.
                if (!spotErrLogged) {
                    android.util.Log.e("LC377", "spotanim composite failed id=$spotanimId", e)
                    spotErrLogged = true
                }
              }
            }
        }

        // NOTE: the TS draws an `exactMove` loc overlay here (walk-through-furniture);
        // locModel stays null until the OP_LOC_ADD overlay decoding lands.

        model.useAABBMouseCheck = true
        return model
    }

    fun getTempModel2(): Model? {
        val transmog = transmog
        if (transmog != null) {
            var transformId = -1
            if (primaryAnim >= 0 && primaryAnimDelay == 0) {
                SeqType.list[primaryAnim].frames?.let {
                    transformId = it[primaryAnimFrame].toInt()
                }
            } else if (secondaryAnim >= 0) {
                SeqType.list[secondaryAnim].frames?.let {
                    transformId = it[secondaryAnimFrame].toInt()
                }
            }
            return transmog.getTempModel(transformId, -1, null)
        }

        var hash: Long = baseId
        var primaryTransformId = -1
        var secondaryTransformId = -1
        var leftHandValue = -1
        var rightHandValue = -1

        if (primaryAnim >= 0 && primaryAnimDelay == 0) {
            val seq = SeqType.list[primaryAnim]

            seq.frames?.let {
                primaryTransformId = it[primaryAnimFrame].toInt()
            }

            if (secondaryAnim >= 0 && secondaryAnim != readyanim) {
                SeqType.list[secondaryAnim].frames?.let {
                    secondaryTransformId = it[secondaryAnimFrame].toInt()
                }
            }

            if (seq.replaceheldleft >= 0) {
                leftHandValue = seq.replaceheldleft
                hash += ((leftHandValue - appearance[5]) shl 8).toLong()
            }

            if (seq.replaceheldright >= 0) {
                rightHandValue = seq.replaceheldright
                hash += ((rightHandValue - appearance[3]) shl 16).toLong()
            }
        } else if (secondaryAnim >= 0) {
            SeqType.list[secondaryAnim].frames?.let {
                primaryTransformId = it[secondaryAnimFrame].toInt()
            }
        }

        var model = modelCache.find(hash)
        if (model == null) {
            var needsModel = false

            for (slot in 0 until 12) {
                var value = appearance[slot]

                if (rightHandValue >= 0 && slot == 3) {
                    value = rightHandValue
                }

                if (leftHandValue >= 0 && slot == 5) {
                    value = leftHandValue
                }

                if (value >= 0x100 && value < 0x200 && !IdkType.list[value - 0x100].checkModel()) {
                    needsModel = true
                }

                if (value >= 0x200 && !ObjType.list(value - 0x200).checkWearModel(gender)) {
                    needsModel = true
                }
            }

            if (needsModel) {
                if (modelCacheKey != -1L) {
                    model = modelCache.find(modelCacheKey)
                }

                if (model == null) {
                    return null
                }
            }
        }

        if (model == null) {
            val models = arrayOfNulls<Model>(12)
            var modelCount = 0

            for (part in 0 until 12) {
                var value = appearance[part]

                if (rightHandValue >= 0 && part == 3) {
                    value = rightHandValue
                }

                if (leftHandValue >= 0 && part == 5) {
                    value = leftHandValue
                }

                if (value in 256 until 512) {
                    val idkModel = IdkType.list[value - 256].getModelNoCheck()
                    if (idkModel != null) {
                        models[modelCount++] = idkModel
                    }
                }

                if (value >= 512) {
                    val obj = ObjType.list(value - 512)
                    val wornModel = obj.getWearModelNoCheck(gender)
                    if (wornModel != null) {
                        models[modelCount++] = wornModel
                    }
                }
            }

            model = Model.combineForAnim(models, modelCount)
            for (part in 0 until 5) {
                if (colour[part] == 0) {
                    continue
                }

                model.recolour(RECOL_1D[part][0], RECOL_1D[part][colour[part]])

                if (part == 1) {
                    model.recolour(RECOL_2D[0], RECOL_2D[colour[part]])
                }
            }

            model.prepareAnim()
            model.calculateNormals(64, 850, -30, -50, -30, true)
            modelCache.put(model, hash)
            modelCacheKey = hash
        }

        if (lowMemory) {
            return model
        }

        val tmp = Model.tempModel
        tmp.set(model, AnimFrame.animateTransparencies(primaryTransformId) && AnimFrame.animateTransparencies(secondaryTransformId))

        if (primaryTransformId != -1 && secondaryTransformId != -1) {
            tmp.maskAnimate(primaryTransformId, secondaryTransformId, SeqType.list[primaryAnim].walkmerge)
        } else if (primaryTransformId != -1) {
            tmp.animate(primaryTransformId)
        }

        tmp.calcBoundingCylinder()
        tmp.labelFaces = null
        tmp.labelVertices = null
        return tmp
    }

    override fun isReady(): Boolean = ready

    /**
     * TS `ClientPlayer.getHeadModel`: interface chat head — the appearance
     * rebuilt from every slot's HEAD model variant (idk heads + worn hat),
     * recoloured with the skin colours. Null until parts have downloaded.
     */
    fun getHeadModel(): Model? {
        if (!ready) {
            return null
        }
        val transmog = this.transmog
        if (transmog != null) {
            return transmog.getHead()
        }

        for (i in 0 until 12) {
            val part = appearance[i]
            if (part in 0x100 until 0x200 && !IdkType.list[part - 0x100].checkHead()) {
                return null
            }
            if (part >= 0x200 && !ObjType.list(part - 0x200).checkHeadModel(gender)) {
                return null
            }
        }

        val models = arrayOfNulls<Model>(12)
        var modelCount = 0
        for (part in 0 until 12) {
            val value = appearance[part]
            if (value in 256 until 512) {
                val headModel = IdkType.list[value - 256].getHeadNoCheck()
                if (headModel != null) {
                    models[modelCount++] = headModel
                }
            }
            if (value >= 512) {
                val headModel = ObjType.list(value - 512).getHeadModelNoCheck(gender)
                if (headModel != null) {
                    models[modelCount++] = headModel
                }
            }
        }
        if (modelCount == 0) {
            return null
        }

        val model = Model.combineForAnim(models, modelCount) ?: return null
        for (part in 0 until 5) {
            if (colour[part] == 0) {
                continue
            }
            model.recolour(RECOL_1D[part][0], RECOL_1D[part][colour[part]])
            if (part == 1) {
                model.recolour(RECOL_2D[0], RECOL_2D[colour[part]])
            }
        }
        return model
    }

    companion object {
        // TS colour tables (hair/torso/legs/feet/skin source + torso dest)
        internal val RECOL_2D = intArrayOf(
            9104, 10275, 7595, 3610, 7975, 8526, 918, 38802,
            24466, 10145, 58654, 5027, 1457, 16565, 34991, 25486,
        )

        @Suppress("ArrayInDataClass")
        internal val RECOL_1D: Array<IntArray> = arrayOf(
            intArrayOf(6798, 107, 10283, 16, 4797, 7744, 5799, 4634, 33697, 22433, 2983, 54193),
            intArrayOf(8741, 12, 64030, 43162, 7735, 8404, 1701, 38430, 24094, 10153, 56621, 4783, 1341, 16578, 35003, 25239),
            intArrayOf(25238, 8742, 12, 64030, 43162, 7735, 8404, 1701, 38430, 24094, 10153, 56621, 4783, 1341, 16578, 35003),
            intArrayOf(4626, 11146, 6439, 12, 4758, 10270),
            intArrayOf(4550, 4537, 5681, 5673, 5790, 6806, 8076, 4574),
        )

        /** TS `ClientPlayer.modelCache` (LRU 260). */
        val modelCache = LruCache<Model>(260)
    }
}
