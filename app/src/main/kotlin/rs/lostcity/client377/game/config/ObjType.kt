package rs.lostcity.client377.game.config

import rs.lostcity.client377.game.dash3d.Model
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/**
 * Port of `config/ObjType.ts`. dash3d model/sprite helpers
 * (`getModelLit/Unlit`, `getSprite`) deferred with the renderer
 * (PORTING.md); `recol_s`/`recol_d`/`countobj`/`countco` are IntArray in
 * place of Uint16Array.
 */
class ObjType {

    var id = -1

    var model = 0
    var name: String? = null
    var desc: String? = null
    var recolS: IntArray? = null
    var recolD: IntArray? = null
    var zoom2d = 2000
    var xan2d = 0
    var yan2d = 0
    var zan2d = 0
    var xof2d = 0
    var yof2d = 0
    var stackable = false
    var cost = 1
    var members = false
    var op: Array<String?>? = null
    var iop: Array<String?>? = null
    var manwear = -1
    var manwear2 = -1
    var manwearOffset = 0
    var womanwear = -1
    var womanwear2 = -1
    var womanwearOffset = 0
    var manwear3 = -1
    var womanwear3 = -1
    var manhead = -1
    var manhead2 = -1
    var womanhead = -1
    var womanhead2 = -1
    var countobj: IntArray? = null
    var countco: IntArray? = null
    var certlink = -1
    var certtemplate = -1
    var resizex = 0
    var resizey = 0
    var resizez = 0
    var ambient = 0
    var contrast = 0
    var team = 0

    /** TS `ObjType.checkWearModel`: are all worn body models downloaded? */
    fun checkWearModel(gender: Int): Boolean {
        var wear = manwear
        var wear2 = manwear2
        var wear3 = manwear3
        if (gender == 1) {
            wear = womanwear
            wear2 = womanwear2
            wear3 = womanwear3
        }

        if (wear == -1) {
            return true
        }

        var ready = true
        if (Model.loadModel(wear) == null) {
            ready = false
        }
        if (wear2 != -1 && Model.loadModel(wear2) == null) {
            ready = false
        }
        if (wear3 != -1 && Model.loadModel(wear3) == null) {
            ready = false
        }
        return ready
    }

    /** TS `ObjType.getWearModelNoCheck`: worn-body model (1–3 parts, offset, recol). */
    fun getWearModelNoCheck(gender: Int): Model? {
        var id1 = manwear
        if (gender == 1) {
            id1 = womanwear
        }

        if (id1 == -1) {
            return null
        }

        var id2 = manwear2
        var id3 = manwear3
        if (gender == 1) {
            id2 = womanwear2
            id3 = womanwear3
        }

        var model: Model = Model.loadModel(id1) ?: return null

        if (id2 != -1) {
            val model2: Model = Model.loadModel(id2) ?: return null

            if (id3 == -1) {
                model = Model.combineForAnim(arrayOf(model, model2), 2)
            } else {
                val model3: Model = Model.loadModel(id3) ?: return null
                model = Model.combineForAnim(arrayOf(model, model2, model3), 3)
            }
        }

        if (gender == 0 && manwearOffset != 0) {
            model.translate(manwearOffset, 0, 0)
        } else if (gender == 1 && womanwearOffset != 0) {
            model.translate(womanwearOffset, 0, 0)
        }

        val rs = recolS
        val rd = recolD
        if (rs != null && rd != null) {
            for (i in rs.indices) {
                model.recolour(rs[i], rd[i])
            }
        }

        return model
    }

    /** TS `ObjType.checkHeadModel`: head-worn model parts downloaded? */
    fun checkHeadModel(gender: Int): Boolean {
        var head = manhead
        var head2 = manhead2
        if (gender == 1) {
            head = womanhead
            head2 = womanhead2
        }

        if (head == -1) {
            return true
        }

        var ready = true
        if (Model.loadModel(head) == null) {
            ready = false
        }
        if (head2 != -1 && Model.loadModel(head2) == null) {
            ready = false
        }
        return ready
    }

