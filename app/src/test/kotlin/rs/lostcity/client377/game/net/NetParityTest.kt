package rs.lostcity.client377.game.net

import java.io.File
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Test
import rs.lostcity.client377.game.io.Isaac
import rs.lostcity.client377.game.io.Packet

/**
 * Golden replay for the login-stack primitives (plan §7.3): ISAAC vectors,
 * `Packet.rsaenc`, `pjstr` — captured by `webclient289/scripts/capture-net.ts`.
 */
class NetParityTest {

    private companion object {
        fun golden(): List<List<String>> {
            var dir = File(System.getProperty("user.dir"))
            while (!File(dir, "testdata/net").isDirectory) {
                dir = requireNotNull(dir.parentFile) { "testdata/net not found" }
            }
            return File(dir, "testdata/net/golden.txt").readLines().filter { it.isNotEmpty() }.map { it.split('\t') }
        }

        fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        fun String.hexToBytes(): ByteArray = ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    @Test
    fun isaacVectors() {
        val rows = golden().filter { it[0] == "ISAAC" }
        assertEquals(3, rows.size)
        for ((_, seedStr, valuesStr) in rows) {
            val seed = seedStr.split(' ').map { it.toInt() }.toIntArray()
            val expected = valuesStr.split(' ').map { it.toInt() }
            val isaac = Isaac(seed)
            for ((i, v) in expected.withIndex()) {
                assertEquals("ISAAC(${seedStr})[$i]", v, isaac.nextInt)
            }
        }
    }

    @Test
    fun rsaencMatchesTsReference() {
        val rows = golden().filter { it[0] == "RSAENC" }
        assertEquals(2, rows.size)
        for ((_, plainHex, cipherHex) in rows) {
            val packet = Packet(ByteArray(5000))
            packet.pdata(plainHex.hexToBytes())
            packet.rsaenc(DEV_RSA_N, DEV_RSA_E)
            assertEquals("rsaenc($plainHex)", cipherHex, packet.data.copyOfRange(0, packet.pos).toHex())
        }
    }

    @Test
    fun pjstrMatchesTsReference() {
        val row = golden().first { it[0] == "PJSTR" }
        val packet = Packet(ByteArray(64))
        packet.pjstr("Test_user1")
        packet.pjstr("")
        assertEquals(row[1], packet.data.copyOfRange(0, packet.pos).toHex())
    }

    @Test
    fun rsaConstantsMatchBundleFallback() {
        // pinned so a key rotation can't silently desync from bundle.ts
        assertEquals(
            BigInteger("7162900525229798032761816791230527296329313291232324290237849263501208207972894053929065636522363163621000728841182238772712427862772219676577293600221789"),
            DEV_RSA_N,
        )
        assertEquals(
            BigInteger("58778699976184461502525193738213253649000149147835990136706041084440742975821"),
            DEV_RSA_E,
        )
    }
}
