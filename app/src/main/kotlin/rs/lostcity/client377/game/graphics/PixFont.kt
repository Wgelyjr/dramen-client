package rs.lostcity.client377.game.graphics

import kotlin.math.sin
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet
import rs.lostcity.client377.game.util.JavaRandom

/** Port of `graphics/PixFont.ts` — cache bitmap fonts (p11/p12/b12/q8). */
class PixFont {

    var charMask: Array<ByteArray> = Array(256) { ByteArray(0) }
    var charMaskWidth = IntArray(256)
    var charMaskHeight = IntArray(256)
    var charOffsetX = IntArray(256)
    var charOffsetY = IntArray(256)
    var charAdvance = IntArray(256)

    var rand = JavaRandom(System.currentTimeMillis())
    var strikeout = false
    var height = 0

    companion object {
        fun depack(archive: JagFile, name: String, quill: Boolean): PixFont {
            val dat = Packet(archive.read("$name.dat") ?: throw IllegalArgumentException("missing $name.dat"))
            val idx = Packet(archive.read("index.dat") ?: throw IllegalArgumentException("missing index.dat"))
            idx.pos = dat.g2() + 4

            val palCount = idx.g1()
            if (palCount > 0) {
                idx.pos += (palCount - 1) * 3
            }

            val font = PixFont()
            for (c in 0 until 256) {
                font.charOffsetX[c] = idx.g1()
                font.charOffsetY[c] = idx.g1()
                val wi = idx.g2().also { font.charMaskWidth[c] = it }
                val hi = idx.g2().also { font.charMaskHeight[c] = it }
                val pixelOrder = idx.g1()

                val len = wi * hi
                font.charMask[c] = ByteArray(len)

                if (pixelOrder == 0) {
                    for (j in 0 until wi * hi) {
                        font.charMask[c][j] = dat.g1b().toByte()
                    }
                } else if (pixelOrder == 1) {
                    for (x in 0 until wi) {
                        for (y in 0 until hi) {
                            font.charMask[c][x + y * wi] = dat.g1b().toByte()
                        }
                    }
                }

                if (hi > font.height && c < 128) {
                    font.height = hi
                }

                font.charOffsetX[c] = 1
                font.charAdvance[c] = wi + 2

                run {
                    var space = 0
                    for (y in hi / 7 until hi) {
                        space += font.charMask[c][y * wi]
                    }
                    if (space <= hi / 7) {
                        font.charAdvance[c]--
                        font.charOffsetX[c] = 0
                    }
                }

                run {
                    var space = 0
                    for (y in hi / 7 until hi) {
                        space += font.charMask[c][wi + y * wi - 1]
                    }
                    if (space <= hi / 7) {
                        font.charAdvance[c]--
                    }
                }
            }

            if (quill) {
                // ' '  = 'I'
                font.charAdvance[32] = font.charAdvance[73]
            } else {
                // ' ' = 'i'
                font.charAdvance[32] = font.charAdvance[105]
            }

            return font
        }
    }

    fun centreString(str: String?, x: Int, y: Int, rgb: Int) {
        if (str == null) return
        drawString(str, x - stringWid(str) / 2, y, rgb)
    }

    fun centreStringTag(str: String, x: Int, y: Int, rgb: Int, shadowed: Boolean) {
        drawStringTag(str, x - stringWidTag(str) / 2, y, rgb, shadowed)
    }

    fun stringWid(str: String?): Int {
        if (str == null) return 0
        var w = 0
        for (c in str) {
            w += charAdvance[c.code]
        }
        return w
    }

    fun stringWidTag(str: String?): Int {
        if (str == null) return 0
        var w = 0
        var c = 0
        while (c < str.length) {
            if (str[c] == '@' && c + 4 < str.length && str[c + 4] == '@') {
                c += 5 // TS: c += 4 then the for-loop's c++
            } else {
                w += charAdvance[str[c].code]
                c++
            }
        }
        return w
    }

    fun drawString(str: String?, x: Int, y: Int, rgb: Int) {
        if (str == null) return
        var xv = x
        var yv = y - height

        for (i in str.indices) {
            val c = str[i].code
            if (c != 32) {
                plotLetter(charMask[c], xv + charOffsetX[c], yv + charOffsetY[c], charMaskWidth[c], charMaskHeight[c], rgb)
            }
            xv += charAdvance[c]
        }
    }

    fun centreStringWave(str: String?, x: Int, y: Int, rgb: Int, phase: Int) {
        if (str == null) return
        var xv = x - stringWid(str) / 2
        val offY = y - height
        for (i in str.indices) {
            val c = str[i].code
            if (c != 32) {
                plotLetter(
                    charMask[c],
                    xv + charOffsetX[c],
                    offY + charOffsetY[c] + ((sin(i / 2.0 + phase / 5.0) * 5.0)).toInt(),
                    charMaskWidth[c], charMaskHeight[c], rgb,
                )
            }
            xv += charAdvance[c]
        }
    }

