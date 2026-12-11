package rs.lostcity.client377.game.config

import rs.lostcity.client377.game.dash3d.Model
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/**
 * Port of `config/IdkType.ts`. dash3d model helpers (`checkModel`,
 * `getModelNoCheck`, `checkHead`, `getHeadNoCheck`) deferred with the
 * renderer (PORTING.md).
 */
class IdkType {

    var part = -1
    var model: IntArray? = null
    var recolS = IntArray(6)
    var recolD = IntArray(6)
    var head = IntArray(5).also { it.fill(-1) }
    var disable = false

    /** TS `IdkType.checkModel`: are all body-part models downloaded? */
    fun checkModel(): Boolean {
        val models = model ?: return true
        for (i in models.indices) {
            if (Model.loadModel(models[i]) == null) {
                return false
            }
        }
        return true
    }

    /** TS `IdkType.checkHead`: are all head-model parts downloaded? */
    fun checkHead(): Boolean {
        for (i in head.indices) {
            if (head[i] != -1 && Model.loadModel(head[i]) == null) {
                return false
            }
        }
        return true
    }

    /** TS `IdkType.getHeadNoCheck`: combine the head models, recolour. */
    fun getHeadNoCheck(): Model? {
        val loaded = arrayOfNulls<Model>(5)
        var count = 0
        for (i in 0 until 5) {
            if (head[i] != -1) {
                loaded[count++] = Model.loadModel(head[i])
            }
        }
        if (count == 0) {
            return null
        }
        val model = Model.combineForAnim(loaded, count) ?: return null
        for (i in 0 until 6) {
            if (recolS[i] == 0) break
            model.recolour(recolS[i], recolD[i])
        }
        return model
    }

    /** TS `IdkType.getModelNoCheck`: combine body-part models, recolour. */
    fun getModelNoCheck(): Model? {
        val ids = model ?: return null

        val loaded = arrayOfNulls<Model>(ids.size)
        for (i in ids.indices) {
            loaded[i] = Model.loadModel(ids[i])
        }

        val model = if (ids.size == 1) {
            loaded[0]
        } else {
            Model.combineForAnim(loaded, ids.size)
        }

        for (i in 0 until 6) {
            if (recolS[i] == 0) break
            model?.recolour(recolS[i], recolD[i])
        }

        return model
    }

    companion object {
        var numDefinitions = 0
            private set
        lateinit var list: Array<IdkType>

        fun init(config: JagFile) {
            val dat = Packet(config.read("idk.dat") ?: throw IllegalArgumentException("missing idk.dat"))
            numDefinitions = dat.g2()
            list = Array(numDefinitions) { IdkType() }
            for (id in 0 until numDefinitions) {
                list[id].decode(dat)
            }
        }
    }

    fun decode(dat: Packet) {
        while (true) {
            val code = dat.g1()
            if (code == 0) {
                break
            }

            if (code == 1) {
                part = dat.g1()
            } else if (code == 2) {
                val count = dat.g1()
                val model = IntArray(count).also { this.model = it }
                for (i in 0 until count) {
                    model[i] = dat.g2()
                }
            } else if (code == 3) {
                disable = true
            } else if (code in 40 until 50) {
                recolS[code - 40] = dat.g2()
            } else if (code in 50 until 60) {
                recolD[code - 50] = dat.g2()
            } else if (code in 60 until 70) {
                head[code - 60] = dat.g2()
            }
        }
    }
}
