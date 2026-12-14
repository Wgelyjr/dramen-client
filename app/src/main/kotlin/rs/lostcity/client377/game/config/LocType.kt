package rs.lostcity.client377.game.config

import rs.lostcity.client377.game.datastruct.LruCache
import rs.lostcity.client377.game.dash3d.LocAngle
import rs.lostcity.client377.game.dash3d.LocShape
import rs.lostcity.client377.game.dash3d.Model
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/**
 * Port of `config/LocType.ts`. [getModel]/[buildModel] cover the
 * model-absent paths; the loaded-model chains (`hillSkewCopy`, mc1/mc2
 * caches, recolour) arrive with the scene renderer (PORTING.md).
 */
class LocType {

    var id = -1

    var model: IntArray? = null
    var shape: IntArray? = null
    var name: String? = null
    var desc: String? = null
    var recolS: IntArray? = null
    var recolD: IntArray? = null
    var width = 1
    var length = 1
    var blockwalk = true
    var blockrange = true
    var active = false
    var hillskew = false
    var sharelight = false
    var occlude = false
    var anim = -1
    var wallwidth = 16
    var ambient = 0
    var contrast = 0
    var op: Array<String?>? = null
    var mapfunction = -1
    var mapscene = -1
    var mirror = false
    var shadow = true
    var resizex = 128
    var resizey = 128
    var resizez = 128
    var offsetx = 0
    var offsety = 0
    var offsetz = 0
    var forceapproach = 0
    var forcedecor = false
    var breakroutefinding = false
    var raiseobject = 0
    var multiloc: IntArray? = null
    var multivarbit = -1
    var multivarp = -1

    companion object {
        val LC377PROBE_SEEN = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
        val LC377PROBE2_SEEN = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<Int, Boolean>>()

        /** TS `LocType.mc1` (loaded base models, LRU 500). */
        val mc1 = LruCache<Model>(500)

        /** TS `LocType.mc2` (built loc models, LRU 30). */
        val mc2 = LruCache<Model>(30)

        /** TS `LocType.temp` (multiloc combine scratch). */
        private val temp = arrayOfNulls<Model>(4)

        var numDefinitions = 0
            private set
        private var idx: IntArray? = null
        private var dat: Packet? = null
        private val recent = arrayOfNulls<LocType>(20)
        private var recentPos = 0

        fun init(config: JagFile) {
            dat = Packet(config.read("loc.dat") ?: throw IllegalArgumentException("missing loc.dat"))
            val index = Packet(config.read("loc.idx") ?: throw IllegalArgumentException("missing loc.idx"))

            numDefinitions = index.g2()
            val offs = IntArray(numDefinitions)

            var offset = 2
            for (id in 0 until numDefinitions) {
                offs[id] = offset
                offset += index.g2()
            }
            idx = offs

            for (id in 0 until 20) {
                recent[id] = LocType()
            }
        }

        fun list(id: Int): LocType {
            val idx = this.idx ?: throw IllegalStateException("LocType not initialized")
            val dat = this.dat ?: throw IllegalStateException("LocType not initialized")

            for (i in 0 until 20) {
                recent[i]?.let { if (it.id == id) return it }
            }

            recentPos = (recentPos + 1) % 20

            val loc = recent[recentPos] ?: LocType().also { recent[recentPos] = it }
            dat.pos = idx[id]
            loc.id = id
            loc.reset()
            loc.decode(dat)

            return loc
        }
    }

    private fun reset() {
        model = null
        shape = null
        name = null
        desc = null
        recolS = null
        recolD = null
        width = 1
        length = 1
        blockwalk = true
        blockrange = true
        active = false
        hillskew = false
        sharelight = false
        occlude = false
        anim = -1
        wallwidth = 16
        ambient = 0
        contrast = 0
        op = null
        mapfunction = -1
        mapscene = -1
        mirror = false
        shadow = true
        resizex = 128
        resizey = 128
        resizez = 128
        forceapproach = 0
        offsetx = 0
        offsety = 0
        offsetz = 0
        forcedecor = false
        breakroutefinding = false
        raiseobject = -1
        multiloc = null
        multivarbit = -1
    }

