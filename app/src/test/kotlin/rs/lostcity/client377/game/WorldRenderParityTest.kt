package rs.lostcity.client377.game

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test
import rs.lostcity.client377.game.dash3d.Model
import rs.lostcity.client377.game.dash3d.Pix3D
import rs.lostcity.client377.game.graphics.Pix2D
import rs.lostcity.client377.game.graphics.Pix8

/**
 * Golden-fixture parity test for the model world-render pipeline
 * (docs/android-client-plan.md §7.3): decodes every `testdata/models` .bin
 * and replays calculateNormals → light → worldRender ×3 → objRender through
 * the ported [Model] rasterizer, comparing FNV-1a pixel-buffer checksums to
 * `testdata/pix3d/worldrender.txt` (captured by `capture-worldrender.ts`).
 *
 * Camera formulas must stay in sync with the capture script; the centring
 * math mirrors worldRender's own 16.16 fixed-point (all divisions are
 * truncating integer divisions in both languages).
 */
class WorldRenderParityTest {

    private val w = 160
    private val h = 120

    private fun fnvInts(arr: IntArray): String {
        var hsh = 2166136261.toInt()
        for (v in arr) {
            for (shift in 0..24 step 8) {
                hsh = hsh xor (v ushr shift and 0xff)
                hsh *= 16777619
            }
        }
        return hsh.toUInt().toString(16)
    }

    @Test
    fun goldenParity() {
        // testdata/ lives at the repo root; walk up in case a run starts
        // from a nested module dir.
        val root = generateSequence(File(System.getProperty("user.dir")!!)) { it.parentFile }
            .first { File(it, "testdata/pix3d/worldrender.txt").isFile }
        val modelDir = File(root, "testdata/models")
        val golden = File(root, "testdata/pix3d/worldrender.txt").readLines()
            .filter { it.isNotBlank() }
            .map { it.split('\t') }

        // --- renderer state (mirrors capture-worldrender.ts) --------------
        Pix2D.pixels = IntArray(w * h)
        Pix2D.width = w
        Pix2D.height = h
        Pix2D.setClipping(0, 0, w, h)
        Pix3D.setClippingWidthHeight(w, h)
        Pix3D.lowMem = false

        fun rngNext(state: IntArray): Int {
            var s = state[0]
            s = s xor (s shl 13)
            s = s xor (s ushr 17)
            s = s xor (s shl 5)
            state[0] = s
            return s
        }

        val pal = IntArray(128) { ((it * 2097120) xor (it shl 3) xor 0x00ffffff) and 0xffffff }
        pal[0] = 0
        val rng0 = intArrayOf(0x12345678)
        val pix64 = Pix8(64, 64, pal)
        for (i in 0 until 64 * 64) pix64.data[i] = (rngNext(rng0) and 0x7f).toByte()
        val pix128 = Pix8(128, 128, pal)
        for (i in 0 until 128 * 128) pix128.data[i] = (rngNext(rng0) and 0x7f).toByte()
        Pix3D.textures[0] = pix64
        Pix3D.textures[1] = pix128
        Pix3D.numTextures = 2
        Pix3D.initColourTable(1.0)

        // --- models ---------------------------------------------------------
        val ids = modelDir.listFiles { f -> f.name.endsWith(".bin") }!!
            .map { f -> f.nameWithoutExtension.toInt() }
            .sorted()
        Model.meta = arrayOfNulls(ids.max() + 1)

        var row = 0
        for (id in ids) {
            val src = File(modelDir, "$id.bin").readBytes()
            Model.unpack(id, src)
            val model = Model.loadModel(id)
            checkNotNull(model) { "load failed for $id" }
            model.calculateNormals(64, 256, -20, -50, -30, id % 3 == 0)
            model.light(64, 128, -20, -50, -30)

            for (k in 0 until 3) {
                val yaw = (id * 31 + k * 257) and 2047
                val epIdx = 300 + k * 7
                val eyIdx = (k * 97) and 2047
                val sinEP = Pix3D.sinTable[epIdx]
                val cosEP = Pix3D.cosTable[epIdx]
                val sinEY = Pix3D.sinTable[eyIdx]
                val cosEY = Pix3D.cosTable[eyIdx]
                val relZ = if (k == 1) 20 else 400 + ((id + k * 113) % 700)
                val xoff = (((id * 13 + k * 41) % 121) - 60) shr k
                val yoff = ((id * 7 + k * 23) % 61) - 30
                val relXc = -((relZ * sinEY) / cosEY)
                val zPrime = (relZ * cosEY - relXc * sinEY) shr 16
                val relX = relXc + xoff
                val relY = (zPrime * sinEP) / cosEP + yoff
                model.worldRender(yaw, sinEP, cosEP, sinEY, cosEY, relX, relY, relZ, 0)
            }

            assertEquals("WR $id", golden[row++][2], fnvInts(Pix2D.pixels))
            model.objRender(
                (id * 17) and 2047, (id * 29) and 2047, (id % 2) * 300,
                0, 0, 90 + (id * 3 % 40), 450 + (id % 300),
            )
            assertEquals("OR $id", golden[row++][2], fnvInts(Pix2D.pixels))
        }
        assertEquals(golden.size, row)
    }
}
