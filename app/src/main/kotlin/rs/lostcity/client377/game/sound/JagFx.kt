package rs.lostcity.client377.game.sound

import rs.lostcity.client377.game.io.Packet
import kotlin.math.pow
import kotlin.random.Random

/**
 * Kotlin port of the web client's `src/sound` package (JagFX/Tone/Envelope/
 * Filter): the 317-era procedural sound-effect engine. SYNTH_SOUND packets
 * and SOUND_AREA ambience reference these synths by id; PCM is generated at
 * 22050 Hz exactly like the reference (JagFX.getWave's WAV header is
 * skipped — [JagFx.generate] returns raw unsigned 8-bit samples).
 */

internal class FxEnvelope {
    var length = 0
    var shapeDelta = IntArray(0)
    var shapePeak = IntArray(0)

    var start = 0
    var end = 0
    var form = 0
    private var threshold = 0
    private var position = 0
    private var delta = 0
    private var amplitude = 0
    private var ticks = 0

    fun load(buf: Packet) {
        form = buf.g1()
        start = buf.g4()
        end = buf.g4()
        loadPoints(buf)
    }

    fun loadPoints(buf: Packet) {
        length = buf.g1()
        shapeDelta = IntArray(length)
        shapePeak = IntArray(length)
        for (i in 0 until length) {
            shapeDelta[i] = buf.g2()
            shapePeak[i] = buf.g2()
        }
    }

    fun genInit() {
        threshold = 0
        position = 0
        delta = 0
        amplitude = 0
        ticks = 0
    }

    fun genNext(deltaTime: Int): Int {
        if (ticks >= threshold) {
            // JS reference reads `undefined` (→ 0) when the point list is
            // empty (length 0): amplitude/threshold collapse to 0 forever.
            // Kotlin threw ArrayIndexOutOfBounds there, which crashed
            // JagFx.generate straight through AudioEngine.tick (game cycle).
            val peak = shapePeak.getOrElse(position) { 0 }
            amplitude = peak shl 15
            position++
            if (position >= length) position = length - 1
            val sd = shapeDelta.getOrElse(position) { 0 }
            threshold = ((sd / 65536.0) * deltaTime).toInt()
            if (threshold > ticks) {
                val p2 = shapePeak.getOrElse(position) { 0 }
                delta = ((p2 shl 15) - amplitude) / (threshold - ticks)
            }
        }
        amplitude += delta
        ticks++
        return (amplitude - delta) shr 15
    }
}

internal class FxFilter {
    companion object {
        val coeff = arrayOf(FloatArray(8), FloatArray(8))
        val coeffInt = arrayOf(IntArray(8), IntArray(8))
        var reduceCoeff = 0.0
        var reduceCoeffInt = 0
    }

    var unity = 0f
    var unity16 = 0
    val pairs = IntArray(2)
    var frequencies = Array(2) { arrayOf(IntArray(4), IntArray(4)) }
    var ranges = Array(2) { arrayOf(IntArray(4), IntArray(4)) }
    val unities = IntArray(2)

    fun unpack(buf: Packet, envelope: FxEnvelope) {
        val count = buf.g1()
        pairs[0] = count shr 4
        pairs[1] = count and 0xF

        if (count != 0) {
            unities[0] = buf.g2()
            unities[1] = buf.g2()
            val migration = buf.g1()
            // Reference uses Int32Array(4): pair slots beyond 4 are DROPPED
            // there, but the packet bytes are still consumed. Mirror that.
            for (direction in 0..1) {
                for (pair in 0 until pairs[direction]) {
                    val f = buf.g2()
                    val r = buf.g2()
                    if (pair < 4) {
                        frequencies[direction][0][pair] = f
                        ranges[direction][0][pair] = r
                    }
                }
            }
            for (direction in 0..1) {
                for (pair in 0 until pairs[direction]) {
                    if (migration and (1 shl (direction * 4) shl pair) != 0) {
                        val f = buf.g2()
                        val r = buf.g2()
                        if (pair < 4) {
                            frequencies[direction][1][pair] = f
                            ranges[direction][1][pair] = r
                        }
                    } else if (pair < 4) {
                        frequencies[direction][1][pair] = frequencies[direction][0][pair]
                        ranges[direction][1][pair] = ranges[direction][0][pair]
                    }
                }
            }
            if (migration != 0 || unities[1] != unities[0]) {
                envelope.loadPoints(buf)
            }
        } else {
            unities[0] = 0
            unities[1] = 0
        }
    }