    fun decode(dat: Packet) {
        var active = -1
        while (true) {
            val code = dat.g1()
            if (code == 0) {
                break
            }

            if (code == 1) {
                val count = dat.g1()
                if (count > 0) {
                    val model = IntArray(count).also { this.model = it }
                    val shape = IntArray(count).also { this.shape = it }

                    for (i in 0 until count) {
                        model[i] = dat.g2()
                        shape[i] = dat.g1()
                    }
                }
            } else if (code == 2) {
                name = dat.gjstr()
            } else if (code == 3) {
                desc = dat.gjstr()
            } else if (code == 5) {
                val count = dat.g1()
                if (count > 0) {
                    val model = IntArray(count).also { this.model = it }
                    shape = null

                    for (i in 0 until count) {
                        model[i] = dat.g2()
                    }
                }
            } else if (code == 14) {
                width = dat.g1()
            } else if (code == 15) {
                length = dat.g1()
            } else if (code == 17) {
                blockwalk = false
            } else if (code == 18) {
                blockrange = false
            } else if (code == 19) {
                active = dat.g1()
                if (active == 1) {
                    this.active = true
                }
            } else if (code == 21) {
                hillskew = true
            } else if (code == 22) {
                sharelight = true
            } else if (code == 23) {
                occlude = true
            } else if (code == 24) {
                anim = dat.g2()
                if (anim == 65535) {
                    anim = -1
                }
            } else if (code == 28) {
                wallwidth = dat.g1()
            } else if (code == 29) {
                ambient = dat.g1b()
            } else if (code == 39) {
                contrast = dat.g1b()
            } else if (code in 30 until 39) {
                val op = this.op ?: arrayOfNulls<String>(5).also { this.op = it }
                op[code - 30] = dat.gjstr()
                if (op[code - 30]?.lowercase() == "hidden") {
                    op[code - 30] = null
                }
            } else if (code == 40) {
                val count = dat.g1()
                val recolS = IntArray(count).also { this.recolS = it }
                val recolD = IntArray(count).also { this.recolD = it }
                for (i in 0 until count) {
                    recolS[i] = dat.g2()
                    recolD[i] = dat.g2()
                }
            } else if (code == 60) {
                mapfunction = dat.g2()
            } else if (code == 62) {
                mirror = true
            } else if (code == 64) {
                shadow = false
            } else if (code == 65) {
                resizex = dat.g2()
            } else if (code == 66) {
                resizey = dat.g2()
            } else if (code == 67) {
                resizez = dat.g2()
            } else if (code == 68) {
                mapscene = dat.g2()
            } else if (code == 69) {
                forceapproach = dat.g1()
            } else if (code == 70) {
                offsetx = dat.g2b()
            } else if (code == 71) {
                offsety = dat.g2b()
            } else if (code == 72) {
                offsetz = dat.g2b()
            } else if (code == 73) {
                forcedecor = true
            } else if (code == 74) {
                breakroutefinding = true
            } else if (code == 75) {
                raiseobject = dat.g1()
            } else if (code == 77) {
                multivarbit = dat.g2()
                if (multivarbit == 65535) {
                    multivarbit = -1
                }

                multivarp = dat.g2()
                if (multivarp == 65535) {
                    multivarp = -1
                }

                val count = dat.g1()
                val multiloc = IntArray(count + 1).also { this.multiloc = it }
                for (i in 0..count) {
                    multiloc[i] = dat.g2()
                    if (multiloc[i] == 65535) {
                        multiloc[i] = -1
                    }
                }
            }
        }

        if (active == -1) {
            this.active = false

            val model = this.model
            val shape = this.shape
            if (model != null && (shape == null || shape[0] == LocShape.CENTREPIECE_STRAIGHT)) {
                this.active = true
            }

            if (this.op != null) {
                this.active = true
            }
        }

        if (breakroutefinding) {
            blockwalk = false
            blockrange = false
        }

        if (raiseobject == -1) {
            raiseobject = if (blockwalk) 1 else 0
        }
    }

    /**
     * TS `LocType.checkModelAll` (289 LocType 325): every listed model must
     * have its meta unpacked; each missing id is requested through
     * `Model.requestDownload` on the way (provider = live fetcher, v0.32.0
     * scene streaming gate). The TS `Client.checkScene` model-readiness
     * probe over the raw loc files calls exactly this per loc.
     */
    fun checkModelAll(): Boolean {
        val model = this.model ?: return true
        var ready = true
        for (i in model.indices) {
            if (!Model.requestDownload(model[i] and 0xFFFF)) {
                ready = false
            }
        }
        return ready
    }

    /** TS `LocType.checkModel`: shape-specific model availability probe. */
    fun checkModel(shape: Int): Boolean {
        val model = this.model ?: return true

        val shapes = this.shape
        if (shapes != null) {
            for (i in shapes.indices) {
                if (shapes[i] == shape) {
                    return Model.requestDownload(model[i] and 0xFFFF)
                }
            }
            return true
        } else if (shape == LocShape.CENTREPIECE_STRAIGHT) {
            var ready = true
            for (i in model.indices) {
                if (!Model.requestDownload(model[i] and 0xFFFF)) {
                    ready = false
                }
            }
            return ready
        }

        return true
    }

