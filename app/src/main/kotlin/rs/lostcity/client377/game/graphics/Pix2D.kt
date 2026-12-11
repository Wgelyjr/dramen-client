package rs.lostcity.client377.game.graphics

/**
 * Port of `graphics/Pix2D.ts` — the shared pixel-buffer rasterizer state.
 * TS keeps this as class-statics (single global target); Kotlin `object`
 * mirrors that exactly so ported draw call-sites stay 1:1.
 *
 * Deviation: TS `Pix2D extends Linkable2` (linked-list mixin) is dropped —
 * relevant only to the model-cache plumbing (phase 2 dash3d port), and
 * Kotlin will carry that trait where it is actually used.
 */
object Pix2D {

    var pixels: IntArray = IntArray(0)

    var width: Int = 0
    var height: Int = 0

    var clipMinX: Int = 0
    var clipMaxX: Int = 0
    var clipMinY: Int = 0
    var clipMaxY: Int = 0

    var sizeX: Int = 0
    var maxX: Int = 0
    var maxY: Int = 0

    fun setPixels(pixels: IntArray, width: Int, height: Int) {
        this.pixels = pixels
        this.width = width
        this.height = height
        setClipping(0, 0, width, height)
    }

    fun resetClipping() {
        clipMinX = 0
        clipMinY = 0
        clipMaxX = width
        clipMaxY = height
        sizeX = clipMaxX - 1
        maxX = clipMaxX / 2
    }

    fun setClipping(x1: Int, y1: Int, x2: Int, y2: Int) {
        var x1v = x1
        var y1v = y1
        var x2v = x2
        var y2v = y2
        if (x1v < 0) {
            x1v = 0
        }
        if (y1v < 0) {
            y1v = 0
        }
        if (x2v > width) {
            x2v = width
        }
        if (y2v > height) {
            y2v = height
        }

        clipMinY = y1v
        clipMaxY = y2v
        clipMinX = x1v
        clipMaxX = x2v

        sizeX = clipMaxX - 1
        maxX = clipMaxX / 2
        maxY = clipMaxY / 2
    }

    fun cls() {
        val len = width * height
        for (i in 0 until len) {
            pixels[i] = 0
        }
    }

    fun fillRectTrans(x: Int, y: Int, wIn: Int, hIn: Int, rgb: Int, alpha: Int) {
        var xv = x
        var yv = y
        var wv = wIn
        var hv = hIn
        if (xv < clipMinX) {
            wv -= clipMinX - xv
            xv = clipMinX
        }
        if (yv < clipMinY) {
            hv -= clipMinY - yv
            yv = clipMinY
        }
        if (xv + wv > clipMaxX) {
            wv = clipMaxX - xv
        }
        if (yv + hv > clipMaxY) {
            hv = clipMaxY - yv
        }

        val invAlpha = 256 - alpha
        val r0 = (rgb shr 16 and 0xff) * alpha
        val g0 = (rgb shr 8 and 0xff) * alpha
        val b0 = (rgb and 0xff) * alpha
        val step = width - wv
        var offset = xv + yv * width
        for (i in 0 until hv) {
            for (j in -wv until 0) {
                val r1 = (pixels[offset] shr 16 and 0xff) * invAlpha
                val g1 = (pixels[offset] shr 8 and 0xff) * invAlpha
                val b1 = (pixels[offset] and 0xff) * invAlpha
                val mixed = (r0 + r1 shr 8 shl 16) + (g0 + g1 shr 8 shl 8) + ((b0 + b1 shr 8))
                pixels[offset++] = mixed
            }
            offset += step
        }
    }

    fun fillRect(x: Int, y: Int, wIn: Int, hIn: Int, rgb: Int) {
        var xv = x
        var yv = y
        var wv = wIn
        var hv = hIn
        if (xv < clipMinX) {
            wv -= clipMinX - xv
            xv = clipMinX
        }
        if (yv < clipMinY) {
            hv -= clipMinY - yv
            yv = clipMinY
        }
        if (xv + wv > clipMaxX) {
            wv = clipMaxX - xv
        }
        if (yv + hv > clipMaxY) {
            hv = clipMaxY - yv
        }

        val step = width - wv
        var offset = xv + yv * width
        for (i in -hv until 0) {
            for (j in -wv until 0) {
                pixels[offset++] = rgb
            }
            offset += step
        }
    }

    fun drawRect(x: Int, y: Int, w: Int, h: Int, rgb: Int) {
        hline(x, y, w, rgb)
        hline(x, y + h - 1, w, rgb)
        vline(x, y, h, rgb)
        vline(x + w - 1, y, h, rgb)
    }

    fun drawRectTrans(x: Int, y: Int, w: Int, h: Int, rgb: Int, alpha: Int) {
        hlineTrans(x, y, w, rgb, alpha)
        hlineTrans(x, y + h - 1, w, rgb, alpha)
        if (h >= 3) {
            vlineTrans(x, y + 1, h - 2, rgb, alpha)
            vlineTrans(x + w - 1, y + 1, h - 2, rgb, alpha)
        }
    }