    // Reference keeps `t` (fround(range)/65536.0) and the pitch/radius
    // chain in double, frounding only where it writes Math.fround: the
    // division by 11025.0 stays double into Math.cos, and float(`t`) is a
    // different number than t. All three helpers mirror that exactly.
    private fun radius(pair: Int, direction: Int, t: Double): Double {
        if (pair >= 4) return Double.NaN // reference reads undefined there
        val base = ranges[direction][0][pair]
        val range = ranges[direction][1][pair]
        val value = base + (t * (range - base)).toFloat()
        val scaled = value * 0.0015258789f // 1 / 655.36
        return 1.0 - 10.0.pow((-scaled / 20.0)).toFloat()
    }

    private fun frequency(value: Double): Double {
        val hz = 2f.pow(value.toFloat()) * 32.703197f
        return (hz * 3.1415927f) / 11025.0
    }

    private fun frequencyFor(direction: Int, pair: Int, t: Double): Double {
        if (pair >= 4) return Double.NaN
        val base = frequencies[direction][0][pair]
        val range = frequencies[direction][1][pair]
        val value = base + (t * (range - base)).toFloat()
        val scaled = value * 1.2207031e-4f
        return frequency(scaled.toDouble()) // float32 value widened, as JS does
    }

    @Suppress("CycloneComplexMethod")
    fun calculateCoeffs(direction: Int, t: Double): Int {
        if (direction == 0) {
            val unity = unities[0] + ((unities[1] - unities[0]) * t).toFloat()
            val scaled = unity * 0.0030517578f
            // Reference: reduceCoeff = fround(pow(0.1, fround(scaled/20.0)))
            // stored in a double variable; the base is the double 0.1 — 0.1f
            // is a different number and the IIR filter compounds it.
            reduceCoeff = 0.1.pow((scaled / 20f).toDouble()).toFloat().toDouble()
            reduceCoeffInt = (reduceCoeff * 65536.0).toInt()
        }
        if (pairs[direction] == 0) return 0

        val c = coeff[direction]
        // JS typed-array semantics: reads past length are undefined (NaN),
        // writes past length are dropped — reproduce so >4-pair filters match.
        fun get(i: Int) = if (i in c.indices) c[i] else Float.NaN
        fun set(i: Int, v: Float) {
            if (i in c.indices) c[i] = v
        }

        var r = radius(0, direction, t)
        set(0, -2f * r.toFloat() * kotlin.math.cos(frequencyFor(direction, 0, t)).toFloat())
        set(1, (r * r).toFloat())

        for (pair in 1 until pairs[direction]) {
            r = radius(pair, direction, t)
            val coeff0 = -2f * r.toFloat() * kotlin.math.cos(frequencyFor(direction, pair, t)).toFloat()
            val coeff1 = (r * r).toFloat()
            set(pair * 2 + 1, get(pair * 2 - 1) * coeff1)
            set(pair * 2, get(pair * 2 - 1) * coeff0 + get(pair * 2 - 2) * coeff1)
            var i = pair * 2 - 1
            while (i >= 2) {
                set(i, get(i) + get(i - 1) * coeff0 + get(i - 2) * coeff1)
                i--
            }
            set(1, get(1) + get(0) * coeff0 + coeff1)
            set(0, get(0) + coeff0)
        }

        if (direction == 0) {
            val n = minOf(pairs[0] * 2, c.size)
            for (i in 0 until n) coeff[0][i] = (coeff[0][i] * reduceCoeff).toFloat()
        }
        val n = pairs[direction] * 2
        for (i in 0 until minOf(n, coeffInt[direction].size)) {
            coeffInt[direction][i] = (coeff[direction][i] * 65536f).toInt()
        }
        return n
    }
}

