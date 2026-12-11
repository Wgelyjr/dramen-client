package rs.lostcity.client377.game.config

import rs.lostcity.client377.game.dash3d.AnimFrame
import rs.lostcity.client377.game.dash3d.Model
import rs.lostcity.client377.game.datastruct.LruCache
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/**
 * Port of `config/NpcType.ts`. [getTempModel] ported with the entity renderer
 * (v0.23); `getHead` (clickmarks) still deferred; `recol_s`/`recol_d` are
 * IntArray in place of Uint16Array.
 */
class NpcType {

    var id = -1

    var name: String? = null
    var desc: String? = null
    var size = 1
    var model: IntArray? = null
    var head: IntArray? = null
    var readyanim = -1
    var walkanim = -1
    var walkanimB = -1
    var walkanimR = -1
    var walkanimL = -1
    var recolS: IntArray? = null
    var recolD: IntArray? = null
    var op: Array<String?>? = null
    var minimap = true
    var vislevel = -1
    var resizeh = 128
    var resizev = 128
    var alwaysontop = false
    var ambient = 0
    var contrast = 0
    var headicon = -1
    var turnspeed = 32
    var multivarbit = -1
    var multivarp = -1
    var multinpc: IntArray = IntArray(0)
    var active = true

    /** TS `NpcType.getHead`: load + combine the `head[]` models, recoloured. */
    fun getHead(): Model? {
        val head = head ?: return null
        val loaded = arrayOfNulls<Model>(head.size)
        for (i in head.indices) {
            loaded[i] = Model.loadModel(head[i]) ?: return null
        }
        var model = if (head.size == 1) loaded[0] else Model.combineForAnim(loaded, head.size)

        val rs = recolS
        val rd = recolD
        if (model != null && rs != null && rd != null) {
            for (i in rs.indices) {
                model.recolour(rs[i], rd[i])
            }
        }
        return model
    }

    /** TS `NpcType.getTempModel`: cached base model → per-frame animated copy. */
    fun getTempModel(primaryTransformId: Int, secondaryTransformId: Int, seqMask: IntArray?): Model? {
        var model = mc.find(id.toLong())

        if (model == null && this.model != null) {
            val models = this.model!!
            val loaded = arrayOfNulls<Model>(models.size)
            for (i in models.indices) {
                loaded[i] = Model.loadModel(models[i] and 0xffff) ?: return null
            }

            model = if (models.size == 1) {
                loaded[0]
            } else {
                Model.combineForAnim(loaded, models.size)
            }

            if (model != null) {
                val rs = recolS
                val rd = recolD
                if (rs != null && rd != null) {
                    for (i in rs.indices) {
                        model.recolour(rs[i], rd[i])
                    }
                }

                model.prepareAnim()
                model.calculateNormals(ambient + 64, contrast + 850, -30, -50, -30, true)
                mc.put(model, id.toLong())
            }
        }

        if (model == null) {
            return null
        }

        val tmp = Model()
        tmp.set(model, AnimFrame.animateTransparencies(primaryTransformId) && AnimFrame.animateTransparencies(secondaryTransformId))

        if (primaryTransformId != -1 && secondaryTransformId != -1) {
            tmp.maskAnimate(primaryTransformId, secondaryTransformId, seqMask)
        } else if (primaryTransformId != -1) {
            tmp.animate(primaryTransformId)
        }

        if (resizeh != 128 || resizev != 128) {
            tmp.resize(resizeh, resizev, resizeh)
        }

        tmp.calcBoundingCylinder()
        tmp.labelFaces = null
        tmp.labelVertices = null

        if (size == 1) {
            tmp.useAABBMouseCheck = true
        }

        return tmp
    }

    companion object {
        /** TS `NpcType.mc` (built npc models, LRU 30). */
        val mc = LruCache<Model>(30)

        /** TS `NpcType.temp` (multi-model combine scratch). */
        private val temp = arrayOfNulls<Model>(8)

        var numDefinitions = 0
            private set
        private var idx: IntArray? = null
        private var dat: Packet? = null
        private val recent = arrayOfNulls<NpcType>(20)
        private var recentPos = 0

        fun init(config: JagFile) {
            dat = Packet(config.read("npc.dat") ?: throw IllegalArgumentException("missing npc.dat"))
            val index = Packet(config.read("npc.idx") ?: throw IllegalArgumentException("missing npc.idx"))

            numDefinitions = index.g2()
            val offs = IntArray(numDefinitions)

            var offset = 2
            for (id in 0 until numDefinitions) {
                offs[id] = offset
                offset += index.g2()
            }
            idx = offs

            for (id in 0 until 20) {
                recent[id] = NpcType()
            }
        }

        fun list(id: Int): NpcType {
            val idx = this.idx ?: throw IllegalStateException("NpcType not initialized")
            val dat = this.dat ?: throw IllegalStateException("NpcType not initialized")

            for (i in 0 until 20) {
                recent[i]?.let { if (it.id == id) return it }
            }

            recentPos = (recentPos + 1) % 20

            // TS replaces the slot with a fresh instance each decode
            val npc = NpcType()
            recent[recentPos] = npc
            dat.pos = idx[id]
            npc.id = id
            npc.decode(dat)

            return npc
        }
    }

    fun decode(dat: Packet) {
        while (true) {
            val code = dat.g1()
            if (code == 0) {
                break
            }

            if (code == 1) {
                val count = dat.g1()
                val model = IntArray(count).also { this.model = it }
                for (i in 0 until count) {
                    model[i] = dat.g2()
                }
            } else if (code == 2) {
                name = dat.gjstr()
            } else if (code == 3) {
                desc = dat.gjstr()
            } else if (code == 12) {
                size = dat.g1b()
            } else if (code == 13) {
                readyanim = dat.g2()
            } else if (code == 14) {
                walkanim = dat.g2()
            } else if (code == 17) {
                walkanim = dat.g2()
                walkanimB = dat.g2()
                walkanimR = dat.g2()
                walkanimL = dat.g2()
            } else if (code in 30 until 40) {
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
                val count = dat.g1()
                val head = IntArray(count).also { this.head = it }
                for (i in 0 until count) {
                    head[i] = dat.g2()
                }
            } else if (code == 90) {
                dat.pos += 2
            } else if (code == 91) {
                dat.pos += 2
            } else if (code == 92) {
                dat.pos += 2
            } else if (code == 93) {
                minimap = false
            } else if (code == 95) {
                vislevel = dat.g2()
            } else if (code == 97) {
                resizeh = dat.g2()
            } else if (code == 98) {
                resizev = dat.g2()
            } else if (code == 99) {
                alwaysontop = true
            } else if (code == 100) {
                ambient = dat.g1b()
            } else if (code == 101) {
                contrast = dat.g1b() * 5
            } else if (code == 102) {
                headicon = dat.g2()
            } else if (code == 103) {
                turnspeed = dat.g2()
            } else if (code == 106) {
                multivarbit = dat.g2()
                if (multivarbit == 65535) {
                    multivarbit = -1
                }

                multivarp = dat.g2()
                if (multivarp == 65535) {
                    multivarp = -1
                }

                val count = dat.g1()
                val multinpc = IntArray(count + 1).also { this.multinpc = it }
                for (i in 0..count) {
                    multinpc[i] = dat.g2()
                    if (multinpc[i] == 65535) {
                        multinpc[i] = -1
                    }
                }
            } else if (code == 107) {
                active = false
            }
        }
    }
}
