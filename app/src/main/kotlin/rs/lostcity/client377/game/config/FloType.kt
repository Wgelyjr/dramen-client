package rs.lostcity.client377.game.config

import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/** Port of `config/FloType.ts`. */
class FloType {

    var colour = 0
    var mapcolour = 0
    var texture = -1
    var overlay = false
    var occlude = true
    var debugname = ""

    var hue = 0
    var saturation = 0
    var lightness = 0

    var chroma = 0
    var underlayHue = 0

    /** TS seeds this from `Math.random()` per-definition (cosmetic tile jitter); excluded from golden parity. */
    var overlayHsl = 0

    companion object {
        var numDefinitions = 0
            private set
        lateinit var list: Array<FloType>

        fun init(config: JagFile) {
            val dat = Packet(config.read("flo.dat") ?: throw IllegalArgumentException("missing flo.dat"))
            numDefinitions = dat.g2()
            list = Array(numDefinitions) { FloType() }
            for (id in 0 until numDefinitions) {
                list[id].decode(dat)
            }
        }

        fun getTable(hue: Int, saturationIn: Int, lightness: Int): Int {
            var saturation = saturationIn
            if (lightness > 179) {
                saturation /= 2
            }
            if (lightness > 192) {
                saturation /= 2
            }
            if (lightness > 217) {
                saturation /= 2
            }
            if (lightness > 243) {
                saturation /= 2
            }
            return (hue / 4 shl 10) + (saturation / 32 shl 7) + (lightness / 2)
        }
    }

    fun decode(dat: Packet) {
        while (true) {
            val code = dat.g1()
            if (code == 0) {
                break
            }

            if (code == 1) {
                colour = dat.g3()
                getHsl(colour)
            } else if (code == 2) {
                texture = dat.g1()
            } else if (code == 3) {
                overlay = true
            } else if (code == 5) {
                occlude = false
            } else if (code == 6) {
                debugname = dat.gjstr()
            } else if (code == 7) {
                mapcolour = dat.g3()
            }
        }
    }

    private fun getHsl(rgb: Int) {
        val red = (rgb shr 16 and 0xff) / 256.0
        val green = (rgb shr 8 and 0xff) / 256.0
        val blue = (rgb and 0xff) / 256.0

        var min = red
        if (green < min) min = green
        if (blue < min) min = blue

        var max = red
        if (green > max) max = green
        if (blue > max) max = blue

        var h = 0.0
        var s = 0.0
        val l = (min + max) / 2.0

        if (min != max) {
            if (l < 0.5) {
                s = (max - min) / (max + min)
            }
            if (l >= 0.5) {
                s = (max - min) / (2.0 - max - min)
            }

            when {
                red == max -> h = (green - blue) / (max - min)
                green == max -> h = (blue - red) / (max - min) + 2.0
                blue == max -> h = (red - green) / (max - min) + 4.0
            }
        }

        h /= 6.0

        hue = (h * 256.0).toInt()
        saturation = (s * 256.0).toInt()
        lightness = (l * 256.0).toInt()

        if (saturation < 0) {
            saturation = 0
        } else if (saturation > 255) {
            saturation = 255
        }

        if (lightness < 0) {
            lightness = 0
        } else if (lightness > 255) {
            lightness = 255
        }

        chroma = if (l > 0.5) {
            ((1.0 - l) * s * 512.0).toInt()
        } else {
            (l * s * 512.0).toInt()
        }

        if (chroma < 1) {
            chroma = 1
        }

        underlayHue = (h * chroma).toInt()

        // Math.random() jitter pinned to 0.5 by the parity captures (see
        // Pix3D class docs): (0.5 * n)|0 - n/2 === 0, so overlayHsl is the
        // unjittered hsl table code — identical on both reference sides.
        var hueParam = hue + (0.5 * 16.0).toInt() - 8
        if (hueParam < 0) hueParam = 0 else if (hueParam > 255) hueParam = 255

        var saturationParam = saturation + (0.5 * 48.0).toInt() - 24
        if (saturationParam < 0) saturationParam = 0 else if (saturationParam > 255) saturationParam = 255

        var lightnessParam = lightness + (0.5 * 48.0).toInt() - 24
        if (lightnessParam < 0) lightnessParam = 0 else if (lightnessParam > 255) lightnessParam = 255

        overlayHsl = getTable(hueParam, saturationParam, lightnessParam)
    }
}