internal class FxTone {
    companion object {
        val buf = IntArray(22050 * 10)
        val noise = IntArray(32768).also { a ->
            // reference uses Math.random() per entry; per-instance noise is
            // equally uncorrelated — audibly identical for these waveforms
            for (i in a.indices) a[i] = if (Random.nextBoolean()) 1 else -1
        }
        val sine = IntArray(32768) { i -> (kotlin.math.sin(i / 5215.1903) * 16384.0).toInt() }

        private val fPos = IntArray(5)
        private val fDel = IntArray(5)
        private val fAmp = IntArray(5)
        private val fMulti = IntArray(5)
        private val fOffset = IntArray(5)
    }

    var frequencyBase = FxEnvelope()
    var amplitudeBase = FxEnvelope()
    var frequencyModRate: FxEnvelope? = null
    var frequencyModRange: FxEnvelope? = null
    var amplitudeModRate: FxEnvelope? = null
    var amplitudeModRange: FxEnvelope? = null
    var release: FxEnvelope? = null
    var attack: FxEnvelope? = null
    val harmonicVolume = IntArray(5)
    val harmonicSemitone = IntArray(5)
    val harmonicDelay = IntArray(5)
    var reverbDelay = 0
    var reverbVolume = 100
    var length = 500
    var start = 0
    var filter: FxFilter? = null
    var filterRange: FxEnvelope? = null

    // Reference: BigInt.asIntN(32, BigInt(a) * BigInt(b) >> 16n) — a 64-bit
    // product shifted, THEN wrapped. Int*Int here wrapped at 32 bits first
    // and silently dropped the high bits of every filter (IIR) product.
    private fun mulShift16(a: Int, b: Int): Int = ((a.toLong() * b.toLong()) shr 16).toInt()

    private fun waveFunc(amplitude: Int, phase: Int, form: Int): Int = when (form) {
        1 -> if ((phase and 0x7fff) < 16384) amplitude else -amplitude
        2 -> (sine[phase and 0x7fff] * amplitude) shr 14
        3 -> (((phase and 0x7fff) * amplitude) shr 14) - amplitude
        4 -> noise[((phase / 2607)) and 0x7fff] * amplitude
        else -> 0
    }

