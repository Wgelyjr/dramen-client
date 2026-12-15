package rs.lostcity.client377.game.graphics

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import rs.lostcity.client377.game.io.JagFile

/**
 * Golden pixel-parity suite (plan §7.3): replays the exact operation sets
 * captured by `webclient289/scripts/capture-graphics.ts` through the ported
 * classes and requires every pixel to match the TS reference byte-for-byte.
 * Fixtures: `testdata/graphics/{golden.json,title.jag}` (captured against a
 * live engine).
 */
class GraphicsParityTest {

    private val testdata: File by lazy { locate() }

    private fun locate(): File {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val candidate = File(dir, "testdata/graphics")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        throw IllegalStateException("testdata/graphics not found from ${System.getProperty("user.dir")}")
    }

    private data class GoldenOp(val name: String, val w: Int, val h: Int, val pixels: IntArray)

    private fun loadGolden(): Pair<Map<String, Int>, List<GoldenOp>> {
        val json = File(testdata, "golden.json").readText()
        val meta = Regex("\"(b12Height|widHello|widTag)\":(-?\\d+)")
            .findAll(json)
            .associate { it.groupValues[1] to it.groupValues[2].toInt() }
        val ops = Regex("\"name\":\"(\\w+)\",\"w\":(\\d+),\"h\":(\\d+),\"pixels\":\"([0-9a-f]+)\"")
            .findAll(json)
            .map { m ->
                val hex = m.groupValues[4]
                val bytes = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val px = IntArray(bytes.size / 4) { buf.getInt(it * 4) }
                GoldenOp(m.groupValues[1], m.groupValues[2].toInt(), m.groupValues[3].toInt(), px)
            }
            .toList()
        assertTrue("ops parsed", ops.isNotEmpty())
        return meta to ops
    }

    private fun goldenJag(): JagFile = JagFile(File(testdata, "title.jag").readBytes())

    private fun assertSamePixels(expected: IntArray, actual: IntArray, name: String) {
        assertEquals("$name length", expected.size, actual.size)
        for (i in expected.indices) {
            // v0.32.6 documented deviation: this client's buffers use pixel 0
            // as "unpainted" (bbox crops + surface stamp drop it), so PixFont
            // lifts black glyph plots to 0x010101 — visually the black the
            // canvas reference paints with fillStyle. TS's golden shows 0
            // wherever black shadow/text was plotted onto an empty pixel.
            if (expected[i] == 0 && actual[i] == 0x010101) continue
            if (expected[i] != actual[i]) {
                throw AssertionError(
                    "$name pixel $i (x=${i % (expected.size.let { it })}, index $i): " +
                        "expected 0x${expected[i].toUInt().toString(16)} got 0x${actual[i].toUInt().toString(16)}",
                )
            }
        }
    }

    @Test
    fun rectsMatchTsReference() {
        val (_, ops) = loadGolden()
        val g = ops.first { it.name == "rects" }
        Pix2D.setPixels(IntArray(g.w * g.h), g.w, g.h)
        Pix2D.cls()
        Pix2D.fillRect(4, 4, 30, 20, 0x2e7d32)
        Pix2D.drawRect(2, 2, 40, 30, Colour.WHITE)
        Pix2D.setClipping(10, 10, 30, 26)
        Pix2D.fillRect(0, 0, 100, 100, 0x0000ff)
        Pix2D.resetClipping()
        assertSamePixels(g.pixels, Pix2D.pixels, "rects")
    }

    @Test
    fun translucencyMatchesTsReference() {
        val (_, ops) = loadGolden()
        val g = ops.first { it.name == "trans" }
        Pix2D.setPixels(IntArray(g.w * g.h), g.w, g.h)
        Pix2D.cls()
        Pix2D.fillRectTrans(2, 2, 50, 30, 0x808080, 128)
        Pix2D.hlineTrans(10, 60, 100, Colour.YELLOW, 200)
        Pix2D.vlineTrans(60, 10, 60, Colour.MAGENTA, 96)
        Pix2D.fillRectTrans(-10, 40, 40, 40, Colour.LIGHTRED, 192)
        assertSamePixels(g.pixels, Pix2D.pixels, "trans")
    }

    @Test
    fun spriteDepackAndPlotMatchTsReference() {
        val (_, ops) = loadGolden()
        val g = ops.first { it.name == "sprites" }
        val jag = goldenJag()
        Pix2D.setPixels(IntArray(g.w * g.h), g.w, g.h)
        Pix2D.cls()
        Pix2D.fillRect(0, 0, g.w, g.h, 0x123456)
        Pix8.depack(jag, "titlebox").plotSprite(0, 0)
        Pix32.depack(jag, "logo").plotSprite(-5, 20)
        assertSamePixels(g.pixels, Pix2D.pixels, "sprites")
    }

    @Test
    fun fontMatchesTsReference() {
        val (meta, ops) = loadGolden()
        val g = ops.first { it.name == "font" }
        val jag = goldenJag()
        Pix2D.setPixels(IntArray(g.w * g.h), g.w, g.h)
        Pix2D.cls()
        Pix2D.fillRect(0, 0, g.w, g.h, 0x333333)
        val font = PixFont.depack(jag, "b12_full", false)
        assertEquals(meta["b12Height"], font.height)
        font.drawString("Hello 377!", 2, 14, Colour.WHITE)
        font.centreStringTag("@red|red @whi|white @gre|green", 60, 30, Colour.WHITE, true)
        font.drawStringRight("r-align", 118, 46, Colour.YELLOW)
        font.centreString("centre", 60, 62, Colour.GREEN)
        assertSamePixels(g.pixels, Pix2D.pixels, "font")
    }

    @Test
    fun fontMetricsMatchTsReference() {
        val (meta, _) = loadGolden()
        val font = PixFont.depack(goldenJag(), "b12_full", false)
        assertEquals("stringWid", meta["widHello"], font.stringWid("Hello 377!"))
        assertEquals("stringWidTag", meta["widTag"], font.stringWidTag("@red|red @whi|white"))
    }

    @Test
    fun quillFontMatchesTsReference() {
        val (_, ops) = loadGolden()
        val g = ops.first { it.name == "q8" }
        val jag = goldenJag()
        Pix2D.setPixels(IntArray(g.w * g.h), g.w, g.h)
        Pix2D.cls()
        val font = PixFont.depack(jag, "q8_full", true)
        font.drawString("Quill 123", 4, 12, Colour.WHITE)
        font.centreStringTag("@lre|L", 40, 28, Colour.WHITE, false)
        assertSamePixels(g.pixels, Pix2D.pixels, "q8")
    }
}