    /** TS `ObjType.getHeadModelNoCheck`: head-worn model (1–2 parts, recol). */
    fun getHeadModelNoCheck(gender: Int): Model? {
        var id1 = manhead
        if (gender == 1) {
            id1 = womanhead
        }
        if (id1 == -1) {
            return null
        }

        var id2 = manhead2
        if (gender == 1) {
            id2 = womanhead2
        }

        var model: Model = Model.loadModel(id1) ?: return null
        if (id2 != -1) {
            val model2 = Model.loadModel(id2) ?: return null
            model = Model.combineForAnim(arrayOf(model, model2), 2)
        }

        val rs = recolS
        val rd = recolD
        if (rs != null && rd != null) {
            for (i in rs.indices) {
                model.recolour(rs[i], rd[i])
            }
        }
        return model
    }

    /**
     * TS `ObjType.getModelUnlit`: count-variance lookup, load + recolour,
     * no normals/resize/cache (the caller — `IfType.getTempModel` — caches
     * it under its own type+id key).
     */
    fun getModelUnlit(count: Int): Model? {
        val co = countobj
        val cc = countco
        if (co != null && cc != null && count > 1) {
            var oid = -1
            for (i in 0 until 10) {
                if (count >= cc[i] && cc[i] != 0) {
                    oid = co[i]
                }
            }
            if (oid != -1) {
                return list(oid).getModelUnlit(1)
            }
        }

        val model = Model.loadModel(model) ?: return null
        val rs = recolS
        val rd = recolD
        if (rs != null && rd != null) {
            for (i in rs.indices) {
                model.recolour(rs[i], rd[i])
            }
        }
        return model
    }

    /**
     * TS `ObjType.getModelLit`: count-variance lookup, `modelCache` (LRU 50),
     * decode + resize + recolour + normals + AABB mouse pick, cache store.
     * A missing model routes through the [Model] provider (js5 fetch).
     */
    fun getModelLit(count: Int): Model? {
        val co = countobj
        val cc = countco
        if (co != null && cc != null && count > 1) {
            var id = -1
            for (i in 0 until 10) {
                if (count >= cc[i] && cc[i] != 0) {
                    id = co[i]
                }
            }
            if (id != -1) {
                return list(id).getModelLit(1)
            }
        }

        modelCache.find(id.toLong())?.let { return it }

        val model = Model.loadModel(model) ?: return null

        if (resizex != 128 || resizey != 128 || resizez != 128) {
            model.resize(resizex, resizey, resizez)
        }

        val rs = recolS
        val rd = recolD
        if (rs != null && rd != null) {
            for (i in rs.indices) {
                model.recolour(rs[i], rd[i])
            }
        }

        model.calculateNormals(ambient + 64, contrast + 768, -50, -10, -50, true)
        model.useAABBMouseCheck = true

        modelCache.put(model, id.toLong())
        return model
    }

