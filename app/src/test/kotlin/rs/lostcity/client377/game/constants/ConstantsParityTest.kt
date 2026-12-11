package rs.lostcity.client377.game.constants

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Replays `testdata/constants/golden.txt` (exported from the engine's
 * ServerGameProt/ClientGameProt by `webclient289/scripts/gen-constants.ts`)
 * against the generated Kotlin constants — the §7.2 codegen loop.
 */
class ConstantsParityTest {

    private companion object {
        fun goldenRows(): List<List<String>> {
            var dir = File(System.getProperty("user.dir"))
            while (!File(dir, "testdata/constants").isDirectory) {
                dir = requireNotNull(dir.parentFile) { "testdata/constants not found" }
            }
            return File(dir, "testdata/constants/golden.txt").readLines().filter { it.isNotEmpty() }.map { it.split('\t') }
        }

        fun constOf(cls: Class<*>, name: String): Int =
            cls.getDeclaredField(name).getInt(null) // const val → static field
    }

    @Test
    fun serverProtMatchesEngine() {
        var rows = 0
        for ((_, name, opcode, size) in goldenRows().filter { it[0] == "SERVER" }) {
            assertEquals("ServerProt.$name", opcode.toInt(), constOf(ServerProt::class.java, name))
            assertEquals("ServerProt.SIZES[$opcode]", size.toInt(), ServerProt.SIZES[opcode.toInt()])
            rows++
        }
        assertEquals(64, rows)
    }

    @Test
    fun clientProtMatchesEngine() {
        var rows = 0
        for ((_, name, opcode) in goldenRows().filter { it[0] == "CLIENT" }) {
            assertEquals("ClientProt.$name", opcode.toInt(), constOf(ClientProt::class.java, name))
            rows++
        }
        assertEquals(80, rows)
    }

    @Test
    fun zoneProtMatchesEngine() {
        var rows = 0
        for ((_, name, opcode, size) in goldenRows().filter { it[0] == "ZONE" }) {
            assertEquals("ServerZoneProt.$name", opcode.toInt(), constOf(ServerZoneProt::class.java, name))
            assertEquals("ServerZoneProt.SIZES[$opcode]", size.toInt(), ServerZoneProt.SIZES[opcode.toInt()])
            rows++
        }
        assertEquals(11, rows)
    }
}