    fun drawStringTag(str: String, x: Int, y: Int, rgb: Int, shadowed: Boolean) {
        var xv = x
        var color = rgb
        strikeout = false
        val startX = xv
        var yv = y - height
        var i = 0
        while (i < str.length) {
            if (str[i] == '@' && i + 4 < str.length && str[i + 4] == '@') {
                val tag = updateState(str.substring(i + 1, i + 4))
                if (tag != -1) {
                    color = tag
                }
                i += 5 // TS: i += 4 then the for-loop's i++
            } else {
                val c = str[i].code
                if (c != 32) {
                    if (shadowed) {
                        plotLetter(charMask[c], xv + charOffsetX[c] + 1, yv + charOffsetY[c] + 1, charMaskWidth[c], charMaskHeight[c], Colour.BLACK)
                    }
                    plotLetter(charMask[c], xv + charOffsetX[c], yv + charOffsetY[c], charMaskWidth[c], charMaskHeight[c], color)
                }
                xv += charAdvance[c]
                i++
            }
        }

        if (strikeout) {
            Pix2D.hline(startX, yv + (height * 0.7).toInt(), xv - startX, Colour.DARKRED)
        }
    }

    fun drawStringAntiMacro(str: String, x: Int, y: Int, rgb: Int, shadowed: Boolean, seed: Int) {
        var xv = x
        var color = rgb
        rand.setSeed(seed.toLong())

        val rnd = (rand.nextInt() and 0x1f) + 192
        val offY = y - height
        var i = 0
        while (i < str.length) {
            if (str[i] == '@' && i + 4 < str.length && str[i + 4] == '@') {
                val tag = updateState(str.substring(i + 1, i + 4))
                if (tag != -1) {
                    color = tag
                }
                i += 5 // TS: i += 4 then the for-loop's i++
            } else {
                val c = str[i].code
                if (c != 32) {
                    if (shadowed) {
                        plotLetterTrans(charMask[c], xv + charOffsetX[c] + 1, offY + charOffsetY[c] + 1, charMaskWidth[c], charMaskHeight[c], Colour.BLACK, 192)
                    }
                    plotLetterTrans(charMask[c], xv + charOffsetX[c], offY + charOffsetY[c], charMaskWidth[c], charMaskHeight[c], color, rnd)
                }
                xv += charAdvance[c]
                if ((rand.nextInt() and 0x3) == 0) {
                    xv++
                }
                i++
            }
        }
    }

    fun updateState(tag: String): Int = when (tag) {
        "red" -> Colour.RED
        "gre" -> Colour.GREEN
        "blu" -> Colour.BLUE
        "yel" -> Colour.YELLOW
        "cya" -> Colour.CYAN
        "mag" -> Colour.MAGENTA
        "whi" -> Colour.WHITE
        "bla" -> Colour.BLACK
        "lre" -> Colour.LIGHTRED
        "dre" -> Colour.DARKRED
        "dbl" -> Colour.DARKBLUE
        "or1" -> Colour.ORANGE1
        "or2" -> Colour.ORANGE2
        "or3" -> Colour.ORANGE3
        "gr1" -> Colour.GREEN1
        "gr2" -> Colour.GREEN2
        "gr3" -> Colour.GREEN3
        else -> {
            if (tag == "str") strikeout = true
            if (tag == "end") strikeout = false
            -1
        }
    }

    fun drawStringRight(str: String, x: Int, y: Int, rgb: Int, shadowed: Boolean = true) {
        if (shadowed) {
            drawString(str, x - stringWid(str) + 1, y + 1, Colour.BLACK)
        }
        drawString(str, x - stringWid(str), y, rgb)
    }

    fun plotLetter(data: ByteArray, x: Int, y: Int, w: Int, h: Int, rgb: Int) {
        var xv = x
        var yv = y
        var wv = w
        var hv = h

        var dstOff = xv + yv * Pix2D.width
        var dstStep = Pix2D.width - wv
        var srcStep = 0
        var srcOff = 0

        if (yv < Pix2D.clipMinY) {
            val cutoff = Pix2D.clipMinY - yv
            hv -= cutoff
            yv = Pix2D.clipMinY
            srcOff += cutoff * wv
            dstOff += cutoff * Pix2D.width
        }
        if (yv + hv >= Pix2D.clipMaxY) {
            hv -= yv + hv + 1 - Pix2D.clipMaxY
        }
        if (xv < Pix2D.clipMinX) {
            val cutoff = Pix2D.clipMinX - xv
            wv -= cutoff
            xv = Pix2D.clipMinX
            srcOff += cutoff
            dstOff += cutoff
            srcStep += cutoff
            dstStep += cutoff
        }
        if (xv + wv >= Pix2D.clipMaxX) {
            val cutoff = xv + wv + 1 - Pix2D.clipMaxX
            wv -= cutoff
            srcStep += cutoff
            dstStep += cutoff
        }

        if (wv > 0 && hv > 0) {
            // v0.32.6: pixel value 0 means "unpainted" in every client buffer
            // (bbox crops + surface stamp skip it), so black text (colour 0 —
            // the config default for NPC choice lines, p_choice*) would write
            // zeros and vanish. The canvas reference draws it via fillStyle,
            // immune to that convention; 0x010101 is its visually-faithful
            // equivalent here.
            plot(Pix2D.pixels, data, rgb.takeIf { it != 0 } ?: 0x010101, srcOff, dstOff, wv, hv, dstStep, srcStep)
        }
    }

