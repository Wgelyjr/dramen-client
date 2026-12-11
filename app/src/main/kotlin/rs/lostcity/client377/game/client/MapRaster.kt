package rs.lostcity.client377.game.client

import rs.lostcity.client377.game.dash3d.Pix3D

/**
 * Shell-only top-down raster of a built world (debug view of the golden
 * `ClientBuild` buffers: floors/overlays/shadow/lightmap/mapl). Not the TS
 * minimap pipeline — the 377 mapback arrives with the interface phase; this
 * exists so the map build is *visible* on device before scene rendering.
 * Deterministic: pure function of [ClientBuild] state at `finishBuild` time.
 */
object MapRaster {

    /** ARGB8888 pixels, [size]x[size], tile (x,z) at pixel (x,z). */
    fun render(build: ClientBuild, mapl: Array<Array<ByteArray>>, size: Int): IntArray {
        val out = IntArray(size * size)
        for (x in 0 until size) {
            for (z in 0 until size) {
                val t1 = build.floort1[0][x][z].toInt().and(0xff)
                val t2 = build.floort2[0][x][z].toInt().and(0xff)
                val floors = build.floors[0][x][z].toInt().and(0xff)
                val floorr = build.floorr[0][x][z].toInt().and(0xff)
                val shadow = build.shadow[0][x][z].toInt().and(0xff)
                var colour = Pix3D.colourTable[t1.and(0x7f)]

                if (floors and 0x2 != 0 && t2 != 0) {
                    // overlay floor wins; floorr bit 0 blends it with the underlay
                    val overlay = Pix3D.colourTable[t2.and(0x7f)]
                    colour = if (floorr and 0x1 != 0) blend(colour, overlay, 0.5f) else overlay
                }

                if (shadow != 0) {
                    colour = dim(colour, 0.55f)
                }
                if (mapl[0][x][z].toInt().and(0x10) != 0) {
                    // indoors (MapFlag.Indoors): darken everything else
                    colour = dim(colour, 0.75f)
                }
                out[x * size + z] = 0xff000000.toInt() or colour
            }
        }
        return out
    }

    private fun dim(rgb: Int, factor: Float): Int {
        val r = ((rgb shr 16 and 0xff) * factor).toInt()
        val g = ((rgb shr 8 and 0xff) * factor).toInt()
        val b = ((rgb and 0xff) * factor).toInt()
        return r shl 16 or (g shl 8) or b
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        val r = (a shr 16 and 0xff) * (1 - t) + (b shr 16 and 0xff) * t
        val g = (a shr 8 and 0xff) * (1 - t) + (b shr 8 and 0xff) * t
        val bl = (a and 0xff) * (1 - t) + (b and 0xff) * t
        return r.toInt() shl 16 or (g.toInt() shl 8) or bl.toInt()
    }
}
