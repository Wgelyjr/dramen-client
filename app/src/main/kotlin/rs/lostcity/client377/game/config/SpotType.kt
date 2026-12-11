package rs.lostcity.client377.game.config

import rs.lostcity.client377.game.datastruct.LruCache
import rs.lostcity.client377.game.dash3d.Model
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/**
 * Port of `config/SpotType.ts`. [seq] is resolved at decode time exactly like
 * the TS (`SeqType.list` must be initialised first — the engine sends configs
 * in that order; null otherwise and spotanim model building skips the frame).
 */
class SpotType {

    var id = 0
    var model = 0
    var anim = -1
    var seq: SeqType? = null
    var recolS = IntArray(6)
    var recolD = IntArray(6)
    var resizeh = 128
    var resizev = 128
    var angle = 0
    var ambient = 0
    var contrast = 0

    companion object {
        /** TS `SpotType.modelCache` (LRU 30). */
        val modelCache = LruCache<Model>(30)

        var numDefinitions = 0
            private set
        lateinit var list: Array<SpotType>

        fun init(config: JagFile) {
            val dat = Packet(config.read("spotanim.dat") ?: throw IllegalArgumentException("missing spotanim.dat"))
            numDefinitions = dat.g2()
            list = Array(numDefinitions) { SpotType() }
            for (id in 0 until numDefinitions) {
                list[id].id = id
                list[id].decode(dat)
            }
        }
    }

    /** TS `SpotType.getTempModel2`: cached spotanim base model (recoloured). */
    fun getTempModel2(): Model? {
        modelCache.find(id.toLong())?.let { return it }

        val model = Model.loadModel(this.model and 0xffff) ?: run {
            android.util.Log.i("LC377DBG", "spotanim $id model ${this.model and 0xffff} miss (requested)")
            return null
        }

        for (i in 0 until 6) {
            if (recolS[0] != 0) {
                model.recolour(recolS[i], recolD[i])
            }
        }

        modelCache.put(model, id.toLong())
        return model
    }

    fun decode(dat: Packet) {
        while (true) {
            val code = dat.g1()
            if (code == 0) {
                break
            }

            if (code == 1) {
                model = dat.g2()
            } else if (code == 2) {
                anim = dat.g2()

                // TS: resolve only if SeqType.list already exists (init order)
                seq = runCatching { SeqType.list[anim] }.getOrNull()
            } else if (code == 4) {
                resizeh = dat.g2()
            } else if (code == 5) {
                resizev = dat.g2()
            } else if (code == 6) {
                angle = dat.g2()
            } else if (code == 7) {
                ambient = dat.g1()
            } else if (code == 8) {
                contrast = dat.g1()
            } else if (code in 40 until 50) {
                recolS[code - 40] = dat.g2()
            } else if (code in 50 until 60) {
                recolD[code - 50] = dat.g2()
            }
        }
    }
}
