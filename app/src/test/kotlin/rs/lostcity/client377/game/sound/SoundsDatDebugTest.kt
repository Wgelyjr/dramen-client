package rs.lostcity.client377.game.sound

import java.io.File
import org.junit.Assume
import org.junit.Test
import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/**
 * Parses the real `sounds.dat` (pulled from the device cache when available)
 * through [JagFx.init]; guards the byte-exact synth framing (the optional
 * envelope flags each rewind one byte — dropping a rewind desyncs the file).
 */
class SoundsDatDebugTest {
    @Test
    fun parseDeviceSounds() {
        val f = File("/tmp/opencode/audio/master-sounds-8.bin")
        Assume.assumeTrue(f.isFile)
        val jag = JagFile(f.readBytes())
        val dat = jag.read("sounds.dat")
        check(dat != null && dat.size > 900_000) { "unexpected sounds.dat: ${dat?.size}" }

        var synths = 0
        JagFx.init(Packet(dat)) { _, _ -> synths++ }
        // Reference parse (webclient289 JagFX.ts) reads hundreds of synths.
        check(synths > 200) { "only $synths synths parsed - framing desynced" }

        val pcm = JagFx.generate(1278, 0)
        check(pcm != null && pcm.isNotEmpty()) { "synth 1278 produced no audio" }
        val peak = pcm.maxOf { kotlin.math.abs(it.toInt() - 0x80) }
        check(peak > 16) { "synth 1278 silent (peak $peak)" }
    }
}
