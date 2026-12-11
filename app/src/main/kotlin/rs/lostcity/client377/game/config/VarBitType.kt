package rs.lostcity.client377.game.config

import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/** Port of `config/VarBitType.ts`. */
class VarBitType {

    var basevar = -1
    var startbit = 0
    var endbit = 0
    var debugname: String? = null

    companion object {
        var numDefinitions = 0
            private set
        lateinit var list: Array<VarBitType>

        fun init(config: JagFile) {
            val dat = Packet(config.read("varbit.dat") ?: throw IllegalArgumentException("missing varbit.dat"))
            numDefinitions = dat.g2()
            list = Array(numDefinitions) { VarBitType() }
            for (id in 0 until numDefinitions) {
                list[id].decode(dat)
            }
            // TS logs 'varbit load mismatch' when dat.pos != dat.data.length
        }
    }

    fun decode(dat: Packet) {
        while (true) {
            val code = dat.g1()
            if (code == 0) {
                break
            }

            if (code == 1) {
                basevar = dat.g2()
                startbit = dat.g1()
                endbit = dat.g1()
            } else if (code == 10) {
                debugname = dat.gjstr()
            } else if (code == 2) {
                // server-side
            } else if (code == 3) {
                dat.pos += 4
            } else if (code == 4) {
                dat.pos += 4
            }
        }
    }
}
