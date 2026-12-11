package rs.lostcity.client377.game.util

/**
 * Port of `util/JavaRandom.ts` — the java.util.Random LCG. The TS reference
 * keeps the classic 3×16-bit seed state; the single-seed form here is
 * algebraically identical (vectors pinned in `UtilParityTest`). Used by
 * `PixFont` anti-macro text.
 */
class JavaRandom(seedIn: Long = 0) {

    private var seed: Long = (seedIn xor 0x5DEECE66DL) and ((1L shl 48) - 1)

    fun setSeed(seedIn: Long) {
        seed = (seedIn xor 0x5DEECE66DL) and ((1L shl 48) - 1)
    }

    private fun next(bits: Int): Int {
        seed = (seed * 0x5DEECE66DL + 0xBL) and ((1L shl 48) - 1)
        return (seed ushr (48 - bits)).toInt()
    }

    fun nextInt(): Int = next(32)

    fun nextInt(bound: Int): Int {
        require(bound > 0)
        if (bound and -bound == bound) {
            return (bound.toLong() * next(31).toLong() shr 31).toInt()
        }
        while (true) {
            val bits = next(31)
            val value = bits % bound
            if (bits - value + (bound - 1) >= 0) {
                return value
            }
        }
    }
}
