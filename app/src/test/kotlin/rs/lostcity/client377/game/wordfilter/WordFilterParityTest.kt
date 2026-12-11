package rs.lostcity.client377.game.wordfilter

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Test

/**
 * Golden parity suite for the word filter (plan §7.3): replays the TS
 * reference's filter/pack/sanitize output for fixed samples, captured by
 * `webclient289/scripts/capture-wordfilter.ts`. Rows are tab-separated with
 * hex-encoded UTF-8 payloads: `FILTER|PACK|UNPACK<TAB>hex-in<TAB>hex-out`.
 */
class WordFilterParityTest {

    companion object {
        private fun decodeHex(hex: String): String =
            String((0 until hex.length step 2).map { hex.substring(it, it + 2).toInt(16).toByte() }.toByteArray(), Charsets.UTF_8)

        private fun encodeHex(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

        @JvmStatic
        @BeforeClass
        fun unpackWordenc() {
            var dir = File(System.getProperty("user.dir"))
            while (!File(dir, "testdata/wordfilter").isDirectory) {
                dir = requireNotNull(dir.parentFile) { "testdata/wordfilter not found" }
            }
            val data = File(dir, "testdata/wordfilter")
            WordFilter.unpack(rs.lostcity.client377.game.io.JagFile(File(data, "wordenc.jag").readBytes()))
            goldenFile = File(data, "golden.txt")
        }

        private lateinit var goldenFile: File
    }

    @Test
    fun goldenRows() {
        var checked = 0
        goldenFile.readLines().forEach { line ->
            if (line.isEmpty()) return@forEach
            val kind = line.substringBefore('\t')
            val rest = line.substringAfter('\t')
            val input = decodeHex(rest.substringBefore('\t'))
            val expected = rest.substringAfter('\t')
            val actual = when (kind) {
                "FILTER" -> encodeHex(WordFilter.filter(input).toByteArray(Charsets.UTF_8))
                "PACK" -> {
                    val packet = rs.lostcity.client377.game.io.Packet(ByteArray(256))
                    WordPack.pack(packet, input)
                    encodeHex(packet.data.copyOfRange(0, packet.pos))
                }
                "UNPACK" -> encodeHex(WordPack.sanitize(input).toByteArray(Charsets.UTF_8))
                else -> throw IllegalStateException("unknown row: $kind")
            }
            assertEquals("$kind for ${input.replace("\n", "\\n").replace("\t", "\\t")}", expected, actual)
            checked++
        }
        assertEquals("golden row count", 171, checked)
    }
}
