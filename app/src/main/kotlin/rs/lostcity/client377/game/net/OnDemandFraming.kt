package rs.lostcity.client377.game.net

/**
 * Pure inbound framing for the on-demand WS protocol (plan §7.3a: framework-
 * free so the byte-path is unit-testable):
 *
 * `[archive][file hi][file lo][size hi][size lo][part]` + up to 500 payload
 * bytes per part; `size == 0` = missing. Parts may span WS frames; responses
 * for un-expected files are skipped byte-exactly.
 */
class OnDemandFraming(
    private val fileComplete: (archive: Int, file: Int, data: ByteArray?) -> Unit,
) {

    private val expecting = HashSet<Long>()
    private val buffers = HashMap<Long, ByteArray>()

    private val header = ByteArray(HEADER_BYTES)
    private var headerSize = 0
    private var inHeader = true
    private var currentKey = -1L
    private var currentKnown = false
    private var currentMissing = false
    private var dest = 0
    private var partBytesLeft = 0

    /** Register an upcoming response so its bytes are collected. */
    fun expect(archive: Int, file: Int) {
        expecting += key(archive, file)
    }

    /** Forget state for a file (cancelled / retrying request). */
    fun abandon(archive: Int, file: Int) {
        val k = key(archive, file)
        expecting -= k
        buffers -= k
    }

    fun feed(bytes: ByteArray) {
        var offset = 0
        while (offset < bytes.size) {
            if (inHeader) {
                val take = minOf(HEADER_BYTES - headerSize, bytes.size - offset)
                bytes.copyInto(header, headerSize, offset, offset + take)
                headerSize += take
                offset += take
                if (headerSize == HEADER_BYTES) handleHeader()
            } else {
                val take = minOf(partBytesLeft, bytes.size - offset)
                if (take > 0) {
                    val target = buffers[currentKey]
                    if (currentKnown && target != null) {
                        bytes.copyInto(target, dest, offset, offset + take)
                    }
                    dest += take
                    partBytesLeft -= take
                    offset += take
                }
                if (partBytesLeft <= 0) finishPart()
            }
        }
    }

    private fun handleHeader() {
        inHeader = false
        headerSize = 0
        val archive = header[0].toInt() and 0xff
        val file = ((header[1].toInt() and 0xff) shl 8) or (header[2].toInt() and 0xff)
        val size = ((header[3].toInt() and 0xff) shl 8) or (header[4].toInt() and 0xff)
        val part = header[5].toInt() and 0xff
        currentKey = key(archive, file)
        currentKnown = expecting.contains(currentKey)
        currentMissing = size == 0

        if (size == 0) {
            partBytesLeft = 0
            finishPart()
            return
        }
        if (currentKnown) {
            buffers.getOrPut(currentKey) { ByteArray(size) }
            dest = part * MAX_PART
        }
        partBytesLeft = minOf(MAX_PART, size - part * MAX_PART)
    }

    private fun finishPart() {
        inHeader = true
        if (!currentKnown || currentKey == -1L) return

        if (currentMissing) {
            expecting -= currentKey
            val k = currentKey
            currentKey = -1L
            fileComplete(archiveOf(k), fileOf(k), null)
            return
        }

        val data = buffers[currentKey] ?: return
        if (dest >= data.size) {
            val k = currentKey
            buffers -= k
            expecting -= k
            currentKey = -1L
            fileComplete(archiveOf(k), fileOf(k), data)
        }
    }

    companion object {
        const val HEADER_BYTES = 6
        const val MAX_PART = 500

        fun key(archive: Int, file: Int): Long = archive.toLong() * 0x100000L + file.toLong()
        fun archiveOf(key: Long): Int = (key / 0x100000L).toInt()
        fun fileOf(key: Long): Int = (key % 0x100000L).toInt()
    }
}
