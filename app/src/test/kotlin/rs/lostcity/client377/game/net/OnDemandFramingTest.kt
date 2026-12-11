package rs.lostcity.client377.game.net

import java.io.ByteArrayOutputStream
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OnDemandFramingTest {

    private class Collector {
        val completed = mutableMapOf<Pair<Int, Int>, ByteArray?>()

        fun framing() = OnDemandFraming { archive, file, data -> completed[archive to file] = data }

        fun header(archive: Int, file: Int, size: Int, part: Int): ByteArray =
            byteArrayOf(
                archive.toByte(),
                (file ushr 8).toByte(), file.toByte(),
                (size ushr 8).toByte(), size.toByte(),
                part.toByte(),
            )
    }

    @Test
    fun singlePartFileCompletes() {
        val collector = Collector()
        val framing = collector.framing()
        framing.expect(2, 7)
        val payload = ByteArray(120) { (it % 97).toByte() }
        framing.feed(collector.header(2, 7, payload.size, 0))
        framing.feed(payload)
        assertArrayEquals(payload, collector.completed[2 to 7])
    }

    @Test
    fun multiPartFileAcrossFramesCompletes() {
        val collector = Collector()
        val framing = collector.framing()
        framing.expect(0, 517)
        val random = Random(377)
        val payload = ByteArray(1172).also { random.nextBytes(it) }

        // part 0, then part 1+2 in one message, byte-exact.
        val out = ByteArrayOutputStream()
        out.writeBytes(collector.header(0, 517, payload.size, 0)); out.write(payload, 0, 500)
        out.writeBytes(collector.header(0, 517, payload.size, 1)); out.write(payload, 500, 500)
        out.writeBytes(collector.header(0, 517, payload.size, 2)); out.write(payload, 1000, payload.size - 1000)
        // feed in awkward chunk sizes to exercise partial header/part state
        val bytes = out.toByteArray()
        var off = 0
        for (chunk in intArrayOf(1, 7, 2, 503, 9, 498, 6, 512, 4, 6, 5, 512, 200)) {
            if (off >= bytes.size) break
            framing.feed(bytes.copyOfRange(off, minOf(bytes.size, off + chunk)))
            off += chunk
        }
        assertArrayEquals(payload, collector.completed[0 to 517])
    }

    @Test
    fun missingFileCompletesNull() {
        val collector = Collector()
        val framing = collector.framing()
        framing.expect(3, 4000)
        framing.feed(collector.header(3, 4000, 0, 0))
        assert(collector.completed.containsKey(3 to 4000))
        assertNull(collector.completed[3 to 4000])
    }

    @Test
    fun unexpectedResponseIsSkippedByteExactly() {
        val collector = Collector()
        val framing = collector.framing()
        framing.expect(1, 1)

        // An unsolicited 2-part response for 1/99 must not derail 1/1.
        val skip = ByteArray(620) { (it % 251).toByte() }
        val wanted = ByteArray(50) { (it * 3).toByte() }
        framing.feed(collector.header(1, 99, skip.size, 0)); framing.feed(skip.copyOfRange(0, 500))
        framing.feed(collector.header(1, 1, wanted.size, 0)); framing.feed(wanted)
        // second part of the skipped file arrives after our file completed
        framing.feed(collector.header(1, 99, skip.size, 1)); framing.feed(skip.copyOfRange(500, skip.size))

        assertArrayEquals(wanted, collector.completed[1 to 1])
        assertEquals(null, collector.completed[1 to 99])
    }
}
