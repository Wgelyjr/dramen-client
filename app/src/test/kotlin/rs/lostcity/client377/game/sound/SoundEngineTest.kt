package rs.lostcity.client377.game.sound

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

/**
 * Synth pipeline smoke tests (docs/android-bugs.md music slice): the
 * shipped soundfont must parse and render audible audio through the Kotlin
 * TinySoundFont port, and a real RS .mid must parse and drive it.
 */
class SoundEngineTest {

    private fun repoFile(vararg parts: String): File? {
        // Tests run with the module dir as cwd; walk up to the monorepo root.
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val f = File(dir, parts.joinToString("/"))
            if (f.exists()) return f
            dir = dir.parentFile
        }
        return null
    }

    @Test
    fun soundfontLoads() {
        val sf2 = repoFile("kotlinclient377", "app", "src", "main", "assets", "soundfonts", "SCC1_Florestan.sf2")
        Assume.assumeTrue("bundled soundfont missing", sf2 != null)
        val tsf = TinySoundFont.load(sf2!!.readBytes())
        assertTrue("no presets parsed", tsf.presetCount() > 0)
    }

    @Test
    fun renderIsNotSilent() {
        val sf2 = repoFile("kotlinclient377", "app", "src", "main", "assets", "soundfonts", "SCC1_Florestan.sf2")
        Assume.assumeTrue("bundled soundfont missing", sf2 != null)
        val tsf = TinySoundFont.load(sf2!!.readBytes())
        tsf.setOutput(22050, 0f)
        tsf.setMaxVoices(64)
        assertTrue(tsf.channelSetPresetNumber(0, 0))
        tsf.channelNoteOn(0, 60, 1f)
        val buf = FloatArray(2048 * 2)
        var peak = 0f
        repeat(20) {
            tsf.renderFloat(buf, 2048)
            for (v in buf) if (kotlin.math.abs(v) > peak) peak = kotlin.math.abs(v)
        }
        assertTrue("rendered silence (peak=$peak)", peak > 0.001f)
    }

    @Test
    fun midiparseAndPlayback() {
        val sf2 = repoFile("kotlinclient377", "app", "src", "main", "assets", "soundfonts", "SCC1_Florestan.sf2")
        val songsDir = repoFile("content", "songs")
        Assume.assumeTrue("assets missing", sf2 != null && songsDir?.isDirectory == true)
        // not the literal silence test file; scape_main is login song 0
        val mid = File(songsDir!!, "scape_main.mid").takeIf { it.isFile }
            ?: songsDir.listFiles { f -> f.extension == "mid" }?.maxByOrNull { it.length() }
        Assume.assumeNotNull(mid)
        val tsf = TinySoundFont.load(sf2!!.readBytes())
        tsf.setOutput(SmfPlayer.SAMPLE_RATE, 0f)
        tsf.setMaxVoices(64)
        val player = SmfPlayer(tsf)
        val song = player.parse(mid!!.readBytes())
        assertTrue("no midi events in ${mid.name}", song.events.isNotEmpty())
        assertTrue("zero-length song", song.lengthSamples > 0f)

        player.play(mid.readBytes(), loop = false)
        val buf = FloatArray(2048 * 2)
        var peak = 0f
        // ~10 s of audio; RS songs start within the first seconds
        repeat(110) {
            player.process(2048)
            tsf.renderFloat(buf, 2048)
            for (v in buf) if (kotlin.math.abs(v) > peak) peak = kotlin.math.abs(v)
        }
        assertTrue("midi playback silent for ${mid.name} (peak=$peak)", peak > 0.001f)
    }

    @Test
    fun jingleAndLoopFlags() {
        val sf2 = repoFile("kotlinclient377", "app", "src", "main", "assets", "soundfonts", "SCC1_Florestan.sf2")
        val jingles = repoFile("content", "jingles")
        Assume.assumeTrue("assets missing", sf2 != null && jingles?.isDirectory == true)
        val mid = jingles!!.listFiles { f -> f.extension == "mid" }?.firstOrNull()
        Assume.assumeNotNull(mid)
        val tsf = TinySoundFont.load(sf2!!.readBytes())
        tsf.setOutput(SmfPlayer.SAMPLE_RATE, 0f)
        val player = SmfPlayer(tsf)
        player.play(mid!!.readBytes(), loop = false)
        // process past the song end: one-shots must flip `finished`
        repeat(300) { player.process(2048) }
        assertTrue("one-shot never finished", player.finished)
    }
}