    private fun plot(dst: IntArray, src: ByteArray, rgb: Int, srcOffIn: Int, dstOffIn: Int, wIn: Int, hIn: Int, dstStep: Int, srcStep: Int) {
        var srcOff = srcOffIn
        var dstOff = dstOffIn
        var w = wIn
        var h = hIn

        val hw = -(w shr 2)
        w = -(w and 0x3)

        for (y in -h until 0) {
            for (x in hw until 0) {
                if (src[srcOff++].toInt() == 0) dstOff++ else dst[dstOff++] = rgb
                if (src[srcOff++].toInt() == 0) dstOff++ else dst[dstOff++] = rgb
                if (src[srcOff++].toInt() == 0) dstOff++ else dst[dstOff++] = rgb
                if (src[srcOff++].toInt() == 0) dstOff++ else dst[dstOff++] = rgb
            }
            for (x in w until 0) {
                if (src[srcOff++].toInt() == 0) dstOff++ else dst[dstOff++] = rgb
            }
            dstOff += dstStep
            srcOff += srcStep
        }
    }

    fun plotLetterTrans(data: ByteArray, x: Int, y: Int, w: Int, h: Int, rgb: Int, alpha: Int) {
        var xv = x
        var yv = y
        var wv = w
        var hv = h

        var dstOff = xv + yv * Pix2D.width
        var dstStep = Pix2D.width - wv
        var srcStep = 0
        var srcOff = 0

        if (yv < Pix2D.clipMinY) {
            val cutoff = Pix2D.clipMinY - yv
            hv -= cutoff
            yv = Pix2D.clipMinY
            srcOff += cutoff * wv
            dstOff += cutoff * Pix2D.width
        }
        if (yv + hv >= Pix2D.clipMaxY) {
            hv -= yv + hv + 1 - Pix2D.clipMaxY
        }
        if (xv < Pix2D.clipMinX) {
            val cutoff = Pix2D.clipMinX - xv
            wv -= cutoff
            xv = Pix2D.clipMinX
            srcOff += cutoff
            dstOff += cutoff
            srcStep += cutoff
            dstStep += cutoff
        }
        if (xv + wv >= Pix2D.clipMaxX) {
            val cutoff = xv + wv + 1 - Pix2D.clipMaxX
            wv -= cutoff
            srcStep += cutoff
            dstStep += cutoff
        }

        if (wv > 0 && hv > 0) {
            // v0.32.6: black (colour 0 — the config default for NPC choice
            // lines via p_choice*/IF_SETTEXT) blended onto the modal buffer's
            // empty background writes pixel 0 = "unpainted", which every
            // consumer (bbox crops, surface stamp) drops: choice dialogs
            // showed only their header (user report). 0x010101 plots as
            // visually-identical black that survives the buffer convention;
            // the canvas reference is immune (fillStyle text, no 0=sparse rule).
            plotTrans(
                Pix2D.pixels, data, rgb.takeIf { it != 0 } ?: 0x010101,
                srcOff, dstOff, wv, hv, dstStep, srcStep, alpha,
            )
        }
    }

    private fun plotTrans(
        dst: IntArray, src: ByteArray, rgb: Int, srcOffIn: Int, dstOffIn: Int,
        w: Int, h: Int, dstStep: Int, srcStep: Int, alpha: Int,
    ) {
        var srcOff = srcOffIn
        var dstOff = dstOffIn

        val mixed = ((((rgb and 0xff00ff) * alpha) and 0xff00ff00.toInt()) + (((rgb and 0xff00) * alpha) and 0xff0000)) shr 8
        val invAlpha = 256 - alpha

        for (y in -h until 0) {
            for (x in -w until 0) {
                if (src[srcOff++].toInt() == 0) {
                    dstOff++
                } else {
                    val dstRgb = dst[dstOff]
                    dst[dstOff++] = (((((dstRgb and 0xff00ff) * invAlpha) and 0xff00ff00.toInt()) + (((dstRgb and 0xff00) * invAlpha) and 0xff0000)) shr 8) + mixed
                }
            }
            dstOff += dstStep
            srcOff += srcStep
        }
    }
}
