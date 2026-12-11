package rs.lostcity.client377.game.graphics

import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/** Port of `graphics/Pix8.ts` — paletted (indexed) sprite. */
class Pix8(
    private var wiInit: Int,
    private var hiInit: Int,
    val bpal: IntArray,
) {

    var data: ByteArray = ByteArray(wiInit * hiInit)
    var wi = wiInit
    var hi = hiInit
    var xof = 0
    var yof = 0
    var owi = wiInit
    var ohi = hiInit

    companion object {
        /** Physical sprite ceiling (RS art peaks ~500x500; 4M px is generous). */
        private const val MAX_PIX8_PIXELS = 4_000_000L

        fun depack(jag: JagFile, name: String, sprite: Int = 0): Pix8 {
            val dat = Packet(jag.read("$name.dat") ?: throw IllegalArgumentException("missing $name.dat"))
            val index = Packet(jag.read("index.dat") ?: throw IllegalArgumentException("missing index.dat"))

            index.pos = dat.g2()
            val owi = index.g2()
            val ohi = index.g2()

            val bpalCount = index.g1()
            val bpal = IntArray(bpalCount)

            for (i in 0 until bpalCount - 1) {
                bpal[i + 1] = index.g3()
            }

            for (i in 0 until sprite) {
                index.pos += 2
                // TS reads g2() TWICE here (two 16-bit values multiplied,
                // pos advances 4). Long math: Int wrap made out-of-range
                // walks look negative and slip past the range check below
                // (v0.30.7 device OOM, #26).
                val a = index.g2()
                val b = index.g2()
                val datNext = dat.pos.toLong() + a.toLong() * b.toLong()
                if (datNext > dat.data.size || datNext < 0) {
                    throw IllegalStateException("sprite $name out of range")
                }
                dat.pos = datNext.toInt()
                index.pos += 1
            }

            if (dat.pos > dat.data.size || index.pos > index.data.size) {
                throw IllegalStateException("sprite $name out of range")
            }

            val xof = index.g1()
            val yof = index.g1()
            val wi = index.g2()
            val hi = index.g2()

            if (wi <= 0 || hi <= 0 || wi.toLong() * hi.toLong() > MAX_PIX8_PIXELS) {
                throw IllegalStateException("sprite $name#$sprite bad dimensions ${wi}x$hi")
            }
            val image = Pix8(wi, hi, bpal)
            image.xof = xof
            image.yof = yof
            image.owi = owi
            image.ohi = ohi

            val encoding = index.g1()
            if (encoding == 0) {
                for (i in 0 until image.wi * image.hi) {
                    image.data[i] = dat.g1b().toByte()
                }
            } else if (encoding == 1) {
                for (x in 0 until image.wi) {
                    for (y in 0 until image.hi) {
                        image.data[x + y * image.wi] = dat.g1b().toByte()
                    }
                }
            }

            return image
        }
    }

    fun halveSize() {
        owi /= 2
        ohi /= 2

        val pixels = ByteArray(owi * ohi)
        var off = 0
        for (y in 0 until hi) {
            for (x in 0 until wi) {
                pixels[((x + xof) shr 1) + ((y + yof) shr 1) * owi] = data[off++]
            }
        }

        data = pixels
        wi = owi
        hi = ohi
        xof = 0
        yof = 0
    }

    fun trim() {
        if (wi == owi && hi == ohi) {
            return
        }

        val pixels = ByteArray(owi * ohi)
        var off = 0
        for (y in 0 until hi) {
            for (x in 0 until wi) {
                pixels[x + xof + (y + yof) * owi] = data[off++]
            }
        }

        data = pixels
        wi = owi
        hi = ohi
        xof = 0
        yof = 0
    }

    fun rgbAdjust(r: Int, g: Int, b: Int) {
        for (i in bpal.indices) {
            var red = bpal[i] shr 16 and 0xff
            red += r
            if (red < 0) {
                red = 0
            } else if (red > 255) {
                red = 255
            }

            var green = bpal[i] shr 8 and 0xff
            green += g
            if (green < 0) {
                green = 0
            } else if (green > 255) {
                green = 255
            }

            var blue = bpal[i] and 0xff
            blue += b
            if (blue < 0) {
                blue = 0
            } else if (blue > 255) {
                blue = 255
            }

            bpal[i] = (red shl 16) + (green shl 8) + blue
        }
    }

    fun hflip() {
        val pixels = data
        val width = wi
        val height = hi

        for (y in 0 until height) {
            val div = width / 2
            for (x in 0 until div) {
                val off1 = x + y * width
                val off2 = width - x - 1 + y * width

                val tmp = pixels[off1]
                pixels[off1] = pixels[off2]
                pixels[off2] = tmp
            }
        }

        xof = owi - wi - xof
    }

    fun vflip() {
        val pixels = data
        val width = wi
        val height = hi

        for (y in 0 until height / 2) {
            for (x in 0 until width) {
                val off1 = x + y * width
                val off2 = x + (height - y - 1) * width

                val tmp = pixels[off1]
                pixels[off1] = pixels[off2]
                pixels[off2] = tmp
            }
        }

        yof = ohi - hi - yof
    }

    fun plotSprite(x: Int, y: Int) {
        var xv = x + xof
        var yv = y + yof

        var dstOff = xv + yv * Pix2D.width
        var srcOff = 0
        var h = hi
        var w = wi
        var dstStep = Pix2D.width - w
        var srcStep = 0

        if (yv < Pix2D.clipMinY) {
            val cutoff = Pix2D.clipMinY - yv
            h -= cutoff
            yv = Pix2D.clipMinY
            srcOff += cutoff * w
            dstOff += cutoff * Pix2D.width
        }

        if (yv + h > Pix2D.clipMaxY) {
            h -= yv + h - Pix2D.clipMaxY
        }

        if (xv < Pix2D.clipMinX) {
            val cutoff = Pix2D.clipMinX - xv
            w -= cutoff
            xv = Pix2D.clipMinX
            srcOff += cutoff
            dstOff += cutoff
            srcStep += cutoff
            dstStep += cutoff
        }

        if (xv + w > Pix2D.clipMaxX) {
            val cutoff = xv + w - Pix2D.clipMaxX
            w -= cutoff
            srcStep += cutoff
            dstStep += cutoff
        }

        if (w > 0 && h > 0) {
            plot(w, h, data, srcOff, srcStep, Pix2D.pixels, dstOff, dstStep)
        }
    }

    private fun plot(w: Int, h: Int, src: ByteArray, srcOffIn: Int, srcStep: Int, dst: IntArray, dstOffIn: Int, dstStepIn: Int) {
        var srcOff = srcOffIn
        var dstOff = dstOffIn
        var dstStep = dstStepIn
        val qw = -(w shr 2)
        val rem = -(w and 0x3)

        for (y in -h until 0) {
            var q = qw
            while (q < 0) {
                var palIndex = src[srcOff++].toInt()
                if (palIndex == 0) dstOff++ else dst[dstOff++] = bpal[palIndex and 0xff]
                palIndex = src[srcOff++].toInt()
                if (palIndex == 0) dstOff++ else dst[dstOff++] = bpal[palIndex and 0xff]
                palIndex = src[srcOff++].toInt()
                if (palIndex == 0) dstOff++ else dst[dstOff++] = bpal[palIndex and 0xff]
                palIndex = src[srcOff++].toInt()
                if (palIndex == 0) dstOff++ else dst[dstOff++] = bpal[palIndex and 0xff]
                q++
            }

            var r = rem
            while (r < 0) {
                val palIndex = src[srcOff++].toInt()
                if (palIndex == 0) dstOff++ else dst[dstOff++] = bpal[palIndex and 0xff]
                r++
            }

            dstOff += dstStep
            srcOff += srcStep
        }
    }
}
