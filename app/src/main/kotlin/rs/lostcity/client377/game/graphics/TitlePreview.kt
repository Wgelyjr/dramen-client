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
    fun renderBackdrop(jag: JagFile, titleJpeg: IntArray? = null, jpegWidth: Int = 0, jpegHeight: Int = 0): IntArray {
        val buffer = IntArray(WIDTH * HEIGHT)
        Pix2D.setPixels(buffer, WIDTH, HEIGHT)
        Pix2D.cls()
        Pix2D.fillRect(0, 0, WIDTH, HEIGHT, 0x100008)

        if (titleJpeg != null && jpegWidth > 0 && jpegHeight > 0) {
            drawJpegBackdrop(titleJpeg, jpegWidth, jpegHeight)
        }

        runCatching { Pix8.depack(jag, "titlebox") }.onSuccess { box ->
            box.plotSprite((WIDTH - box.owi) / 2, (HEIGHT - box.ohi) / 2)
        }
        runCatching { Pix32.depack(jag, "logo") }.onSuccess { logo ->
            logo.plotSprite((WIDTH - logo.owi) / 2, (HEIGHT - logo.ohi) / 2 + 20)
        }
        return buffer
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

    private fun drawJpegBackdrop(jpeg: IntArray, w: Int, h: Int) {
        // center-crop blit (the web client scales the 500-wide title into the
        // frame; a centered crop keeps phase-2 preview honest without a
        // scaler port yet)
        val x0 = (WIDTH - w) / 2
        val y0 = (HEIGHT - h) / 2
        for (y in 0 until h) {
            val dy = y0 + y
            if (dy < 0 || dy >= HEIGHT) continue
            for (x in 0 until w) {
                val dx = x0 + x
                if (dx < 0 || dx >= WIDTH) continue
                val argb = jpeg[y * w + x] and 0xffffff
                Pix2D.pixels[dy * WIDTH + dx] = argb
            }
        }
    }
}
