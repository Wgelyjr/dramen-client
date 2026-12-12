package rs.lostcity.client377.game.io

/** ISAAC stream cipher (port of `io/Isaac.ts`); 377 login stream encryption. */
open class Isaac(seed: IntArray) {

    private var count: Int = 0
    private val rsl = IntArray(256)
    private val mem = IntArray(256)
    private var a: Int = 0
    private var b: Int = 0
    private var c: Int = 0

    init {
        for (i in seed.indices) {
            rsl[i] = seed[i]
        }
        init()
    }

    open val nextInt: Int
        get() {
            if (count-- == 0) {
                isaac()
                count = 255
            }
            return rsl[count]
        }

    private fun init() {
        val golden = 0x9e3779b9.toInt()
        var a = golden
        var b = golden
        var c = golden
        var d = golden
        var e = golden
        var f = golden
        var g = golden
        var h = golden

        repeat(4) {
            a = a xor (b shl 11); d += a; b += c
            b = b xor (c ushr 2); e += b; c += d
            c = c xor (d shl 8); f += c; d += e
            d = d xor (e ushr 16); g += d; e += f
            e = e xor (f shl 10); h += e; f += g
            f = f xor (g ushr 4); a += f; g += h
            g = g xor (h shl 8); b += g; h += a
            h = h xor (a ushr 9); c += h; a += b
        }

        var pass = 0
        while (pass < 2) {
            var i = 0
            while (i < 256) {
                val src = if (pass == 0) rsl else mem
                a += src[i]; b += src[i + 1]; c += src[i + 2]; d += src[i + 3]
                e += src[i + 4]; f += src[i + 5]; g += src[i + 6]; h += src[i + 7]

                a = a xor (b shl 11); d += a; b += c
                b = b xor (c ushr 2); e += b; c += d
                c = c xor (d shl 8); f += c; d += e
                d = d xor (e ushr 16); g += d; e += f
                e = e xor (f shl 10); h += e; f += g
                f = f xor (g ushr 4); a += f; g += h
                g = g xor (h shl 8); b += g; h += a
                h = h xor (a ushr 9); c += h; a += b

                mem[i] = a; mem[i + 1] = b; mem[i + 2] = c; mem[i + 3] = d
                mem[i + 4] = e; mem[i + 5] = f; mem[i + 6] = g; mem[i + 7] = h
                i += 8
            }
            pass++
        }

        isaac()
        count = 256
    }

    fun isaac() {
        c++
        b += c

        for (i in 0 until 256) {
            val x = mem[i]

            when (i and 3) {
                0 -> a = a xor (a shl 13)
                1 -> a = a xor (a ushr 6)
                2 -> a = a xor (a shl 2)
                else -> a = a xor (a ushr 16)
            }

            a += mem[(i + 128) and 0xff]

            val y = mem[(x ushr 2) and 0xff] + a + b
            mem[i] = y
            b = mem[((y ushr 8) ushr 2) and 0xff] + x
            rsl[i] = b
        }
    }
}
