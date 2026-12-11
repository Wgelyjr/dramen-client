package rs.lostcity.client377.game.config

import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/** Port of `config/VarpType.ts`. */
class VarpType {

    var clientcode = 0

    companion object {
        var numDefinitions = 0
            private set
        lateinit var list: Array<VarpType>

        fun init(config: JagFile) {
            val dat = Packet(config.read("varp.dat") ?: throw IllegalArgumentException("missing varp.dat"))
            numDefinitions = dat.g2()
            list = Array(numDefinitions) { VarpType() }
            for (id in 0 until numDefinitions) {
                list[id].decode(dat)
            }
            // TS logs 'varptype load mismatch' when dat.pos != dat.data.length
        }
    }

    fun decode(dat: Packet) {
        while (true) {
            val code = dat.g1()
            if (code == 0) {
                break
            }

            if (code == 1) {
                dat.pos += 1
            } else if (code == 2) {
                dat.pos += 1
            } else if (code == 3) {
                // server-side
            } else if (code == 4) {
                // server-side
            } else if (code == 5) {
                clientcode = dat.g2()
            } else if (code == 6) {
                // server-side
            } else if (code == 7) {
                dat.pos += 4
            } else if (code == 8) {
                // server-side
            } else if (code == 10) {
                dat.gjstr()
            } else if (code == 11) {
                // server-side
            } else if (code == 12) {
                dat.pos += 4
            } else if (code == 13) {
                // server-side
            }
        }
    }
}
