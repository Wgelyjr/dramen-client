package rs.lostcity.client377.game.io

import java.io.ByteArrayOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JagFileTest {

    @Test
    fun genHashKnownVectors() {
        // Pinned against the live engine's versionlist directory (2026-12-08).
        assertEquals(-1761598724, JagFile.genHash("model_crc"))
        assertEquals(252137566, JagFile.genHash("model_version"))
        assertEquals(-706585152, JagFile.genHash("model_index"))
    }

    /** Builds `[u3][p3][count][dir][data]` with sizes equal (raw jag). */
    private fun buildRawJag(files: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        val dirSize = 2 + files.size * 10
        var offset = dirSize
        out.write((files.size ushr 8) and 0xff)
        out.write(files.size and 0xff)
        for ((name, data) in files) {
            val h = JagFile.genHash(name)
            out.write(h ushr 24); out.write(h ushr 16); out.write(h ushr 8); out.write(h)
            write3(out, data.size); write3(out, data.size)
            offset += data.size
        }
        files.forEach { out.write(it.second) }
        val body = out.toByteArray()
        assertEquals(offset, body.size)
        return header(body.size, body.size) + body
    }

    private fun header(unpacked: Int, packed: Int): ByteArray = byteArrayOf(
        (unpacked ushr 16).toByte(), (unpacked ushr 8).toByte(), unpacked.toByte(),
        (packed ushr 16).toByte(), (packed ushr 8).toByte(), packed.toByte(),
    )

    private fun write3(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 16) and 0xff); out.write((v ushr 8) and 0xff); out.write(v and 0xff)
    }

    @Test
    fun rawJagParsesByName() {
        val files = listOf(
            "model_crc" to ByteArray(64) { (it % 17).toByte() },
            "model_version" to ByteArray(32) { (it * 3 % 251).toByte() },
        )
        val jag = JagFile(buildRawJag(files))
        assertEquals(2, jag.fileCount)
        assertArrayEquals(files[0].second, jag.read("model_crc"))
        assertArrayEquals(files[1].second, jag.read("model_version"))
        assertNull(jag.read("missing"))
    }

    @Test
    fun wholeArchiveBzip2JagParses() {
        val data = ByteArray(2048) { (it * 7 % 253).toByte() }

        // Compressed jags carry the payload starting at the file-count field
        // (verified against the live wire; see JagFile KDoc).
        val payload = ByteArrayOutputStream()
        payload.write(0); payload.write(1)
        val h = JagFile.genHash("data")
        payload.write(h ushr 24); payload.write(h ushr 16); payload.write(h ushr 8); payload.write(h)
        write3(payload, data.size); write3(payload, data.size)
        payload.write(data)
        val payloadBytes = payload.toByteArray()

        val compressed = ByteArrayOutputStream().let { out ->
            BZip2CompressorOutputStream(out).use { it.write(payloadBytes) }
            out.toByteArray()
        }
        // LC strips the 4-byte BZh9 stream header; emulate that.
        assertEquals("BZh9", String(compressed, 0, 4, Charsets.ISO_8859_1))
        val stripped = compressed.copyOfRange(4, compressed.size)

        val blob = header(payloadBytes.size, stripped.size) + stripped
        val jag = JagFile(blob)
        assertEquals(1, jag.fileCount)
        assertArrayEquals(data, jag.read("data"))
    }
}
