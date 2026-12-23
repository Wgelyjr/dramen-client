package rs.lostcity.client377.game.graphics

import rs.lostcity.client377.game.io.JagFile

/**
 * Phase-2 renderer bring-up demo (plan §8): composites real cache art —
 * `titlebox` (Pix8), `logo` (Pix32), b12/q8 fonts — into a 765×503 frame
 * through the ported `Pix2D` pipeline. The engine's `title.dat` JPEG can be
 * supplied as a background (decoded platform-side).
 */
object TitlePreview {

    const val WIDTH = 765
    const val HEIGHT = 503

    /**
     * Classic login backdrop (v1.2.0): the TS title screen composition —
     * `title.dat` JPEG, `titlebox` and `logo` — with NO demo text, so the
     * shell can overlay the login state machine on top. The debug
     * [render] card keeps its signature lines via [render].
     *
     * @param jag the `title` category master.
     * @param titleJpeg decoded `title.dat` (0xRRGGBB rows) or null.
     */
    /**
     * webclient289 `prepareTitle` piece table — one PixMap per row:
     * (w, h, frame x, frame y, dxL, dyL, dxR, dyR). Each piece buffer is
     * blitted TWICE (no clear in between): first the upright `title.dat`
     * photo at (dxL,dyL), then the H-FLIPPED photo at (dxR,dyR); quickPlot-
     * Sprite only writes where the photo overlaps, so left-facing pieces
     * keep the upright sample and right-facing ones get the mirrored
     * sample over the top — that compositing is what makes the symmetric
     * mosaic. Column 3/4 = frame position of the finished piece.
     */
    private val TITLE_PIECES = arrayOf(
        //  w,   h,  fx,  fy,   dxL,  dyL,   dxR,  dyR
        intArrayOf(128, 265, 0, 0, 0, 0, 382, 0),
        intArrayOf(128, 265, 637, 0, -637, 0, -255, 0),
        intArrayOf(509, 171, 128, 0, -128, 0, 254, 0),
        intArrayOf(360, 132, 202, 371, -202, -371, 180, -371),
        intArrayOf(360, 200, 202, 171, -202, -171, 180, -171),
        intArrayOf(202, 238, 0, 265, 0, -265, 382, -265),
        intArrayOf(203, 238, 562, 265, -562, -265, -180, -265),
        intArrayOf(74, 94, 128, 171, -128, -171, 254, -171),
        intArrayOf(75, 94, 562, 171, -562, -171, -180, -171),
    )

    fun renderBackdrop(jag: JagFile, titleJpeg: IntArray? = null, jpegWidth: Int = 0, jpegHeight: Int = 0): IntArray {
        val buffer = IntArray(WIDTH * HEIGHT)
        Pix2D.setPixels(buffer, WIDTH, HEIGHT)
        Pix2D.cls()
        Pix2D.fillRect(0, 0, WIDTH, HEIGHT, 0x101010)

        if (titleJpeg != null && jpegWidth > 0 && jpegHeight > 0) {
            // Exact webclient289 title mosaic: per-piece double sample
            // (upright photo, then H-FLIPPED photo over the same buffer).
            val background = Pix32(jpegWidth, jpegHeight)
            for (i in background.data.indices) background.data[i] = titleJpeg[i] and 0xffffff
            val pieces = TITLE_PIECES.map { p ->
                IntArray(p[0] * p[1]).also { buf ->
                    Pix2D.setPixels(buf, p[0], p[1])
                    Pix2D.cls()
                    background.quickPlotSprite(p[4], p[5])
                }
            }
            background.hflip()
            TITLE_PIECES.forEachIndexed { i, p ->
                Pix2D.setPixels(pieces[i], p[0], p[1])
                background.quickPlotSprite(p[6], p[7])
            }
            // logo into the title2 (509x171) piece: TS centres it on the
            // 765 frame with that piece's origin at x=128, y=18.
            runCatching { Pix32.depack(jag, "logo") }.onSuccess { logo ->
                val p = TITLE_PIECES[2]
                Pix2D.setPixels(pieces[2], p[0], p[1])
                logo.plotSprite(WIDTH / 2 - logo.wi / 2 - p[2], 18 - p[3])
            }
            TITLE_PIECES.forEachIndexed { i, p -> compositePiece(buffer, p, pieces[i]) }
        } else {
            runCatching { Pix8.depack(jag, "titlebox") }.onSuccess { box ->
                box.plotSprite((WIDTH - box.owi) / 2, (HEIGHT - box.ohi) / 2)
            }
            runCatching { Pix32.depack(jag, "logo") }.onSuccess { logo ->
                logo.plotSprite((WIDTH - logo.owi) / 2, (HEIGHT - logo.ohi) / 2 + 20)
            }
        }

        // login panel plate — the TS plots titlebox into imageTitle4 (the
        // 360x200 PixMap drawn at frame 202,171), so the frame lands there.
        Pix2D.setPixels(buffer, WIDTH, HEIGHT)
        runCatching { Pix8.depack(jag, "titlebox") }.onSuccess { it.plotSprite(202, 171) }
        return buffer
    }

    private fun compositePiece(buffer: IntArray, p: IntArray, piece: IntArray) {
        for (y in 0 until p[1]) {
            val dy = p[3] + y
            if (dy < 0 || dy >= HEIGHT) continue
            for (x in 0 until p[0]) {
                val dx = p[2] + x
                if (dx in 0 until WIDTH) buffer[dy * WIDTH + dx] = piece[y * p[0] + x]
            }
        }
    }

    /**
     * @param jag the `title` category master.
     * @param titleJpeg decoded `title.dat` (0xRRGGBB rows) or null.
     */
    fun render(jag: JagFile, titleJpeg: IntArray? = null, jpegWidth: Int = 0, jpegHeight: Int = 0): IntArray {
        val buffer = renderBackdrop(jag, titleJpeg, jpegWidth, jpegHeight)
        Pix2D.setPixels(buffer, WIDTH, HEIGHT)
        runCatching {
            val b12 = PixFont.depack(jag, "b12_full", false)
            val q8 = PixFont.depack(jag, "q8_full", true)
            b12.centreStringTag("@whi|kotlin client for @yel|lostcity 377", WIDTH / 2, HEIGHT / 2 + 60, Colour.WHITE, true)
            q8.centreString("native renderer · phase 2", WIDTH / 2, HEIGHT / 2 + 78, 0xb0b0b0)
        }
        return buffer
    }

}