    companion object {

        /** TS `ObjType.modelCache` (static LRU 50, keyed by obj id). */
        private var iconCache: rs.lostcity.client377.game.datastruct.LruCache<IconNode>? = null

        /** LRU node so the icon cache can unlink (Linkable2). */
        class IconNode(val icon: rs.lostcity.client377.game.graphics.Pix32?) :
            rs.lostcity.client377.game.datastruct.Linkable2()

        /**
         * TS `ObjType.getSprite`: render the 32x32 inventory icon, palette-
         * indexed into a fresh [rs.lostcity.client377.game.graphics.Pix32]'s
         * own data (the model render targets it via Pix2D, then restore).
         */
        @Suppress("MagicNumber")
        fun getSprite(id: Int, countIn: Int, outlineRgb: Int): rs.lostcity.client377.game.graphics.Pix32? {
            var cache = iconCache
            if (cache == null) {
                cache = rs.lostcity.client377.game.datastruct.LruCache(100)
                iconCache = cache
            }
            val cacheKey = (id.toLong() shl 20) + (if (outlineRgb == 0) 0L else outlineRgb.toLong() + 1L)
            if (outlineRgb == 0) {
                val hit = cache.find(cacheKey)?.icon
                if (hit != null && (hit.ohi == countIn || hit.ohi == -1)) {
                    return if (hit.owi == 0) null else hit
                }
            }

            var obj = list(id)
            var count = countIn
            if (obj.countobj == null) {
                count = -1
            }
            val countobj = obj.countobj
            val countco = obj.countco
            if (countobj != null && countco != null && count > 1) {
                var next = -1
                for (i in 0 until 10) {
                    if (count >= countco[i] && countco[i] != 0) {
                        next = countobj[i]
                    }
                }
                if (next != -1) {
                    obj = list(next)
                }
            }

            val model = obj.getModelLit(1) ?: return null

            var linkedIcon: rs.lostcity.client377.game.graphics.Pix32? = null
            if (obj.certtemplate != -1) {
                linkedIcon = getSprite(obj.certlink, 10, -1)
                if (linkedIcon == null) {
                    return null
                }
            }

            val icon = rs.lostcity.client377.game.graphics.Pix32(32, 32)
            val cx = rs.lostcity.client377.game.dash3d.Pix3D.originX
            val cy = rs.lostcity.client377.game.dash3d.Pix3D.originY
            val loff = rs.lostcity.client377.game.dash3d.Pix3D.scanline
            val pdata = rs.lostcity.client377.game.graphics.Pix2D.pixels
            val pw = rs.lostcity.client377.game.graphics.Pix2D.width
            val ph = rs.lostcity.client377.game.graphics.Pix2D.height
            val cl = rs.lostcity.client377.game.graphics.Pix2D.clipMinX
            val cr = rs.lostcity.client377.game.graphics.Pix2D.clipMaxX
            val ct = rs.lostcity.client377.game.graphics.Pix2D.clipMinY
            val cb = rs.lostcity.client377.game.graphics.Pix2D.clipMaxY

            rs.lostcity.client377.game.dash3d.Pix3D.lowDetail = false
            rs.lostcity.client377.game.graphics.Pix2D.setPixels(icon.data, 32, 32)
            rs.lostcity.client377.game.graphics.Pix2D.fillRect(0, 0, 32, 32, rs.lostcity.client377.game.graphics.Colour.BLACK)
            rs.lostcity.client377.game.dash3d.Pix3D.setRenderClipping()

            var zoom = obj.zoom2d
            if (outlineRgb == -1) {
                zoom = (zoom * 1.5).toInt()
            } else if (outlineRgb > 0) {
                zoom = (zoom * 1.04).toInt()
            }
            val sinPitch = (rs.lostcity.client377.game.dash3d.Pix3D.sinTable[obj.xan2d] * zoom) shr 16
            val cosPitch = (rs.lostcity.client377.game.dash3d.Pix3D.cosTable[obj.xan2d] * zoom) shr 16
            model.objRender(
                0, obj.yan2d, obj.zan2d, obj.xan2d, obj.xof2d,
                sinPitch + (model.minY / 2) + obj.yof2d, cosPitch + obj.yof2d,
            )

            val data = icon.data
            for (x in 31 downTo 0) {
                for (y in 31 downTo 0) {
                    if (data[x + y * 32] != 0) {
                        continue
                    }
                    if (x > 0 && data[x + y * 32 - 1] > 1) {
                        data[x + y * 32] = 1
                    } else if (y > 0 && data[x + (y - 1) * 32] > 1) {
                        data[x + y * 32] = 1
                    } else if (x < 31 && data[x + y * 32 + 1] > 1) {
                        data[x + y * 32] = 1
                    } else if (y < 31 && data[x + (y + 1) * 32] > 1) {
                        data[x + y * 32] = 1
                    }
                }
            }
            if (outlineRgb > 0) {
                for (x in 31 downTo 0) {
                    for (y in 31 downTo 0) {
                        if (data[x + y * 32] != 0) {
                            continue
                        }
                        if (x > 0 && data[x + y * 32 - 1] == 1) {
                            data[x + y * 32] = outlineRgb
                        } else if (y > 0 && data[x + (y - 1) * 32] == 1) {
                            data[x + y * 32] = outlineRgb
                        } else if (x < 31 && data[x + y * 32 + 1] == 1) {
                            data[x + y * 32] = outlineRgb
                        } else if (y < 31 && data[x + (y + 1) * 32] == 1) {
                            data[x + y * 32] = outlineRgb
                        }
                    }
                }
            }

            rs.lostcity.client377.game.dash3d.Pix3D.originX = cx
            rs.lostcity.client377.game.dash3d.Pix3D.originY = cy
            rs.lostcity.client377.game.dash3d.Pix3D.scanline = loff
            rs.lostcity.client377.game.graphics.Pix2D.setPixels(pdata, pw, ph)
            rs.lostcity.client377.game.graphics.Pix2D.setClipping(cl, ct, cr, cb)

            icon.ohi = count
            cache.put(IconNode(icon), cacheKey)
            return icon
        }

        val modelCache = rs.lostcity.client377.game.datastruct.LruCache<Model>(50)
        var numDefinitions = 0
            private set
        private var idx: IntArray? = null
        private var dat: Packet? = null
        private val recent = arrayOfNulls<ObjType>(10)
        private var recentPos = 0
        var memServer = true
            private set

        fun init(config: JagFile, members: Boolean) {
            memServer = members

            dat = Packet(config.read("obj.dat") ?: throw IllegalArgumentException("missing obj.dat"))
            val index = Packet(config.read("obj.idx") ?: throw IllegalArgumentException("missing obj.idx"))

            numDefinitions = index.g2()
            val offs = IntArray(numDefinitions)

            var offset = 2
            for (id in 0 until numDefinitions) {
                offs[id] = offset
                offset += index.g2()
            }
            idx = offs

            for (id in 0 until 10) {
                recent[id] = ObjType()
            }
        }

        fun list(id: Int): ObjType {
            val idx = this.idx ?: throw IllegalStateException("ObjType not initialized")
            val dat = this.dat ?: throw IllegalStateException("ObjType not initialized")

            for (i in 0 until 10) {
                recent[i]?.let { if (it.id == id) return it }
            }

            // Guard against garbage ids (e.g. from a desynced zone packet): never
            // decode out-of-range data, which could overrun and freeze the client.
            if (id < 0 || id >= numDefinitions) {
                val fallback = recent[0] ?: ObjType().also { recent[0] = it }
                fallback.reset()
                fallback.id = -1
                return fallback
            }

            recentPos = (recentPos + 1) % 10

            val obj = recent[recentPos] ?: ObjType().also { recent[recentPos] = it }
            dat.pos = idx[id]
            obj.id = id
            obj.reset()
            val endPos = if (id + 1 < numDefinitions) idx[id + 1] else dat.data.size
            obj.decode(dat, endPos)

            if (obj.certtemplate != -1) {
                obj.genCert()
            }

            if (!memServer && obj.members) {
                obj.name = "Members Object"
                obj.desc = "Login to a members' server to use this object."
                obj.op = null
                obj.iop = null
            }

            return obj
        }
    }