    @Suppress("LongMethod", "CycloneComplexMethod")
    fun generate(sampleCount: Int, lengthMs: Int): IntArray {
        for (sample in 0 until sampleCount) buf[sample] = 0
        if (lengthMs < 10) return buf

        val samplesPerStep = sampleCount.toDouble() / lengthMs

        frequencyBase.genInit()
        amplitudeBase.genInit()

        var frequencyStart = 0
        var frequencyDuration = 0
        var frequencyPhase = 0
        val fmr = frequencyModRate
        val fmg = frequencyModRange
        if (fmr != null && fmg != null) {
            fmr.genInit()
            fmg.genInit()
            frequencyStart = (((fmr.end - fmr.start) * 32.768) / samplesPerStep).toInt()
            frequencyDuration = ((fmr.start * 32.768) / samplesPerStep).toInt()
        }

        var amplitudeStart = 0
        var amplitudeDuration = 0
        var amplitudePhase = 0
        val amr = amplitudeModRate
        val amg = amplitudeModRange
        if (amr != null && amg != null) {
            amr.genInit()
            amg.genInit()
            amplitudeStart = (((amr.end - amr.start) * 32.768) / samplesPerStep).toInt()
            amplitudeDuration = ((amr.start * 32.768) / samplesPerStep).toInt()
        }

        for (harmonic in 0 until 5) {
            if (harmonicVolume[harmonic] != 0) {
                fPos[harmonic] = 0
                fDel[harmonic] = (harmonicDelay[harmonic] * samplesPerStep).toInt()
                fAmp[harmonic] = ((harmonicVolume[harmonic] shl 14) / 100)
                fMulti[harmonic] = (((frequencyBase.end - frequencyBase.start) * 32.768 *
                    1.0057929410678534.pow(harmonicSemitone[harmonic].toDouble())) /
                    samplesPerStep).toInt()
                fOffset[harmonic] = ((frequencyBase.start * 32.768) / samplesPerStep).toInt()
            }
        }

        for (sample in 0 until sampleCount) {
            var frequency = frequencyBase.genNext(sampleCount)
            var amplitude = amplitudeBase.genNext(sampleCount)

            if (fmr != null && fmg != null) {
                val rate = fmr.genNext(sampleCount)
                val range = fmg.genNext(sampleCount)
                frequency += waveFunc(range, frequencyPhase, fmr.form) shr 1
                frequencyPhase += mulShift16(rate, frequencyStart) + frequencyDuration
            }

            if (amr != null && amg != null) {
                val rate = amr.genNext(sampleCount)
                val range = amg.genNext(sampleCount)
                amplitude = (amplitude * ((waveFunc(range, amplitudePhase, amr.form) shr 1) + 32768)) shr 15
                amplitudePhase += mulShift16(rate, amplitudeStart) + amplitudeDuration
            }

            for (harmonic in 0 until 5) {
                if (harmonicVolume[harmonic] != 0) {
                    val position = sample + fDel[harmonic]
                    if (position < sampleCount) {
                        buf[position] += waveFunc(
                            (amplitude * fAmp[harmonic]) shr 15,
                            fPos[harmonic],
                            frequencyBase.form,
                        )
                        fPos[harmonic] += mulShift16(frequency, fMulti[harmonic]) + fOffset[harmonic]
                    }
                }
            }
        }

        val rel = release
        val att = attack
        if (rel != null && att != null) {
            rel.genInit()
            att.genInit()
            var counter = 0
            var muted = true
            for (sample in 0 until sampleCount) {
                val releaseValue = rel.genNext(sampleCount)
                val attackValue = att.genNext(sampleCount)
                val threshold = if (muted) {
                    rel.start + (((rel.end - rel.start) * releaseValue) shr 8)
                } else {
                    rel.start + (((rel.end - rel.start) * attackValue) shr 8)
                }
                counter += 256
                if (counter >= threshold) {
                    counter = 0
                    muted = !muted
                }
                if (muted) buf[sample] = 0
            }
        }

        if (reverbDelay > 0 && reverbVolume > 0) {
            val echoStart = (reverbDelay * samplesPerStep).toInt()
            for (sample in echoStart until sampleCount) {
                // reference: (Math.imul(buf[x], reverbVolume) / 100) | 0
                buf[sample] += (buf[sample - echoStart] * reverbVolume) / 100
            }
        }

        val flt = filter
        val frange = filterRange
        if (flt != null && frange != null && (flt.pairs[0] > 0 || flt.pairs[1] > 0)) {
            frange.genInit()
            var range = frange.genNext(sampleCount + 1)
            var coeff0 = flt.calculateCoeffs(0, range / 65536.0)
            var coeff1 = flt.calculateCoeffs(1, range / 65536.0)

            if (sampleCount >= coeff0 + coeff1) {
                var sample = 0
                var limit = coeff1
                if (coeff1 > sampleCount - coeff0) limit = sampleCount - coeff0

                while (sample < limit) {
                    var value = mulShift16(buf[sample + coeff0], FxFilter.reduceCoeffInt)
                    for (i in 0 until coeff0) {
                        value += mulShift16(buf[sample + coeff0 - i - 1], FxFilter.coeffInt[0][i])
                    }
                    for (i in 0 until sample) {
                        value -= mulShift16(buf[sample - i - 1], FxFilter.coeffInt[1][i])
                    }
                    buf[sample] = value
                    range = frange.genNext(sampleCount + 1)
                    sample++
                }

                val step = 128
                var next = step
                while (true) {
                    if (next > sampleCount - coeff0) next = sampleCount - coeff0
                    while (sample < next) {
                        var value = mulShift16(buf[sample + coeff0], FxFilter.reduceCoeffInt)
                        for (i in 0 until coeff0) {
                            value += mulShift16(buf[sample + coeff0 - i - 1], FxFilter.coeffInt[0][i])
                        }
                        for (i in 0 until coeff1) {
                            value -= mulShift16(buf[sample - i - 1], FxFilter.coeffInt[1][i])
                        }
                        buf[sample] = value
                        range = frange.genNext(sampleCount + 1)
                        sample++
                    }
                    if (sample >= sampleCount - coeff0) {
                        while (sample < sampleCount) {
                            var value = 0
                            var i = sample + coeff0 - sampleCount
                            while (i < coeff0) {
                                value += mulShift16(buf[sample + coeff0 - i - 1], FxFilter.coeffInt[0][i])
                                i++
                            }
                            for (j in 0 until coeff1) {
                                value -= mulShift16(buf[sample - j - 1], FxFilter.coeffInt[1][j])
                            }
                            buf[sample] = value
                            frange.genNext(sampleCount + 1)
                            sample++
                        }
                        break
                    }
                    coeff0 = flt.calculateCoeffs(0, range / 65536.0)
                    coeff1 = flt.calculateCoeffs(1, range / 65536.0)
                    next += step
                }
            }
        }

        for (sample in 0 until sampleCount) {
            if (buf[sample] < -32768) buf[sample] = -32768
            if (buf[sample] > 32767) buf[sample] = 32767
        }
        return buf
    }

