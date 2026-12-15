package rs.lostcity.client377.game

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import rs.lostcity.client377.game.dash3d.Pix3D
import rs.lostcity.client377.game.graphics.Pix2D
import rs.lostcity.client377.game.graphics.Pix8

/**
 * Golden-fixture parity test for the Pix3D rasterizer port
 * (docs/android-client-plan.md §7.3). Replays the exact case sequence from
 * `webclient289/scripts/capture-pix3d.ts` against the FNV-1a checksums in
 * `testdata/pix3d/golden.txt`: colour/sin/cos/div tables, texture averages,
 * and pixel buffers for flat/gouraud/texture triangles across
 * lowDetail × hclip × trans variants.
 *
 * Determinism contract with the TS capture:
 *  - TS `Math.random()` jitter in initColourTable is pinned to 0.5 there and
 *    neutralised (jitter 0) in the Kotlin port, so colourTable matches.
 *  - The xorshift32 PRNG below matches the TS `makeRng` bit-for-bit
 *    (JS `>>>` and `>>> 0` map to Kotlin `ushr` on unsigned values).
 *
 * Keep CASES and the ri() call order in sync with the capture script.
 */
class Pix3DParityTest {

    private val w = 160
    private val h = 120

    private class Rng(seed: Int) {
        private var s: Int = seed
        fun next(): UInt {
            s = s xor (s shl 13)
            s = s xor (s ushr 17)
            s = s xor (s shl 5)
            return s.toUInt()
        }

        fun ri(lo: Int, hi: Int): Int =
            lo + (next() % (hi - lo + 1).toUInt()).toInt()
    }

    private fun fnv(bytes: ByteArray): String {
        var hsh = 2166136261.toInt()
        for (b in bytes) {
            // JS hashes Uint8 (0..255); Kotlin Byte is signed — mask it
            hsh = hsh xor (b.toInt() and 0xff)
            hsh *= 16777619
        }
        return hsh.toUInt().toString(16)
    }

    private fun fnvInts(arr: IntArray): String {
        val buf = ByteArray(arr.size * 4)
        for (i in arr.indices) {
            buf[i * 4] = (arr[i] and 0xff).toByte()
            buf[i * 4 + 1] = (arr[i] ushr 8 and 0xff).toByte()
            buf[i * 4 + 2] = (arr[i] ushr 16 and 0xff).toByte()
            buf[i * 4 + 3] = (arr[i] ushr 24 and 0xff).toByte()
        }
        return fnv(buf)
    }

    private fun setup() {
        Pix2D.pixels = IntArray(w * h)
        Pix2D.width = w
        Pix2D.height = h
        Pix2D.setClipping(0, 0, w, h)
        Pix3D.setClippingWidthHeight(w, h)
    }

    private fun paint() {
        val px = Pix2D.pixels
        for (y in 0 until h) {
            for (x in 0 until w) {
                px[y * w + x] = (x * 3 + y * 5) and 0xffffff or 0x1000000
            }
        }
    }

