package rs.lostcity.client377.game.util

import java.math.BigInteger

/** Port of `util/JsUtil.ts` — TS bigints become [BigInteger]; browser-only helpers dropped. */
object JsUtil {

    fun arraycopy(src: IntArray, srcPos: Int, dst: IntArray, dstPos: Int, length: Int) {
        var s = srcPos
        var d = dstPos
        var n = length
        while (n > 0) {
            dst[d++] = src[s++]
            n--
        }
    }

    fun arraycopy(src: ByteArray, srcPos: Int, dst: ByteArray, dstPos: Int, length: Int) {
        var s = srcPos
        var d = dstPos
        var n = length
        while (n > 0) {
            dst[d++] = src[s++]
            n--
        }
    }

    /** Signed two's complement, like `BigInt.asIntN(len*8, …)`. */
    fun bytesToBigInt(bytes: ByteArray): BigInteger = BigInteger(bytes)

    /** Minimal two's-complement encoding (sign byte when high bit set), like the TS version. */
    fun bigIntToBytes(bigInt: BigInteger): ByteArray = bigInt.toByteArray()

    fun bigIntModPow(base: BigInteger, exponent: BigInteger, modulus: BigInteger): BigInteger =
        base.mod(modulus).modPow(exponent, modulus)

    /** `(int) (((long) a * (long) b) >> 16)`. */
    fun mulShift16(a: Int, b: Int): Int = (a.toLong() * b.toLong() shr 16).toInt()
}