    fun load(buf: Packet) {
        frequencyBase = FxEnvelope().also { it.load(buf) }
        amplitudeBase = FxEnvelope().also { it.load(buf) }

        if (buf.g1() != 0) {
            buf.pos--
            frequencyModRate = FxEnvelope().also { it.load(buf) }
            frequencyModRange = FxEnvelope().also { it.load(buf) }
        }
        if (buf.g1() != 0) {
            buf.pos--
            amplitudeModRate = FxEnvelope().also { it.load(buf) }
            amplitudeModRange = FxEnvelope().also { it.load(buf) }
        }
        if (buf.g1() != 0) {
            buf.pos--
            release = FxEnvelope().also { it.load(buf) }
            attack = FxEnvelope().also { it.load(buf) }
        }

        for (harmonic in 0 until 10) {
            val volume = buf.gsmart()
            if (volume == 0) break
            harmonicVolume[harmonic] = volume
            harmonicSemitone[harmonic] = buf.gsmarts()
            harmonicDelay[harmonic] = buf.gsmart()
        }

        reverbDelay = buf.gsmart()
        reverbVolume = buf.gsmart()
        length = buf.g2()
        start = buf.g2()

        filter = FxFilter()
        filterRange = FxEnvelope()
        filter!!.unpack(buf, filterRange!!)
    }
}

/**
 * Synth registry: id -> tone stack (JagFX.ts). [generate] returns the
 * unsigned 8-bit PCM the reference packs into a WAV container; loop
 * expansion mirrors makeSound.
 */
object JagFx {
    const val WAVE_RATE = 22050

    internal class Synth {
        val tones = arrayOfNulls<FxTone>(10)
        var loopBegin = 0
        var loopEnd = 0

        fun load(dat: Packet) {
            for (tone in 0 until 10) {
                if (dat.g1() != 0) {
                    dat.pos--
                    tones[tone] = FxTone().also { it.load(dat) }
                }
            }
            loopBegin = dat.g2()
            loopEnd = dat.g2()
        }

        fun optimiseStart(): Int {
            var startT = 9999999
            for (i in 0 until 10) {
                val tone = tones[i]
                if (tone != null && (tone.start / 20) < startT) startT = tone.start / 20
            }
            if (loopBegin < loopEnd && (loopBegin / 20) < startT) startT = loopBegin / 20
            if (startT == 9999999 || startT == 0) return 0
            for (i in 0 until 10) {
                tones[i]?.let { it.start -= startT * 20 }
            }
            if (loopBegin < loopEnd) {
                loopBegin -= startT * 20
                loopEnd -= startT * 20
            }
            return startT
        }
    }