    /**
     * TS `getModel`: built model for one shape/angle/height footprint, with
     * the `hillSkew`/`sharelight` shallow copy and the ground-conform vertex
     * pass (TS uses `recalcBoundingCylinder` there — radius is preserved).
     */
    fun getModel(shape: Int, angle: Int, heightSW: Int, heightSE: Int, heightNE: Int, heightNW: Int, transformId: Int): Model? {
        var modified: Model = buildModel(shape, angle, transformId) ?: return null

        if (hillskew || sharelight) {
            modified = Model.hillSkewCopy(modified, hillskew, sharelight)
        }

        if (hillskew) {
            val groundY = (heightSW + heightSE + heightNE + heightNW) / 4

            for (i in 0 until modified.numPoints) {
                val x = modified.pointX[i]
                val z = modified.pointZ[i]

                val heightS = heightSW + ((heightSE - heightSW) * (x + 64) / 128)
                val heightN = heightNW + ((heightNE - heightNW) * (x + 64) / 128)
                val y = heightS + ((heightN - heightS) * (z + 64) / 128)

                modified.pointY[i] += y - groundY
            }

            modified.recalcBoundingCylinder()
        }

        return modified
    }

    /**
     * TS `buildModel`: mc2 (built-model) → mc1 (loaded/mirrored base) caches,
     * `Model.load`, mirror-flip, multiloc combine, then the anim/rotate/
     * recolour/resize/translate/normal chain. The `prepareAnim`/`animate`
     * chain lands with `AnimFrame` (media archive); build-time calls always
     * pass `transformId == -1`.
     */
    fun buildModel(shape: Int, angle: Int, transformId: Int): Model? {
        var model: Model? = null
        var typecode: Long = 0L

        if (this.shape == null) {
            if (shape != LocShape.CENTREPIECE_STRAIGHT) {
                return null
            }

            typecode = ((transformId.toLong() + 1L) shl 32) + (this.id.toLong() shl 6) + angle.toLong()

            mc2.find(typecode)?.let { return it }

            val models = this.model ?: return null
            val flip = this.mirror != (angle > 3)
            val modelCount = models.size

            for (i in 0 until modelCount) {
                var modelId = models[i]
                if (flip) {
                    modelId += 65536
                }

                model = mc1.find(modelId.toLong())
                if (model == null) {
                    model = Model.loadModel(modelId and 0xffff) ?: return null
                    if (flip) {
                        model.mirror()
                    }
                    mc1.put(model, modelId.toLong())
                }

                if (modelCount > 1) {
                    temp[i] = model
                }
            }

            if (modelCount > 1) {
                model = Model.combineForAnim(temp, modelCount)
            }
        } else {
            val shapes = this.shape!!
            var index = -1
            for (i in shapes.indices) {
                if (shapes[i] == shape) {
                    index = i
                    break
                }
            }
            if (index == -1) {
                return null
            }

            typecode = ((transformId.toLong() + 1L) shl 32) +
                (this.id.toLong() shl 6) + (index.toLong() shl 3) + angle.toLong()

            mc2.find(typecode)?.let { return it }

            val models = this.model
            if (models == null || index >= models.size) {
                return null
            }

            var modelId = models[index]
            if (modelId == -1) {
                return null
            }

            val flip = this.mirror != (angle > 3)
            if (flip) {
                modelId += 65536
            }

            model = mc1.find(modelId.toLong())
            if (model == null) {
                model = Model.loadModel(modelId and 0xffff) ?: return null
                if (flip) {
                    model.mirror()
                }
                mc1.put(model, modelId.toLong())
            }
        }

        model = model ?: return null

        val scaled = this.resizex != 128 || this.resizey != 128 || this.resizez != 128
        val translated = this.offsetx != 0 || this.offsety != 0 || this.offsetz != 0

        val modified = Model.copyForAnim(
            model,
            this.recolS == null,
            // AnimFrame.animateTransparencies(id): `id === -1`
            transformId == -1,
            angle == LocAngle.WEST && transformId == -1 && !scaled && !translated,
        )
        if (transformId != -1) {
            // TS LocType.getModel: prepare the skeleton (per-point normals —
            // hillSkewCopy needs them), then apply this frame's bone
            // transforms (fires, torches, fountains — v0.31.1).
            modified.prepareAnim()
            modified.animate(transformId)
            modified.labelFaces = null
            modified.labelVertices = null
        }

        var a = angle
        while (a-- > 0) {
            modified.rotate90()
        }

        val recolS = this.recolS
        val recolD = this.recolD
        if (recolS != null && recolD != null) {
            for (i in recolS.indices) {
                modified.recolour(recolS[i], recolD[i])
            }
        }

        if (scaled) {
            modified.resize(this.resizex, this.resizey, this.resizez)
        }

        if (translated) {
            modified.translate(this.offsety, this.offsetx, this.offsetz)
        }

        modified.calculateNormals(this.ambient + 64, this.contrast * 5 + 768, -50, -10, -50, !this.sharelight)

        if (this.raiseobject == 1) {
            modified.objRaise = modified.minY
        }

        mc2.put(modified, typecode)
        return modified
    }
}
