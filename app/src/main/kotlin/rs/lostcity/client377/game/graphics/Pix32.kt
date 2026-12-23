package rs.lostcity.client377.game.graphics

import rs.lostcity.client377.game.datastruct.Linkable2
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/**
 * Port of `graphics/Pix32.ts` — true-colour sprite (0xRRGGBB, 0 = transparent).
 * Deviation: TS reaches `Linkable2` through `Pix2D`; the standalone Kotlin
 * port extends it directly (only the LruCache links are used from there).
 */
class Pix32(
    wiInit: Int,
    hiInit: Int,
) : Linkable2() {

    var data: IntArray = IntArray(wiInit * hiInit)
    var wi = wiInit
    var hi = hiInit
    var xof = 0
    var yof = 0
    var owi = wiInit
    var ohi = hiInit

    companion object {
        /** Physical sprite ceiling (see Pix8.depack). */
        private const val MAX_PIX32_PIXELS = 4_000_000L

        fun depack(jag: JagFile, name: String, sprite: Int = 0): Pix32 {
            val dat = Packet(jag.read("$name.dat") ?: throw IllegalArgumentException("missing $name.dat"))
            val index = Packet(jag.read("index.dat") ?: throw IllegalArgumentException("missing index.dat"))

            index.pos = dat.g2()
            val owi = index.g2()
            val ohi = index.g2()

            val bpalCount = index.g1()
            val bpal = IntArray(bpalCount)

            for (i in 0 until bpalCount - 1) {
                bpal[i + 1] = index.g3()
                if (bpal[i + 1] == 0) {
                    bpal[i + 1] = 1
                }
            }

            for (i in 0 until sprite) {
                index.pos += 2
                // Two g2 reads, Long product (see Pix8.depack).
                val a = index.g2()
                val b = index.g2()
                val datNext = dat.pos.toLong() + a.toLong() * b.toLong()
                if (datNext > dat.data.size) {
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

            if (wi <= 0 || hi <= 0 || wi.toLong() * hi.toLong() > MAX_PIX32_PIXELS) {
                throw IllegalStateException("sprite $name#$sprite bad dimensions ${wi}x$hi")
            }
            val image = Pix32(wi, hi)
            image.xof = xof
            image.yof = yof
            image.owi = owi
            image.ohi = ohi

            val encoding = index.g1()
            if (encoding == 0) {
                for (i in 0 until image.wi * image.hi) {
                    image.data[i] = bpal[dat.g1()]
                }
            } else if (encoding == 1) {
                for (x in 0 until image.wi) {
                    for (y in 0 until image.hi) {
                        image.data[x + y * image.wi] = bpal[dat.g1()]
                    }
                }
            }

            return image
        }
    }

    fun setPixels() {
        Pix2D.setPixels(data, wi, hi)
    }

    /** In-place horizontal mirror (webclient289 Pix32.hflip — title-screen mirroring). */
    fun hflip() {
        for (y in 0 until hi) {
            var x = 0
            while (x < wi / 2) {
                val o1 = x + y * wi
                val o2 = wi - x - 1 + y * wi
                val tmp = data[o1]
                data[o1] = data[o2]
                data[o2] = tmp
                x++
            }
        }
    }

    fun rgbAdjust(r: Int, g: Int, b: Int) {
        for (i in data.indices) {
            val rgb = data[i]
            if (rgb != 0) {
                var red = rgb shr 16 and 0xff
                red += r
                if (red < 1) red = 1 else if (red > 255) red = 255

                var green = rgb shr 8 and 0xff
                green += g
                if (green < 1) green = 1 else if (green > 255) green = 255

                var blue = rgb and 0xff
                blue += b
                if (blue < 1) blue = 1 else if (blue > 255) blue = 255

                data[i] = (red shl 16) + (green shl 8) + blue
            }
        }
    }

    fun trim() {
        val pixels = IntArray(owi * ohi)
        for (y in 0 until hi) {
            for (x in 0 until wi) {
                pixels[(yof + y) * owi + xof + x] = data[wi * y + x]
            }
        }
        data = pixels
        wi = owi
        hi = ohi
        xof = 0
        yof = 0
    }

    fun quickPlotSprite(x: Int, y: Int) {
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
        if (yv + h > Pix2D.clipMaxY) h -= yv + h - Pix2D.clipMaxY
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

        if (w > 0 && h > 0) plotQuick(w, h, data, srcOff, srcStep, Pix2D.pixels, dstOff, dstStep)
    }

    private fun plotQuick(
        w: Int, h: Int, src: IntArray, srcOffIn: Int, srcStep: Int,
        dst: IntArray, dstOffIn: Int, dstStepIn: Int,
    ) {
        var srcOff = srcOffIn
        var dstOff = dstOffIn
        var dstStep = dstStepIn
        val qw = -(w shr 2)
        val rem = -(w and 0x3)

        for (y in -h until 0) {
            var q = qw
            while (q < 0) {
                dst[dstOff++] = src[srcOff++]
                dst[dstOff++] = src[srcOff++]
                dst[dstOff++] = src[srcOff++]
                dst[dstOff++] = src[srcOff++]
                q++
            }
            var r = rem
            while (r < 0) {
                dst[dstOff++] = src[srcOff++]
                r++
            }
            dstOff += dstStep
            srcOff += srcStep
        }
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
        if (yv + h > Pix2D.clipMaxY) h -= yv + h - Pix2D.clipMaxY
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

        if (w > 0 && h > 0) plot(w, h, data, srcOff, srcStep, Pix2D.pixels, dstOff, dstStep)
    }

    private fun plot(
        w: Int, h: Int, src: IntArray, srcOffIn: Int, srcStep: Int,
        dst: IntArray, dstOffIn: Int, dstStepIn: Int,
    ) {
        var srcOff = srcOffIn
        var dstOff = dstOffIn
        var dstStep = dstStepIn
        val qw = -(w shr 2)
        val rem = -(w and 0x3)

        for (y in -h until 0) {
            var q = qw
            while (q < 0) {
                var rgb = src[srcOff++]
                if (rgb == 0) dstOff++ else dst[dstOff++] = rgb
                rgb = src[srcOff++]
                if (rgb == 0) dstOff++ else dst[dstOff++] = rgb
                rgb = src[srcOff++]
                if (rgb == 0) dstOff++ else dst[dstOff++] = rgb
                rgb = src[srcOff++]
                if (rgb == 0) dstOff++ else dst[dstOff++] = rgb
                q++
            }
            var r = rem
            while (r < 0) {
                val rgb = src[srcOff++]
                if (rgb == 0) dstOff++ else dst[dstOff++] = rgb
                r++
            }
            dstOff += dstStep
            srcOff += srcStep
        }
    }

    /**
     * TS `scanlineRotatePlotSprite`: rotating circular-masked blit (the
     * minimap and compass). TS guards the source sampling with a silent
     * try/catch at the disc edge — mirrored here.
     */
    @Suppress("ReturnCount")
    fun scanlineRotatePlotSprite(
        x: Int, y: Int, w: Int, h: Int,
        anchorX: Int, anchorY: Int, theta: Int, zoom: Int,
        lineStart: IntArray, lineWidth: IntArray,
    ) {
        try {
            val centerX = (-w / 2)
            val centerY = (-h / 2)
            val sin = (kotlin.math.sin(theta / 326.11) * 65536.0).toInt()
            val cos = (kotlin.math.cos(theta / 326.11) * 65536.0).toInt()
            val sinZoom = (sin * zoom) shr 8
            val cosZoom = (cos * zoom) shr 8
            var leftX = (anchorX shl 16) + centerY * sinZoom + centerX * cosZoom
            var leftY = (anchorY shl 16) + (centerY * cosZoom - centerX * sinZoom)
            var leftOff = x + y * Pix2D.width
            for (i in 0 until h) {
                val dstOff = lineStart[i]
                var dX = leftOff + dstOff
                var srcX = leftX + cosZoom * dstOff
                var srcY = leftY - sinZoom * dstOff
                var j = -lineWidth[i]
                while (j < 0) {
                    // TS parity: out-of-bounds rotation samples read `undefined`
                    // and store as 0 in the typed array — they MUST NOT abort
                    // the blit (the rotated compass window samples past the
                    // 51×51 sprite margins every frame).
                    val sIdx = (srcX shr 16) + (srcY shr 16) * wi
                    Pix2D.pixels[dX++] = if (sIdx in data.indices) data[sIdx] else 0
                    srcX += cosZoom
                    srcY -= sinZoom
                    j++
                }
                leftX += sinZoom
                leftY += cosZoom
                leftOff += Pix2D.width
            }
        } catch (_: Exception) {
            // edge of the circle samples out of bounds — TS swallows it too
        }
    }

    /** TS `scanlinePlotSprite`: sprite blit masked by a Pix8 alpha image. */
    fun scanlinePlotSprite(
        mask: Pix8,
        xIn: Int,
        yIn: Int,
    ) {
        var x = xIn + xof
        var y = yIn + yof

        var dstStep = x + y * Pix2D.width
        var srcStep = 0
        var h = hi
        var w = wi
        var dstOff = Pix2D.width - w
        var srcOff = 0

        if (y < Pix2D.clipMinY) {
            val cutoff = Pix2D.clipMinY - y
            h -= cutoff
            y = Pix2D.clipMinY
            srcStep += cutoff * wi
            dstStep += cutoff * Pix2D.width
        }
        if (y + h > Pix2D.clipMaxY) h -= y + h - Pix2D.clipMaxY
        if (x < Pix2D.clipMinX) {
            val cutoff = Pix2D.clipMinX - x
            w -= cutoff
            x = Pix2D.clipMinX
            srcStep += cutoff
            dstStep += cutoff
            srcOff += cutoff
            dstOff += cutoff
        }
        if (x + w > Pix2D.clipMaxX) {
            val cutoff = x + w - Pix2D.clipMaxX
            w -= cutoff
            srcOff += cutoff
            dstOff += cutoff
        }
        if (w > 0 && h > 0) plotScanline(Pix2D.pixels, data, srcStep, dstStep, w, h, dstOff, srcOff, mask.data)
    }

    private fun plotScanline(
        dst: IntArray,
        src: IntArray,
        srcOffIn: Int,
        dstOffIn: Int,
        wIn: Int,
        h: Int,
        dstStep: Int,
        srcStep: Int,
        mask: ByteArray,
    ) {
        var srcOff = srcOffIn
        var dstOff = dstOffIn
        val rem = -(wIn and 0x3)
        val qw = -(wIn shr 2)

        for (yy in -h until 0) {
            var xx = qw
            while (xx < 0) {
                repeat(4) {
                    val rgb = src[srcOff++]
                    if (rgb != 0 && mask[dstOff] == 0.toByte()) dst[dstOff] = rgb
                    dstOff++
                }
                xx++
            }
            var xr = rem
            while (xr < 0) {
                val rgb = src[srcOff++]
                if (rgb != 0 && mask[dstOff] == 0.toByte()) dst[dstOff] = rgb
                dstOff++
                xr++
            }
            dstOff += dstStep
            srcOff += srcStep
        }
    }

    fun transPlotSprite(x: Int, y: Int, alpha: Int) {
        var xv = x + xof
        var yv = y + yof

        var dstStep = xv + yv * Pix2D.width
        var srcStep = 0
        var h = hi
        var w = wi
        var dstOff = Pix2D.width - w
        var srcOff = 0

        if (yv < Pix2D.clipMinY) {
            val cutoff = Pix2D.clipMinY - yv
            h -= cutoff
            yv = Pix2D.clipMinY
            srcStep += cutoff * w
            dstStep += cutoff * Pix2D.width
        }
        if (yv + h > Pix2D.clipMaxY) h -= yv + h - Pix2D.clipMaxY
        if (xv < Pix2D.clipMinX) {
            val cutoff = Pix2D.clipMinX - xv
            w -= cutoff
            xv = Pix2D.clipMinX
            srcStep += cutoff
            dstStep += cutoff
            srcOff += cutoff
            dstOff += cutoff
        }
        if (xv + w > Pix2D.clipMaxX) {
            val cutoff = xv + w - Pix2D.clipMaxX
            w -= cutoff
            srcOff += cutoff
            dstOff += cutoff
        }

        if (w > 0 && h > 0) tranSprite(Pix2D.pixels, data, srcStep, dstStep, w, h, dstOff, srcOff, alpha)
    }

    private fun tranSprite(
        dst: IntArray, src: IntArray, srcOffIn: Int, dstOffIn: Int,
        w: Int, h: Int, dstStep: Int, srcStep: Int, alpha: Int,
    ) {
        var srcOff = srcOffIn
        var dstOff = dstOffIn
        val invAlpha = 256 - alpha

        for (y in -h until 0) {
            for (x in -w until 0) {
                val rgb = src[srcOff++]
                if (rgb == 0) {
                    dstOff++
                } else {
                    val dstRgb = dst[dstOff]
                    dst[dstOff++] = ((((rgb and 0xff00ff) * alpha + (dstRgb and 0xff00ff) * invAlpha) and 0xff00ff00.toInt()) + (((rgb and 0xff00) * alpha + (dstRgb and 0xff00) * invAlpha) and 0xff0000)) shr 8
                }
            }
            dstOff += dstStep
            srcOff += srcStep
        }
    }
}