    // Reference: `static synth: JagFX[] = []` is a SPARSE JS array keyed by id
    // (sounds.dat ids run past 1278); delays stays Int32Array(1000) so writes
    // past 1000 are dropped and reads return 0 there.
    private val synth = HashMap<Int, Synth>()
    val delays = IntArray(1000)

    /** scratch buffers, mirroring waveBytes/waveBuffer. */
    private val waveBytes = ByteArray(22050 * 20)

    fun init(dat: Packet) {
        init(dat, null)
    }

    /** @param trace invoked with (synthId, bytesConsumed) per loaded synth. */
    fun init(dat: Packet, trace: ((Int, Int) -> Unit)?) {
        while (true) {
            val id = dat.g2()
            if (id == 65535) break
            val before = dat.pos
            val s = Synth().also { it.load(dat) }
            synth[id] = s
            // Reference calls optimiseStart() for EVERY id (it strips the
            // tone start offset — a side effect the waveform depends on);
            // only the delays[] write hits the 1000-slot Int32Array bound.
            // Gating the call itself (as this used to) left id >= 1000 synths
            // un-stripped: wrong length + pre-roll — the "wrong axe sound"
            // (woodchop1 is id 1925).
            val d = s.optimiseStart()
            if (id in delays.indices) delays[id] = d
            trace?.invoke(id, dat.pos - before)
        }
    }

    /** @return unsigned 8-bit mono PCM at 22050 Hz, or null for unknown ids. */
    fun generate(id: Int, loopCount: Int): ByteArray? {
        val sound = synth[id] ?: return null
        val length = sound.makeSound(loopCount)
        if (length <= 0) return null
        // samples live at [44, 44+length) (the reference's WAV header offset)
        return waveBytes.copyOfRange(44, 44 + length)
    }

    private fun Synth.makeSound(loopCountIn: Int): Int {
        var duration = 0
        for (i in 0 until 10) {
            val tone = tones[i]
            if (tone != null && tone.length + tone.start > duration) {
                duration = tone.length + tone.start
            }
        }
        if (duration == 0) return 0

        var sampleCount = duration * 22050 / 1000
        var loopStart = loopBegin * 22050 / 1000
        var loopStop = loopEnd * 22050 / 1000
        var loopCount = loopCountIn
        if (loopStart < 0 || loopStart > sampleCount || loopStop < 0 ||
            loopStop > sampleCount || loopStart >= loopStop
        ) {
            loopCount = 0
        }

        var totalSampleCount = sampleCount + (loopStop - loopStart) * (loopCount - 1)
        if (totalSampleCount + 44 > waveBytes.size) return 0

        // silence = 0x80 (unsigned-8 midpoint), starting past the WAV offset
        for (sample in 44 until totalSampleCount + 44) waveBytes[sample] = -128

        for (i in 0 until 10) {
            val tone = tones[i] ?: continue
            val toneSampleCount = tone.length * 22050 / 1000
            val start = tone.start * 22050 / 1000
            val out = tone.generate(toneSampleCount, tone.length)
            for (sample in 0 until toneSampleCount) {
                // accumulate mod 256, exactly like the reference Uint8Array
                val idx = sample + start + 44
                waveBytes[idx] = (
                    waveBytes[idx].toInt() + (((out[sample] shr 8) shl 24) shr 24)
                    ).toByte()
            }
        }

        if (loopCount > 1) {
            loopStart += 44
            loopStop += 44
            sampleCount += 44
            totalSampleCount += 44

            val endOffset = totalSampleCount - sampleCount
            for (sample in sampleCount - 1 downTo loopStop) {
                waveBytes[sample + endOffset] = waveBytes[sample]
            }
            for (loop in 1 until loopCount) {
                val offset = (loopStop - loopStart) * loop
                for (sample in loopStart until loopStop) {
                    waveBytes[sample + offset] = waveBytes[sample]
                }
            }
            totalSampleCount -= 44
        }
        return totalSampleCount
    }
}
