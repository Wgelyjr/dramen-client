package rs.lostcity.client377.game.io

import java.io.ByteArrayOutputStream

/**
 * Jag32 archive container used by the 377 web layer's category routes and the
 * on-demand service (the 289/377-era cache; the 500-era JS5 format is a
 * different container and is *not* what `engine-377` speaks).
 *
 * Wire truth (verified against the live engine 2026-12-08, see PORTING.md
 * "format notes"):
 *  - blob = `[unpackedSize:3][packedSize:3]` + payload; payload is bzip2 when
 *    sizes differ, raw when equal.
 *  - The bzip2 streams carry the block magic only — the 4-byte `BZh9` stream
 *    header is stripped by the packer (we re-prepend it for commons-compress).
 *  - The decompressed payload of a *compressed* jag starts directly at
 *    `[fileCount:2][dir…]`; a *raw* jag keeps its 6-byte header (`JagFile.ts`
 *    branches exactly this way: raw reads from the original buffer, unpacked
 *    replaces it).
 *  - dir entry = `[hash:4][unpackedSize:3][packedSize:3]`; entries in order,
 *    data section follows the directory, files packed per-entry when needed.
 */
class JagFile(src: ByteArray) {

    private val payload: ByteArray
    private val payloadIsRaw: Boolean

    val fileCount: Int
    private val fileHash: IntArray
    private val fileUnpackedSize: IntArray
    private val filePackedSize: IntArray
    private val fileOffset: IntArray

    init {
        val unpackedSize = read3(src, 0)
        val packedSize = read3(src, 3)
        if (unpackedSize == packedSize) {
            payload = src
            payloadIsRaw = true
        } else {
            payload = bzip2(src, 6, src.size - 6, unpackedSize)
            payloadIsRaw = false
        }

        val headerSize = if (payloadIsRaw) 6 else 0
        fileCount = ((payload[headerSize].toInt() and 0xff) shl 8) or (payload[headerSize + 1].toInt() and 0xff)

        fileHash = IntArray(fileCount)
        fileUnpackedSize = IntArray(fileCount)
        filePackedSize = IntArray(fileCount)
        fileOffset = IntArray(fileCount)

        var pos = headerSize + 2
        var offset = pos + fileCount * 10
        for (i in 0 until fileCount) {
            fileHash[i] = read4(payload, pos)
            fileUnpackedSize[i] = read3(payload, pos + 4)
            filePackedSize[i] = read3(payload, pos + 7)
            fileOffset[i] = offset
            pos += 10
            offset += filePackedSize[i]
        }
    }

    fun findFile(name: String): Int {
        val hash = genHash(name)
        for (i in 0 until fileCount) {
            if (fileHash[i] == hash) return i
        }
        return -1
    }

    fun read(name: String): ByteArray? {
        val index = findFile(name)
        return if (index == -1) null else readIndex(index)
    }

    fun readIndex(index: Int): ByteArray? {
        if (index < 0 || index >= fileCount) return null
        val start = fileOffset[index]
        val packed = filePackedSize[index]
        val unpacked = fileUnpackedSize[index]
        val slice = payload.copyOfRange(start, start + packed)
        return if (packed == unpacked) slice else bzip2(slice, 0, slice.size, unpacked)
    }

    companion object {
        /** RS name hash used for jag directory entries (`JagFile.genHash`). */
        fun genHash(name: String): Int {
            var hash = 0
            val upper = name.uppercase()
            for (element in upper) {
                hash = hash * 61 + element.code - 32
            }
            return hash
        }

        /**
         * LC-packaged bzip2: block-magic-only stream — prepend the stripped
         * `BZh9` stream header before decoding (verified: standard decoders
         * reproduce the declared sizes byte-exactly once re-prepended).
         */
        fun bzip2(src: ByteArray, off: Int, len: Int, expectedSize: Int): ByteArray {
            val stream = ByteArrayOutputStream(4 + len).apply {
                write("BZh9".toByteArray())
                write(src, off, len)
            }.toByteArray()
            return Decompress.bzip2(stream, 0, stream.size, expectedSize)
        }

        private fun read3(src: ByteArray, off: Int): Int =
            ((src[off].toInt() and 0xff) shl 16) or ((src[off + 1].toInt() and 0xff) shl 8) or (src[off + 2].toInt() and 0xff)

        private fun read4(src: ByteArray, off: Int): Int =
            ((src[off].toInt() and 0xff) shl 24) or
                ((src[off + 1].toInt() and 0xff) shl 16) or
                ((src[off + 2].toInt() and 0xff) shl 8) or
                (src[off + 3].toInt() and 0xff)
    }
}
