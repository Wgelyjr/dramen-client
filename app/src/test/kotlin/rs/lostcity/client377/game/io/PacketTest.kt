package rs.lostcity.client377.game.io

import java.util.Random
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Numeric-parity fixtures (plan §7.3a). `Packet.getcrc` is the standard CRC-32
 * (same table/XOR as `java.util.zip.CRC32`), which the TS client also matches —
 * comparing against the JDK implementation cross-checks the port for free.
 */
class PacketTest {

    @Test
    fun crcMatchesJdkImplementation() {
        val random = Random(377)
        for (size in intArrayOf(0, 1, 2, 3, 7, 500, 4096, 65536)) {
            val data = ByteArray(size).also { random.nextBytes(it) }
            val jdk = CRC32().apply { update(data) }.value.toInt()
            assertEquals("size=$size", jdk, Packet.getcrc(data))
        }
    }

    @Test
    fun crcKnownVector() {
        // CRC-32("123456789") = 0xCBF43926
        val vector = "123456789".toByteArray()
        assertEquals(0xCBF43926.toInt(), Packet.getcrc(vector))
    }

    @Test
    fun bigEndianRoundTrips() {
        val packet = Packet(64)
        packet.p1(0xAB)
        packet.p2(0x1234)
        packet.p3(0xABCDEF)
        packet.p4(0x89ABCDEF.toInt())
        val reader = Packet(packet.data)
        assertEquals(0xAB, reader.g1())
        assertEquals(0x1234, reader.g2())
        assertEquals(0xABCDEF, reader.g3())
        assertEquals(0x89ABCDEF.toInt(), reader.g4())
    }

    @Test
    fun gdataRoundTrip() {
        val payload = ByteArray(1200) { (it % 251).toByte() }
        val packet = Packet(payload.size)
        packet.pdata(payload)
        assertArrayEquals(payload, Packet(packet.data).gdata(payload.size))
    }

    @Test
    fun signedCodecs() {
        val data = byteArrayOf(0xFF.toByte(), 0xC4.toByte(), 0x81.toByte(), 0x00.toByte(), 0x7F.toByte())
        assertEquals(0xFFC4, Packet(data).g2())
        assertEquals(-60, Packet(data).g2b())
        assertEquals(-1, Packet(data).g1b())
        val p = Packet(data).also { it.pos = 2 }
        assertEquals(-32512, p.g2b()) // 0x8100
        assertEquals(127, p.g1b()) // 0x7F
    }

    @Test
    fun gjstrIsNewlineTerminatedLikeTheReference() {
        // TS: `while ((b = getUint8(pos++)) !== 10 && pos < length)`, incl. the
        // quirk that a terminator-less final byte at EOF is consumed but dropped
        val packet = Packet(byteArrayOf(65, 66, 67, 10, 120, 121, 0, 10))
        assertEquals("ABC", packet.gjstr())
        assertEquals("xy\u0000", packet.gjstr())
        val eof = Packet(byteArrayOf(65, 66))
        assertEquals("A", eof.gjstr()) // 'B' consumed at EOF and dropped, like TS
    }
}