    private fun reset() {
        model = 0
        name = null
        desc = null
        recolS = null
        recolD = null
        zoom2d = 2000
        xan2d = 0
        yan2d = 0
        zan2d = 0
        xof2d = 0
        yof2d = 0
        stackable = false
        cost = 1
        members = false
        op = null
        iop = null
        manwear = -1
        manwear2 = -1
        manwearOffset = 0
        womanwear = -1
        womanwear2 = -1
        womanwearOffset = 0
        manwear3 = -1
        womanwear3 = -1
        manhead = -1
        manhead2 = -1
        womanhead = -1
        womanhead2 = -1
        countobj = null
        countco = null
        certlink = -1
        certtemplate = -1
        resizex = 128
        resizey = 128
        resizez = 128
        ambient = 0
        contrast = 0
        team = 0
    }

    fun decode(dat: Packet, endPos: Int = Int.MAX_VALUE) {
        while (true) {
            if (dat.pos >= endPos || dat.pos >= dat.data.size) {
                break
            }
            val code = dat.g1()
            if (code == 0) {
                break
            }

            if (code == 1) {
                model = dat.g2()
            } else if (code == 2) {
                name = dat.gjstr()
            } else if (code == 3) {
                desc = dat.gjstr()
            } else if (code == 4) {
                zoom2d = dat.g2()
            } else if (code == 5) {
                xan2d = dat.g2()
            } else if (code == 6) {
                yan2d = dat.g2()
            } else if (code == 7) {
                xof2d = dat.g2b()
            } else if (code == 8) {
                yof2d = dat.g2b()
            } else if (code == 10) {
                dat.pos += 2
            } else if (code == 11) {
                stackable = true
            } else if (code == 12) {
                cost = dat.g4()
            } else if (code == 16) {
                members = true
            } else if (code == 23) {
                manwear = dat.g2()
                manwearOffset = dat.g1b()
            } else if (code == 24) {
                manwear2 = dat.g2()
            } else if (code == 25) {
                womanwear = dat.g2()
                womanwearOffset = dat.g1b()
            } else if (code == 26) {
                womanwear2 = dat.g2()
            } else if (code in 30 until 35) {
                val op = this.op ?: arrayOfNulls<String>(5).also { this.op = it }
                op[code - 30] = dat.gjstr()
                if (op[code - 30]?.lowercase() == "hidden") {
                    op[code - 30] = null
                }
            } else if (code in 35 until 40) {
                val iop = this.iop ?: arrayOfNulls<String>(5).also { this.iop = it }
                iop[code - 35] = dat.gjstr()
            } else if (code == 40) {
                val count = dat.g1()
                val recolS = IntArray(count).also { this.recolS = it }
                val recolD = IntArray(count).also { this.recolD = it }
                for (i in 0 until count) {
                    recolS[i] = dat.g2()
                    recolD[i] = dat.g2()
                }
            } else if (code == 78) {
                manwear3 = dat.g2()
            } else if (code == 79) {
                womanwear3 = dat.g2()
            } else if (code == 90) {
                manhead = dat.g2()
            } else if (code == 91) {
                womanhead = dat.g2()
            } else if (code == 92) {
                manhead2 = dat.g2()
            } else if (code == 93) {
                womanhead2 = dat.g2()
            } else if (code == 95) {
                zan2d = dat.g2()
            } else if (code == 97) {
                certlink = dat.g2()
            } else if (code == 98) {
                certtemplate = dat.g2()
            } else if (code in 100 until 110) {
                var countobj = this.countobj
                var countco = this.countco
                if (countobj == null || countco == null) {
                    countobj = IntArray(10).also { this.countobj = it }
                    countco = IntArray(10).also { this.countco = it }
                }
                countobj[code - 100] = dat.g2()
                countco[code - 100] = dat.g2()
            } else if (code == 110) {
                resizex = dat.g2()
            } else if (code == 111) {
                resizey = dat.g2()
            } else if (code == 112) {
                resizez = dat.g2()
            } else if (code == 113) {
                ambient = dat.g1b()
            } else if (code == 114) {
                contrast = dat.g1b() * 5
            } else if (code == 115) {
                team = dat.g1()
            }
        }
    }

    private fun genCert() {
        val template = list(certtemplate)
        model = template.model
        zoom2d = template.zoom2d
        xan2d = template.xan2d
        yan2d = template.yan2d
        zan2d = template.zan2d
        xof2d = template.xof2d
        yof2d = template.yof2d
        recolS = template.recolS
        recolD = template.recolD

        val link = list(certlink)
        name = link.name
        members = link.members
        cost = link.cost

        var article = "a"
        val c = (link.name ?: "").ifEmpty { "\u0000" }[0]
        if (c == 'A' || c == 'E' || c == 'I' || c == 'O' || c == 'U') {
            article = "an"
        }
        desc = "Swap this note at any bank for $article ${link.name}."

        stackable = true
    }
}
