package rs.lostcity.client377.game.client

import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32

/**
 * Pixel-region assertions for rendered frames (v0.28.12 canvas-probe
 * harness): crop, hash and diff rectangles of an ARGB8888 frame so a test
 * can pin *one tile* or *one entity's limb box* instead of the whole
 * canvas. A region hash equal across two frames means "nothing moved in
 * that box"; a non-null [bbox] between animation frames means "the
 * animation animated right there" — the invariant that would have caught
 * the v0.28.11 anim freeze (frames decoded, limbs never moved).
 *
 * Frames are always produced by a **full render then crop**: the classic
 * projection centres the camera at `origin = viewport/2`, so rendering a
 * small viewport does not show a window into the big one — it shows a
 * different camera. Cropping after a full render is the faithful probe.
 */
object CanvasProbe {

    /** Row-major crop of (x,y,w,h) from a [width]x[height] frame. */
    fun crop(frame: IntArray, width: Int, x: Int, y: Int, w: Int, h: Int): IntArray {
        require(x >= 0 && y >= 0 && w > 0 && h > 0)
        require(x + w <= width && y + h <= (frame.size + width - 1) / width)
        val out = IntArray(w * h)
        for (row in 0 until h) {
            System.arraycopy(frame, (y + row) * width + x, out, row * w, w)
        }
        return out
    }

    /** FNV-1a over the buffer's bytes — same recipe as the scene goldens. */
    fun hash(pixels: IntArray): String {
        var h = -2128831035 // 2166136261 unsigned
        for (p in pixels) {
            h = (h xor (p and 0xff)) * 16777619
            h = (h xor ((p ushr 8) and 0xff)) * 16777619
            h = (h xor ((p ushr 16) and 0xff)) * 16777619
            h = (h xor ((p ushr 24) and 0xff)) * 16777619
        }
        return h.toUInt().toString(16)
    }

    fun hash(frame: IntArray, width: Int, x: Int, y: Int, w: Int, h: Int): String =
        hash(crop(frame, width, x, y, w, h))

    /** Changed pixels (exact inequality) between two same-size frames. */
    fun changedCount(a: IntArray, b: IntArray): Int {
        require(a.size == b.size)
        var n = 0
        for (i in a.indices) if (a[i] != b[i]) n++
        return n
    }

    /**
     * Bounding box of pixels that differ between two same-size frames, as
     * `intArrayOf(x, y, w, h)`, or null when identical. Feeding it the crop
     * of an entity's screen box answers "did this animation animate, and
     * where" without diffing the whole canvas.
     */
    fun bbox(a: IntArray, b: IntArray, width: Int): IntArray? {
        require(a.size == b.size)
        var x0 = Int.MAX_VALUE
        var y0 = Int.MAX_VALUE
        var x1 = -1
        var y1 = -1
        for (i in a.indices) {
            if (a[i] != b[i]) {
                val px = i % width
                val py = i / width
                if (px < x0) x0 = px
                if (px > x1) x1 = px
                if (py < y0) y0 = py
                if (py > y1) y1 = py
            }
        }
        return if (x1 < 0) null else intArrayOf(x0, y0, x1 - x0 + 1, y1 - y0 + 1)
    }

    /** Fraction (0..1) of differing pixels inside a region. */
    fun changedFraction(
        a: IntArray,
        b: IntArray,
        width: Int,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
    ): Double {
        var n = 0
        for (row in 0 until h) {
            val base = (y + row) * width + x
            for (col in 0 until w) if (a[base + col] != b[base + col]) n++
        }
        return n.toDouble() / (w * h)
    }

    /** Write an ARGB8888 frame (or crop) as a PNG for eyeballing. */
    fun writePng(file: File, width: Int, height: Int, pixels: IntArray) {
        require(pixels.size >= width * height)
        file.parentFile?.mkdirs()
        val raw = ByteArray(height * (1 + width * 3))
        var o = 0
        for (y in 0 until height) {
            raw[o++] = 0 // filter: none
            for (x in 0 until width) {
                val p = pixels[y * width + x]
                raw[o] = ((p ushr 16) and 0xff).toByte()
                raw[o + 1] = ((p ushr 8) and 0xff).toByte()
                raw[o + 2] = (p and 0xff).toByte()
                o += 3
            }
        }
        DataOutputStream(file.outputStream()).use { out ->
            out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0d, 0x0a, 0x1a.toByte(), 0x0a))
            writeChunk(out, "IHDR", ihdr(width, height))
            val comp = java.io.ByteArrayOutputStream().use { bytes ->
                java.util.zip.DeflaterOutputStream(bytes).use { it.write(raw) }
                bytes.toByteArray()
            }
            writeChunk(out, "IDAT", comp)
            writeChunk(out, "IEND", ByteArray(0))
        }
    }

    private fun ihdr(w: Int, h: Int): ByteArray {
        val b = ByteArray(13)
        b[0] = (w ushr 24).toByte(); b[1] = (w ushr 16).toByte()
        b[2] = (w ushr 8).toByte(); b[3] = w.toByte()
        b[4] = (h ushr 24).toByte(); b[5] = (h ushr 16).toByte()
        b[6] = (h ushr 8).toByte(); b[7] = h.toByte()
        b[8] = 8; b[9] = 2 // bit depth 8, colour type 2 (RGB)
        return b
    }

    private fun writeChunk(out: DataOutputStream, type: String, data: ByteArray) {
        out.writeInt(data.size)
        out.writeBytes(type)
        out.write(data)
        val crc = CRC32()
        crc.update(type.toByteArray())
        crc.update(data)
        out.writeInt(crc.value.toInt())
    }
}