    fun hline(x: Int, y: Int, wIn: Int, rgb: Int) {
        var xv = x
        var wv = wIn
        if (y < clipMinY || y >= clipMaxY) {
            return
        }
        if (xv < clipMinX) {
            wv -= clipMinX - xv
            xv = clipMinX
        }
        if (xv + wv > clipMaxX) {
            wv = clipMaxX - xv
        }

        val off = xv + y * width
        for (i in 0 until wv) {
            pixels[off + i] = rgb
        }
    }

    fun hlineTrans(x: Int, y: Int, wIn: Int, rgb: Int, alpha: Int) {
        var xv = x
        var wv = wIn
        if (y < clipMinY || y >= clipMaxY) {
            return
        }
        if (xv < clipMinX) {
            wv -= clipMinX - xv
            xv = clipMinX
        }
        if (xv + wv > clipMaxX) {
            wv = clipMaxX - xv
        }

        val invAlpha = 256 - alpha
        val r0 = (rgb shr 16 and 0xff) * alpha
        val g0 = (rgb shr 8 and 0xff) * alpha
        val b0 = (rgb and 0xff) * alpha
        var offset = xv + y * width
        for (i in 0 until wv) {
            val r1 = (pixels[offset] shr 16 and 0xff) * invAlpha
            val g1 = (pixels[offset] shr 8 and 0xff) * invAlpha
            val b1 = (pixels[offset] and 0xff) * invAlpha
            val mixed = (r0 + r1 shr 8 shl 16) + (g0 + g1 shr 8 shl 8) + ((b0 + b1 shr 8))
            pixels[offset++] = mixed
        }
    }

    fun vline(x: Int, y: Int, hIn: Int, rgb: Int) {
        var yv = y
        var hv = hIn
        if (x < clipMinX || x >= clipMaxX) {
            return
        }
        if (yv < clipMinY) {
            hv -= clipMinY - yv
            yv = clipMinY
        }
        if (yv + hv > clipMaxY) {
            hv = clipMaxY - yv
        }

        val off = x + yv * width
        for (i in 0 until hv) {
            pixels[off + i * width] = rgb
        }
    }

    fun vlineTrans(x: Int, y: Int, hIn: Int, rgb: Int, alpha: Int) {
        var yv = y
        var hv = hIn
        if (x < clipMinX || x >= clipMaxX) {
            return
        }
        if (yv < clipMinY) {
            hv -= clipMinY - yv
            yv = clipMinY
        }
        if (yv + hv > clipMaxY) {
            hv = clipMaxY - yv
        }

        val invAlpha = 256 - alpha
        val r0 = (rgb shr 16 and 0xff) * alpha
        val g0 = (rgb shr 8 and 0xff) * alpha
        val b0 = (rgb and 0xff) * alpha
        var offset = x + yv * width
        for (i in 0 until hv) {
            val r1 = (pixels[offset] shr 16 and 0xff) * invAlpha
            val g1 = (pixels[offset] shr 8 and 0xff) * invAlpha
            val b1 = (pixels[offset] and 0xff) * invAlpha
            val mixed = (r0 + r1 shr 8 shl 16) + (g0 + g1 shr 8 shl 8) + ((b0 + b1 shr 8))
            pixels[offset] = mixed
            offset += width
        }
    }

    // mapview applet:

    fun fillCircle(xCenter: Int, yCenter: Int, yRadius: Int, rgb: Int, alpha: Int) {
        val invAlpha = 256 - alpha
        val r0 = (rgb shr 16 and 0xff) * alpha
        val g0 = (rgb shr 8 and 0xff) * alpha
        val b0 = (rgb and 0xff) * alpha

        var yStart = yCenter - yRadius
        if (yStart < 0) {
            yStart = 0
        }

        var yEnd = yCenter + yRadius
        if (yEnd >= height) {
            yEnd = height - 1
        }

        for (y in yStart..yEnd) {
            val midpoint = y - yCenter
            val xRadius = kotlin.math.sqrt((yRadius * yRadius - midpoint * midpoint).toDouble()).toInt()

            var xStart = xCenter - xRadius
            if (xStart < 0) {
                xStart = 0
            }

            var xEnd = xCenter + xRadius
            if (xEnd >= width) {
                xEnd = width - 1
            }

            var offset = xStart + y * width
            for (x in xStart..xEnd) {
                val r1 = (pixels[offset] shr 16 and 0xff) * invAlpha
                val g1 = (pixels[offset] shr 8 and 0xff) * invAlpha
                val b1 = (pixels[offset] and 0xff) * invAlpha
                val mixed = (r0 + r1 shr 8 shl 16) + (g0 + g1 shr 8 shl 8) + ((b0 + b1 shr 8))
                pixels[offset++] = mixed
            }
        }
    }
}
