package rs.lostcity.client377.game.util

import java.math.BigInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Vectors pinned from `webclient289/src/util` (bun, 2026-12-08). */
class UtilParityTest {

    @Test
    fun javaRandomMatchesReference() {
        // [seed, 8× nextInt(), 8× nextInt(100)]
        val vectors = mapOf(
            0L to Pair(
                intArrayOf(-1155484576, -723955400, 1033096058, -1690734402, -1557280266, 1327362106, -1930858313, 502539523),
                intArrayOf(60, 48, 29, 47, 15, 53, 91, 61),
            ),
            1L to Pair(
                intArrayOf(-1155869325, 431529176, 1761283695, 1749940626, 892128508, 155629808, 1429008869, -1465154083),
                intArrayOf(85, 88, 47, 13, 54, 4, 34, 6),
            ),
            123456789L to Pair(
                intArrayOf(-1442945365, -1016548095, 1962592967, 1094656688, 1677212580, 930275108, -458096230, 1827465615),
                intArrayOf(65, 0, 83, 44, 90, 54, 33, 7),
            ),
            -998244353L to Pair(
                intArrayOf(1090496563, 4421699, 1025869719, -337506018, 1377620457, 990505164, 337384218, -240292212),
                intArrayOf(81, 49, 59, 39, 28, 82, 9, 42),
            ),
            42L to Pair(
                intArrayOf(-1170105035, 234785527, -1360544799, 205897768, 1325939940, -248792245, 1190043011, -1255373459),
                intArrayOf(30, 63, 48, 84, 70, 25, 5, 18),
            ),
            1700000000000L to Pair(
                intArrayOf(322873731, -1198916215, 1986247261, 1726105341, 427204810, 797657009, -1907304961, 840871692),
                intArrayOf(65, 40, 30, 70, 5, 4, 67, 46),
            ),
        )
        for ((seed, expected) in vectors) {
            val r = JavaRandom(seed)
            val full = IntArray(8) { r.nextInt() }
            assertArrayEquals("nextInt seed=$seed", expected.first, full)
            val r2 = JavaRandom(seed)
            val bounded = IntArray(8) { r2.nextInt(100) }
            assertArrayEquals("nextInt(100) seed=$seed", expected.second, bounded)
        }
    }

    @Test
    fun jsUtilHelpers() {
        // (180 * 218453) = 39321540 → >>16 = 599 (floor); negative → floor −600
        assertEquals(599, JsUtil.mulShift16(180, 218453))
        assertEquals(-600, JsUtil.mulShift16(-180, 218453))
        // 65535² = 4294836225 fits the long path; >>16 = 65534
        assertEquals(65534, JsUtil.mulShift16(65535, 65535))

        val src = IntArray(10) { it }
        val dst = IntArray(10) { -1 }
        JsUtil.arraycopy(src, 2, dst, 5, 4)
        assertArrayEquals(intArrayOf(-1, -1, -1, -1, -1, 2, 3, 4, 5, -1), dst)

        // bigint interop: two's-complement round-trip
        val big = BigInteger("123456789012345678901234567890")
        assertArrayEquals(big.toByteArray(), JsUtil.bigIntToBytes(JsUtil.bytesToBigInt(big.toByteArray())))
        assertEquals(big, JsUtil.bytesToBigInt(JsUtil.bigIntToBytes(big)))

        // modPow vs the TS schoolbook loop (values from the login RSA shape)
        val base = BigInteger("745893475982374598237459823")
        val exp = BigInteger("65537")
        val mod = BigInteger("99999999999999999999999999")
        assertEquals(base.mod(mod).modPow(exp, mod), JsUtil.bigIntModPow(base, exp, mod))
    }

    @Test
    fun arrayFactories() {
        val m = Arrays.int32Array2d(3, 4)
        assertEquals(3, m.size)
        assertEquals(4, m[0].size)
        assertEquals(0, m[2][3])
        val b = Arrays.uint8Array3d(2, 3, 4)
        assertEquals(4, b[1][2].size)
        val t = Arrays.typed2d(2, 2, 'x')
        assertEquals('x', t[1][1])
    }
}
