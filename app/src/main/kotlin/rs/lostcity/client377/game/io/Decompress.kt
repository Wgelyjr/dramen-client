package rs.lostcity.client377.game.io

import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/**
 * Decompressors for the JS5 container encodings (plan §4 order-1). TS uses
 * hand-ported `BZip2`/`GZip`; the JVM maps these to commons-compress BZip2
 * and `java.util.zip.GZIPInputStream`. Output must be byte-exact with the TS
 * path — covered by Js5FormatTest against captured engine fixtures.
 */
object Decompress {

    fun bzip2(src: ByteArray, srcOff: Int, srcLen: Int, expectedSize: Int): ByteArray {
        ByteArrayInputStream(src, srcOff, srcLen).use { input ->
            BZip2CompressorInputStream(input).use { bz ->
                val out = ByteArray(expectedSize.coerceAtLeast(0))
                var total = 0
                while (total < out.size) {
                    val read = bz.read(out, total, out.size - total)
                    if (read == -1) break
                    total += read
                }
                require(total == out.size) { "bzip2: decoded $total of ${out.size} bytes" }
                return out
            }
        }
    }

    fun gzip(src: ByteArray, expectedSize: Int): ByteArray {
        GZIPInputStream(ByteArrayInputStream(src)).use { gz ->
            val out = ByteArray(expectedSize.coerceAtLeast(0))
            var total = 0
            while (total < out.size) {
                val read = gz.read(out, total, out.size - total)
                if (read == -1) break
                total += read
            }
            require(total == out.size) { "gzip: decoded $total of ${out.size} bytes" }
            return out
        }
    }
}

/**
 * `Js5.getUncompressedPacket` ([webclient500/src/js5/Js5.ts]):
 * `[flag:1][rawLen:4]` header — flag 0 raw, 1 bzip2 (bzip2 body starts at
 * byte 9), 2 gzip.
 */
object Js5Compression {

    fun uncompressed(src: ByteArray): ByteArray {
        val pos = intArrayOf(0)
        val flag = src[pos[0]].toInt() and 0xff; pos[0]++
        val rawLen = readInt(src, pos[0]); pos[0] += 4
        return when (flag) {
            0 -> {
                val out = ByteArray(rawLen)
                System.arraycopy(src, pos[0], out, 0, rawLen)
                out
            }
            1 -> Decompress.bzip2(src, 9, src.size - 9, rawLen)
            // flag 2: [flag][rawLen][compLen] then the gzip stream at byte 9.
            else -> Decompress.gzip(src.copyOfRange(9, src.size), rawLen)
        }
    }

    fun readInt(src: ByteArray, off: Int): Int =
        ((src[off].toInt() and 0xff) shl 24) or
            ((src[off + 1].toInt() and 0xff) shl 16) or
            ((src[off + 2].toInt() and 0xff) shl 8) or
            (src[off + 3].toInt() and 0xff)
}