    @Test
    fun goldenParity() {
        val golden = (generateSequence(File(System.getProperty("user.dir")!!)) { it.parentFile }
            .map { File(it, "testdata/pix3d/golden.txt") }
            .firstOrNull { it.isFile }
            ?: throw IllegalStateException("testdata/pix3d/golden.txt not found"))
            .readLines()
            .filter { it.isNotBlank() }
            .associate { row ->
                val f = row.split('\t')
                // key: first two fields for TABLE/TEXAVG, all for PIX rows
                if (f[0] == "PIX") {
                    "PIX|${f[1]}|${f[2]}|${f[3]}|${f[4]}" to f[5]
                } else {
                    "${f[0]}|${f[1]}" to f[2]
                }
            }

        fun check(key: String, actual: String, label: String) {
            assertEquals(
                "$label mismatches the TS reference (testdata/pix3d/golden.txt)",
                golden.getValue(key), actual,
            )
        }

        // --- tables ----------------------------------------------------------
        setup()
        Pix3D.lowMem = false
        Pix3D.initColourTable(1.0)
        check("TABLE|sin", fnvInts(Pix3D.sinTable), "sinTable")
        check("TABLE|cos", fnvInts(Pix3D.cosTable), "cosTable")
        check("TABLE|div", fnvInts(Pix3D.divTable), "divTable")
        check("TABLE|div2", fnvInts(Pix3D.divTable2), "divTable2")
        check("TABLE|colour1.00", fnvInts(Pix3D.colourTable), "colourTable@1.00")
        Pix3D.initColourTable(0.85)
        check("TABLE|colour0.85", fnvInts(Pix3D.colourTable), "colourTable@0.85")
        Pix3D.initColourTable(1.15)
        check("TABLE|colour1.15", fnvInts(Pix3D.colourTable), "colourTable@1.15")

        // --- textures ----------------------------------------------------------
        // `texAverage` caches across the JVM; a live-boot test earlier in the
        // run may have populated it from the real texture pack
        Pix3D.texAverage.fill(0)
        val pal = IntArray(128) { ((it * 2097120) xor (it shl 3) xor 0x00ffffff) and 0xffffff }
        pal[0] = 0
        val rng0 = Rng(0x12345678)
        val pix64 = Pix8(64, 64, pal)
        for (i in 0 until 64 * 64) pix64.data[i] = (rng0.next() and 0x7fu).toInt().toByte()
        val pix128 = Pix8(128, 128, pal)
        for (i in 0 until 128 * 128) pix128.data[i] = (rng0.next() and 0x7fu).toInt().toByte()
        Pix3D.textures[0] = pix64
        Pix3D.textures[1] = pix128
        Pix3D.numTextures = 2
        Pix3D.initColourTable(1.0)
        check("TEXAVG|0", Pix3D.getTextureAverage(0).toString(), "getTextureAverage(0)")
        check("TEXAVG|1", Pix3D.getTextureAverage(1).toString(), "getTextureAverage(1)")
        Pix3D.initColourTable(0.85)
        Pix3D.initPool(2)
        Pix3D.clearTexels()

        // --- triangle cases ------------------------------------------------------
        // kind, lowDetail, hclip, trans — keep in sync with capture-pix3d.ts CASES
        val cases = listOf(
            arrayOf("flat", 1, 0, 0), arrayOf("flat", 1, 1, 0),
            arrayOf("flat", 1, 0, 120), arrayOf("flat", 1, 1, 120),
            arrayOf("flat", 0, 0, 0), arrayOf("flat", 0, 1, 0),
            arrayOf("flat", 0, 0, 200), arrayOf("flat", 0, 1, 200),
            arrayOf("gour", 1, 0, 0), arrayOf("gour", 1, 1, 0),
            arrayOf("gour", 1, 0, 120), arrayOf("gour", 1, 1, 120),
            arrayOf("gour", 0, 0, 0), arrayOf("gour", 0, 1, 0),
            arrayOf("gour", 0, 0, 200), arrayOf("gour", 0, 1, 200),
            arrayOf("tex0", 1, 1, 0), arrayOf("tex0", 1, 1, 120),
            arrayOf("tex0", 0, 1, 0),
            arrayOf("tex1", 1, 1, 0), arrayOf("tex1", 1, 1, 120),
            arrayOf("tex1", 0, 1, 0),
        )
        val count = 60

        for (case in cases) {
            val kind = case[0] as String
            val lowDetail = case[1] as Int
            val hclip = case[2] as Int
            val trans = case[3] as Int
            setup()
            paint()
            Pix3D.lowDetail = lowDetail == 1
            Pix3D.hclip = hclip == 1
            Pix3D.trans = trans
            val rng = Rng(0x9e3779b9.toInt())
            for (i in 0 until count) {
                val xlo = if (hclip == 1) -30 else 1
                val xhi = if (hclip == 1) w + 30 else w - 2
                val xA = rng.ri(xlo, xhi); val xB = rng.ri(xlo, xhi); val xC = rng.ri(xlo, xhi)
                val yA = rng.ri(-30, h + 30); val yB = rng.ri(-30, h + 30); val yC = rng.ri(-30, h + 30)
                val cA = rng.ri(0, 65535); val cB = rng.ri(0, 65535); val cC = rng.ri(0, 65535)
                when (kind) {
                    "flat" -> Pix3D.flatTriangle(xA, xB, xC, yA, yB, yC, Pix3D.colourTable[cA])
                    "gour" -> Pix3D.gouraudTriangle(xA, xB, xC, yA, yB, yC, cA, cB, cC)
                    else -> {
                        val tex = if (kind == "tex0") 0 else 1
                        val oX = rng.ri(-64, 64); val oY = rng.ri(-64, 64); val oZ = rng.ri(-64, 64)
                        val txB = rng.ri(-64, 64); val tyB = rng.ri(-64, 64); val tzB = rng.ri(-64, 64)
                        val txC = rng.ri(-64, 64); val tyC = rng.ri(-64, 64); val tzC = rng.ri(-64, 64)
                        Pix3D.textureTriangle(
                            xA, xB, xC, yA, yB, yC, cA, cB, cC,
                            oX, oY, oZ, txB, txC, tyB, tyC, tzB, tzC, tex,
                        )
                    }
                }
            }
            check("PIX|$kind|$lowDetail|$hclip|$trans", fnvInts(Pix2D.pixels), "pixels $kind ld=$lowDetail hclip=$hclip trans=$trans")
        }

        // leave global state neutral for other tests in the JVM
        Pix3D.textures[0] = null
        Pix3D.textures[1] = null
        Pix3D.numTextures = 0
        Pix3D.lowDetail = true
        Pix3D.hclip = false
        Pix3D.trans = 0
    }
}
