package rs.lostcity.client377.game.sound

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.tan

/**
 * Kotlin port of schellingb's TinySoundFont (`tsf.h`). This is the SAME synth
 * engine the web client runs via `tinymidipcm.wasm`, paired with the SAME
 * SoundFont2 (SCC1_Florestan), so music sounds identical on both platforms.
 *
 * Behavior-preserving deviations from the C:
 *  - SF2 only (no SF3/ogg sample decoding; our font is plain SF2);
 *  - stereo-interleaved output only;
 *  - modulators ignored, exactly like upstream tsf ("TODO" in its source);
 *  - thread-safety: single owner (the music render thread) — callers marshal.
 */
class TinySoundFont private constructor(
    val presets: Array<Preset>,
    private val fontSamples: FloatArray,
) {
    private val presetNum: Int = presets.size
    private var voices = ArrayList<Voice>()
    private var maxVoiceNum = 0
    private var voicePlayIndex = 0

    private var outSampleRate = 44100f
    private var globalGainDB = 0f
    private var channels: Array<Channel>? = null
    private var activeChannel = 0

    // ---------------------------------------------------------------- public

    fun setOutput(sampleRate: Int, globalGainDb: Float = 0f) {
        outSampleRate = (if (sampleRate >= 1) sampleRate else 44100).toFloat()
        globalGainDB = globalGainDb
    }

    fun setGlobalGainDb(db: Float) {
        globalGainDB = db
    }

    /** tsf_set_max_voices: pre-allocates the pool; note-on steals release voices. */
    fun setMaxVoices(max: Int) {
        val newVoiceNum = maxOf(voices.size, max)
        while (voices.size < newVoiceNum) voices.add(Voice())
        maxVoiceNum = newVoiceNum
    }

    fun reset() {
        for (v in voices) {
            if (v.playingPreset != -1 &&
                (v.ampenv.segment < SEGMENT_RELEASE || v.ampenv.parameters.release != 0f)
            ) {
                voiceEndQuick(v)
            }
        }
        channels = null
    }

    fun activeVoiceCount(): Int = voices.count { it.playingPreset != -1 }

    fun presetCount(): Int = presetNum

    fun presetIndexOf(bank: Int, number: Int): Int =
        presets.indexOfFirst { it.preset == number && it.bank == bank }

    fun noteOn(presetIndex: Int, key: Int, vel: Float): Boolean {
        if (presetIndex < 0 || presetIndex >= presetNum) return true
        if (vel <= 0f) {
            noteOff(presetIndex, key)
            return true
        }
        val midiVelocity = (vel * 127f).toInt()
        val thisPlayIndex = voicePlayIndex++

        for (region in presets[presetIndex].regions) {
            if (key < region.lokey || key > region.hikey ||
                midiVelocity < region.lovel || midiVelocity > region.hivel
            ) continue

            var voice: Voice? = null
            if (region.group != 0) {
                for (v in voices) {
                    if (v.playingPreset == presetIndex && v.region!!.group == region.group) {
                        voiceEndQuick(v)
                    } else if (v.playingPreset == -1 && voice == null) {
                        voice = v
                    }
                }
            } else {
                for (v in voices) {
                    if (v.playingPreset == -1) {
                        voice = v
                        break
                    }
                }
            }

            if (voice == null) {
                if (maxVoiceNum != 0) {
                    // steal the voice furthest into its release
                    var best = -999999999
                    for (v in voices) {
                        if (v.ampenv.segment == SEGMENT_RELEASE) {
                            val done =
                                envelopeReleaseSamples(v.ampenv) - v.ampenv.samplesUntilNextSegment
                            if (done > best) {
                                best = done
                                voice = v
                            }
                        }
                    }
                    voice ?: continue
                    voice.playingPreset = -1
                } else {
                    repeat(4) { voices.add(Voice()) }
                    voice = voices[voices.size - 4]
                }
            }

            voice.region = region
            voice.playingPreset = presetIndex
            voice.playingKey = key
            voice.playIndex = thisPlayIndex
            voice.heldSustain = false
            voice.noteGainDB = globalGainDB - region.attenuation - gainToDecibels(1f / vel)

            if (channels != null) {
                setupVoiceFromChannel(voice)
            } else {
                calcPitchRatio(voice, 0.0)
                voice.panFactorLeft = sqrtF(0.5f - region.pan)
                voice.panFactorRight = sqrtF(0.5f + region.pan)
            }

            voice.sourceSamplePosition = region.offset.toDouble()

            val doLoop = region.loopMode != LOOPMODE_NONE && region.loopStart < region.loopEnd
            voice.loopStart = if (doLoop) region.loopStart else 0L
            voice.loopEnd = if (doLoop) region.loopEnd else 0L

            envelopeSetup(voice.ampenv, region.ampenv, key, midiVelocity, true)
            envelopeSetup(voice.modenv, region.modenv, key, midiVelocity, false)

            val lowpassFc =
                if (region.initialFilterFc <= 13500) centsToHertz(region.initialFilterFc.toFloat()) /
                    outSampleRate else 1f
            val lowpassFilterQDb = region.initialFilterQ / 10f
            voice.lowpass.QInv = 1.0 / 10.0.pow(lowpassFilterQDb / 20.0)
            voice.lowpass.z1 = 0.0
            voice.lowpass.z2 = 0.0
            voice.lowpass.active = lowpassFc < 0.499f
            if (voice.lowpass.active) lowpassSetup(voice.lowpass, lowpassFc)

            lfoSetup(voice.modlfo, region.delayModLFO, region.freqModLFO)
            lfoSetup(voice.viblfo, region.delayVibLFO, region.freqVibLFO)
        }
        return true
    }

    fun noteOff(presetIndex: Int, key: Int) {
        var first: Voice? = null
        var last: Voice? = null
        for (v in voices) {
            if (v.playingPreset != presetIndex || v.playingKey != key ||
                v.ampenv.segment >= SEGMENT_RELEASE
            ) continue
            if (first == null || v.playIndex < first.playIndex) {
                first = v; last = v
            } else if (v.playIndex == first.playIndex) {
                last = v
            }
        }
        if (first == null || last == null) return
        endVoiceRange(presetIndex, key, first, last)
    }

    fun noteOffAll() {
        for (v in voices) {
            if (v.playingPreset != -1 && v.ampenv.segment < SEGMENT_RELEASE) voiceEnd(v)
        }
    }

    fun channelSetPresetIndex(channel: Int, presetIndex: Int): Boolean {
        val c = channelInit(channel) ?: return false
        c.presetIndex = presetIndex
        return true
    }

    fun channelSetPresetNumber(channel: Int, presetNumber: Int, midiDrums: Boolean = false): Boolean {
        val c = channelInit(channel) ?: return false
        var presetIndex = -1
        if (midiDrums) {
            presetIndex = presetIndexOf(128 or (c.bank and 0x7FFF), presetNumber)
            if (presetIndex == -1) presetIndex = presetIndexOf(128, presetNumber)
            if (presetIndex == -1) presetIndex = presetIndexOf(128, 0)
            if (presetIndex == -1) presetIndex = presetIndexOf(c.bank and 0x7FFF, presetNumber)
        } else {
            presetIndex = presetIndexOf(c.bank and 0x7FFF, presetNumber)
        }
        if (presetIndex == -1) presetIndex = presetIndexOf(0, presetNumber)
        if (presetIndex != -1) {
            c.presetIndex = presetIndex
            return true
        }
        return false
    }

    fun channelSetBankPreset(channel: Int, bank: Int, presetNumber: Int): Boolean {
        val c = channelInit(channel) ?: return false
        val presetIndex = presetIndexOf(bank, presetNumber)
        if (presetIndex == -1) return false
        c.presetIndex = presetIndex
        c.bank = bank
        return true
    }

    fun channelSetPan(channel: Int, pan: Float): Boolean {
        val c = channelInit(channel) ?: return false
        for (v in voices) {
            if (v.playingPreset == -1 || v.playingChannel != channel) continue
            val newPan = v.region!!.pan + pan - 0.5f
            if (newPan <= -0.5f) {
                v.panFactorLeft = 1f; v.panFactorRight = 0f
            } else if (newPan >= 0.5f) {
                v.panFactorLeft = 0f; v.panFactorRight = 1f
            } else {
                v.panFactorLeft = sqrtF(0.5f - newPan)
                v.panFactorRight = sqrtF(0.5f + newPan)
            }
        }
        c.panOffset = pan - 0.5f
        return true
    }

    fun channelSetPitchWheel(channel: Int, pitchWheel: Int): Boolean {
        val c = channelInit(channel) ?: return false
        if (c.pitchWheel == pitchWheel) return true
        c.pitchWheel = pitchWheel
        applyPitch(channel, c)
        return true
    }

    fun channelSoundsOffAll(channel: Int) {
        for (v in voices) {
            if (v.playingPreset != -1 && v.playingChannel == channel &&
                (v.ampenv.segment < SEGMENT_RELEASE || v.ampenv.parameters.release != 0f)
            ) {
                voiceEndQuick(v)
            }
        }
    }

    fun channelNoteOn(channel: Int, key: Int, vel: Float): Boolean {
        val chans = channels ?: return true
        if (channel >= chans.size) return true
        activeChannel = channel
        if (vel == 0f) {
            channelNoteOff(channel, key)
            return true
        }
        return noteOn(chans[channel].presetIndex, key, vel)
    }

    fun channelNoteOff(channel: Int, key: Int) {
        var first: Voice? = null
        var last: Voice? = null
        for (v in voices) {
            if (v.playingPreset == -1 || v.playingChannel != channel || v.playingKey != key ||
                v.ampenv.segment >= SEGMENT_RELEASE || v.heldSustain
            ) continue
            if (first == null || v.playIndex < first.playIndex) {
                first = v; last = v
            } else if (v.playIndex == first.playIndex) {
                last = v
            }
        }
        if (first == null || last == null) return
        val sustain = channels?.getOrNull(channel)?.sustain ?: false
        val from = voices.indexOf(first)
        val to = voices.indexOf(last)
        for (idx in from..to) {
            val v = voices[idx]
            if (v !== first && v !== last &&
                (v.playIndex != first.playIndex || v.playingPreset == -1 ||
                    v.playingChannel != channel || v.playingKey != key ||
                    v.ampenv.segment >= SEGMENT_RELEASE)
            ) continue
            if (sustain) v.heldSustain = true else voiceEnd(v)
        }
    }

    fun channelNoteOffAll(channel: Int) {
        for (v in voices) {
            if (v.playingPreset != -1 && v.playingChannel == channel &&
                v.ampenv.segment < SEGMENT_RELEASE
            ) {
                voiceEnd(v)
            }
        }
    }

    @Suppress("CycloneComplexMethod")
    fun channelMidiControl(channel: Int, controller: Int, controlValue: Int): Boolean {
        val c = channelInit(channel) ?: return false
        var setVolume = false
        var setPan = false
        var setData = false
        when (controller) {
            7 -> { c.midiVolume = (c.midiVolume and 0x7F) or (controlValue shl 7); setVolume = true }
            39 -> { c.midiVolume = (c.midiVolume and 0x3F80) or controlValue; setVolume = true }
            11 -> { c.midiExpression = (c.midiExpression and 0x7F) or (controlValue shl 7); setVolume = true }
            43 -> { c.midiExpression = (c.midiExpression and 0x3F80) or controlValue; setVolume = true }
            10 -> { c.midiPan = (c.midiPan and 0x7F) or (controlValue shl 7); setPan = true }
            42 -> { c.midiPan = (c.midiPan and 0x3F80) or controlValue; setPan = true }
            6 -> { c.midiData = (c.midiData and 0x7F) or (controlValue shl 7); setData = true }
            38 -> { c.midiData = (c.midiData and 0x3F80) or controlValue; setData = true }
            0 -> { c.bank = 0x8000 or controlValue; return true }
            32 -> {
                c.bank = (if (c.bank and 0x8000 != 0) (c.bank and 0x7F) shl 7 else 0) or controlValue
                return true
            }
            101 -> {
                c.midiRPN =
                    ((if (c.midiRPN == 0xFFFF) 0 else c.midiRPN) and 0x7F) or (controlValue shl 7)
                return true
            }
            100 -> {
                c.midiRPN =
                    ((if (c.midiRPN == 0xFFFF) 0 else c.midiRPN) and 0x3F80) or controlValue
                return true
            }
            98, 99 -> { c.midiRPN = 0xFFFF; return true }
            64 -> return channelSetSustain(channel, controlValue >= 64)
            120 -> { channelSoundsOffAll(channel); return true }
            123 -> { channelNoteOffAll(channel); return true }
            121 -> {
                c.midiVolume = 16383
                c.midiExpression = 16383
                c.midiPan = 8192
                c.bank = 0
                c.midiRPN = 0xFFFF
                c.midiData = 0
                channelSetVolume(channel, 1f)
                channelSetPan(channel, 0.5f)
                channelSetPitchRange(channel, 2f)
                channelSetTuning(channel, 0f)
                return true
            }
        }
        when {
            setVolume -> channelSetVolume(
                channel,
                ((c.midiVolume / 16383f) * (c.midiExpression / 16383f)).pow(3f),
            )
            setPan -> channelSetPan(channel, c.midiPan / 16383f)
            setData -> when {
                c.midiRPN == 0 -> channelSetPitchRange(
                    channel,
                    (c.midiData shr 7) + 0.01f * (c.midiData and 0x7F),
                )
                c.midiRPN == 1 -> channelSetTuning(
                    channel,
                    c.tuning.toInt() + (c.midiData.toFloat() - 8192f) / 8192f,
                )
                c.midiRPN == 2 && controller == 6 -> channelSetTuning(
                    channel,
                    (controlValue.toFloat() - 64f) + (c.tuning - c.tuning.toInt()),
                )
            }
        }
        return true
    }

    /** Renders [frames] stereo frames into [out] (interleaved, 2*frames floats). */
    fun renderFloat(out: FloatArray, frames: Int) {
        var i = 0
        val n = frames * 2
        while (i < n) out[i++] = 0f
        for (v in voices) {
            if (v.playingPreset != -1) voiceRender(v, out, frames)
        }
    }

    // -------------------------------------------------------------- internals

    class EnvParams {
        var delay = 0f; var attack = 0f; var hold = 0f; var decay = 0f
        var sustain = 0f; var release = 0f; var keynumToHold = 0f; var keynumToDecay = 0f
        fun copyFrom(o: EnvParams) {
            delay = o.delay; attack = o.attack; hold = o.hold; decay = o.decay
            sustain = o.sustain; release = o.release
            keynumToHold = o.keynumToHold; keynumToDecay = o.keynumToDecay
        }
    }

    class Region {
        var loopMode = 0
        var sampleRate = 0
        var lokey = 0
        var hikey = 127
        var lovel = 0
        var hivel = 127
        var group = 0
        var offset = 0L
        var end = 0L
        var loopStart = 0L
        var loopEnd = 0L
        var transpose = 0
        var tune = 0
        var pitchKeycenter = 60
        var pitchKeytrack = 0
        var attenuation = 0f
        var pan = 0f
        val ampenv = EnvParams()
        val modenv = EnvParams()
        var initialFilterQ = 0
        var initialFilterFc = 0
        var modEnvToPitch = 0
        var modEnvToFilterFc = 0
        var modLfoToFilterFc = 0
        var modLfoToVolume = 0
        var delayModLFO = 0f
        var freqModLFO = 0
        var modLfoToPitch = 0
        var delayVibLFO = 0f
        var freqVibLFO = 0
        var vibLfoToPitch = 0

        fun clear(relative: Boolean) {
            loopMode = 0; sampleRate = 0
            lokey = 0; hikey = 127; lovel = 0; hivel = 127
            group = 0; offset = 0; end = 0; loopStart = 0; loopEnd = 0
            transpose = 0; tune = 0; pitchKeycenter = 60; pitchKeytrack = 0
            attenuation = 0f; pan = 0f
            resetEnv(ampenv); resetEnv(modenv)
            initialFilterQ = 0; initialFilterFc = 0
            modEnvToPitch = 0; modEnvToFilterFc = 0; modLfoToFilterFc = 0; modLfoToVolume = 0
            delayModLFO = 0f; freqModLFO = 0; modLfoToPitch = 0
            delayVibLFO = 0f; freqVibLFO = 0; vibLfoToPitch = 0
            if (relative) return
            pitchKeytrack = 100
            pitchKeycenter = -1
            envTimecentsDefaults(ampenv)
            envTimecentsDefaults(modenv)
            initialFilterFc = 13500
            delayModLFO = -12000f
            delayVibLFO = -12000f
        }

        fun copyFrom(o: Region) {
            loopMode = o.loopMode; sampleRate = o.sampleRate
            lokey = o.lokey; hikey = o.hikey; lovel = o.lovel; hivel = o.hivel
            group = o.group
            offset = o.offset; end = o.end; loopStart = o.loopStart; loopEnd = o.loopEnd
            transpose = o.transpose; tune = o.tune
            pitchKeycenter = o.pitchKeycenter; pitchKeytrack = o.pitchKeytrack
            attenuation = o.attenuation; pan = o.pan
            ampenv.copyFrom(o.ampenv); modenv.copyFrom(o.modenv)
            initialFilterQ = o.initialFilterQ; initialFilterFc = o.initialFilterFc
            modEnvToPitch = o.modEnvToPitch; modEnvToFilterFc = o.modEnvToFilterFc
            modLfoToFilterFc = o.modLfoToFilterFc; modLfoToVolume = o.modLfoToVolume
            delayModLFO = o.delayModLFO; freqModLFO = o.freqModLFO; modLfoToPitch = o.modLfoToPitch
            delayVibLFO = o.delayVibLFO; freqVibLFO = o.freqVibLFO; vibLfoToPitch = o.vibLfoToPitch
        }

        private fun resetEnv(e: EnvParams) {
            e.delay = 0f; e.attack = 0f; e.hold = 0f; e.decay = 0f
            e.sustain = 0f; e.release = 0f; e.keynumToHold = 0f; e.keynumToDecay = 0f
        }

        private fun envTimecentsDefaults(e: EnvParams) {
            e.delay = -12000f; e.attack = -12000f; e.hold = -12000f
            e.decay = -12000f; e.release = -12000f
        }

        /**
         * tsf_region_operator "apply generator" mode. `value` = signed short
         * amount (range generators pass the raw 2 bytes), `word` = unsigned.
         */
        @Suppress("CycloneComplexMethod", "LongMethod")
        fun applyGen(genOper: Int, value: Int, word: Int) {
            when (genOper) {
                0 -> offset += value.toLong() and 0xFFFFFFFFL
                1 -> end += value.toLong() and 0xFFFFFFFFL
                2 -> loopStart += value.toLong() and 0xFFFFFFFFL
                3 -> loopEnd += value.toLong() and 0xFFFFFFFFL
                4 -> offset += (value.toLong() shl 15) and 0xFFFFFFFFL
                5 -> modLfoToPitch = value
                6 -> vibLfoToPitch = value
                7 -> modEnvToPitch = value
                8 -> initialFilterFc = value
                9 -> initialFilterQ = value
                10 -> modLfoToFilterFc = value
                11 -> modEnvToFilterFc = value
                12 -> end += (value.toLong() shl 15) and 0xFFFFFFFFL
                13 -> modLfoToVolume = value
                17 -> pan = value.toFloat()
                21 -> delayModLFO = value.toFloat()
                22 -> freqModLFO = value
                23 -> delayVibLFO = value.toFloat()
                24 -> freqVibLFO = value
                25 -> modenv.delay = value.toFloat()
                26 -> modenv.attack = value.toFloat()
                27 -> modenv.hold = value.toFloat()
                28 -> modenv.decay = value.toFloat()
                29 -> modenv.sustain = value.toFloat()
                30 -> modenv.release = value.toFloat()
                31 -> modenv.keynumToHold = value.toFloat()
                32 -> modenv.keynumToDecay = value.toFloat()
                33 -> ampenv.delay = value.toFloat()
                34 -> ampenv.attack = value.toFloat()
                35 -> ampenv.hold = value.toFloat()
                36 -> ampenv.decay = value.toFloat()
                37 -> ampenv.sustain = value.toFloat()
                38 -> ampenv.release = value.toFloat()
                39 -> ampenv.keynumToHold = value.toFloat()
                40 -> ampenv.keynumToDecay = value.toFloat()
                43 -> { lokey = value and 0xFF; hikey = (value shr 8) and 0xFF }
                44 -> { lovel = value and 0xFF; hivel = (value shr 8) and 0xFF }
                45 -> loopStart += (value.toLong() shl 15) and 0xFFFFFFFFL
                48 -> attenuation = value.toFloat()
                50 -> loopEnd += (value.toLong() shl 15) and 0xFFFFFFFFL
                51 -> transpose = value
                52 -> tune = value
                54 -> loopMode = when (word and 3) {
                    3 -> LOOPMODE_SUSTAIN
                    1 -> LOOPMODE_CONTINUOUS
                    else -> LOOPMODE_NONE
                }
                56 -> pitchKeytrack = value
                57 -> group = word
                58 -> pitchKeycenter = value
            }
        }

        /**
         * tsf_region_operator "merge" mode: sums fields with the same
         * clamps/vfactors tsf applies — and, like the C, SKIPS coarse
         * offsets, ranges, loop-mode, group and key-center (they are not
         * summed there).
         */
        @Suppress("LongMethod", "CycloneComplexMethod")
        fun mergeFrom(src: Region) {
            offset += src.offset
            end += src.end
            loopStart += src.loopStart
            loopEnd += src.loopEnd

            modLfoToPitch = clampI(modLfoToPitch + src.modLfoToPitch, -12000, 12000)
            vibLfoToPitch = clampI(vibLfoToPitch + src.vibLfoToPitch, -12000, 12000)
            modEnvToPitch = clampI(modEnvToPitch + src.modEnvToPitch, -12000, 12000)
            initialFilterFc = clampI(initialFilterFc + src.initialFilterFc, 1500, 13500)
            initialFilterQ = clampI(initialFilterQ + src.initialFilterQ, 0, 960)
            modLfoToFilterFc = clampI(modLfoToFilterFc + src.modLfoToFilterFc, -12000, 12000)
            modEnvToFilterFc = clampI(modEnvToFilterFc + src.modEnvToFilterFc, -12000, 12000)
            modLfoToVolume = clampI(modLfoToVolume + src.modLfoToVolume, -960, 960)
            freqModLFO = clampI(freqModLFO + src.freqModLFO, -16000, 4500)
            freqVibLFO = clampI(freqVibLFO + src.freqVibLFO, -16000, 4500)
            transpose += src.transpose
            tune += src.tune
            pitchKeytrack += src.pitchKeytrack

            delayModLFO = clampF(delayModLFO + src.delayModLFO, -12000f, 5000f)
            delayVibLFO = clampF(delayVibLFO + src.delayVibLFO, -12000f, 5000f)
            modenv.delay = clampF(modenv.delay + src.modenv.delay, -12000f, 5000f)
            modenv.attack = clampF(modenv.attack + src.modenv.attack, -12000f, 8000f)
            modenv.hold = clampF(modenv.hold + src.modenv.hold, -12000f, 5000f)
            modenv.decay = clampF(modenv.decay + src.modenv.decay, -12000f, 8000f)
            modenv.sustain = clampF(modenv.sustain + src.modenv.sustain, 0f, 1000f)
            modenv.release = clampF(modenv.release + src.modenv.release, -12000f, 8000f)
            modenv.keynumToHold = clampF(modenv.keynumToHold + src.modenv.keynumToHold, -1200f, 1200f)
            modenv.keynumToDecay = clampF(modenv.keynumToDecay + src.modenv.keynumToDecay, -1200f, 1200f)
            ampenv.delay = clampF(ampenv.delay + src.ampenv.delay, -12000f, 5000f)
            ampenv.attack = clampF(ampenv.attack + src.ampenv.attack, -12000f, 8000f)
            ampenv.hold = clampF(ampenv.hold + src.ampenv.hold, -12000f, 5000f)
            ampenv.decay = clampF(ampenv.decay + src.ampenv.decay, -12000f, 8000f)
            ampenv.sustain = clampF(ampenv.sustain + src.ampenv.sustain, 0f, 1440f)
            ampenv.release = clampF(ampenv.release + src.ampenv.release, -12000f, 8000f)
            ampenv.keynumToHold = clampF(ampenv.keynumToHold + src.ampenv.keynumToHold, -1200f, 1200f)
            ampenv.keynumToDecay = clampF(ampenv.keynumToDecay + src.ampenv.keynumToDecay, -1200f, 1200f)
            pan = clampF((pan + src.pan) * 0.001f, -0.5f, 0.5f)
            attenuation = clampF((attenuation + src.attenuation) * 0.01f, 0f, 14.4f)
        }
    }

    class Preset internal constructor(
        val name: String,
        val bank: Int,
        val preset: Int,
        val regions: Array<Region>,
    )

    private class VoiceEnvelope {
        var segment = 0
        var segmentIsExponential = false
        var isAmpEnv = false
        var midiVelocity = 0
        var level = 0f
        var slope = 0f
        var samplesUntilNextSegment = 0
        val parameters = EnvParams()
    }

    private class Lowpass {
        var QInv = 0.0; var a0 = 0.0; var a1 = 0.0; var b1 = 0.0; var b2 = 0.0
        var z1 = 0.0; var z2 = 0.0
        var active = false
        fun copyFrom(o: Lowpass) {
            QInv = o.QInv; a0 = o.a0; a1 = o.a1; b1 = o.b1; b2 = o.b2
            z1 = o.z1; z2 = o.z2; active = o.active
        }
    }

    private class Lfo {
        var samplesUntil = 0
        var level = 0f
        var delta = 0f
    }

    private inner class Voice {
        var playingPreset = -1
        var playingKey = 0
        var playingChannel = 0
        var heldSustain = false
        var region: Region? = null
        var pitchInputTimecents = 0.0
        var pitchOutputFactor = 0.0
        var sourceSamplePosition = 0.0
        var noteGainDB = 0f
        var panFactorLeft = 0f
        var panFactorRight = 0f
        var playIndex = 0
        var loopStart = 0L
        var loopEnd = 0L
        val ampenv = VoiceEnvelope()
        val modenv = VoiceEnvelope()
        val lowpass = Lowpass()
        val modlfo = Lfo()
        val viblfo = Lfo()
    }

    private class Channel {
        var presetIndex = 0
        var bank = 0
        var pitchWheel = 8192
        var midiPan = 8192
        var midiVolume = 16383
        var midiExpression = 16383
        var midiRPN = 0xFFFF
        var midiData = 0
        var sustain = false
        var panOffset = 0f
        var gainDB = 0f
        var pitchRange = 2f
        var tuning = 0f
    }

    private fun channelInit(channel: Int): Channel? {
        if (channel !in 0..15) return null
        channels?.getOrNull(channel)?.let { return it }
        val newChannels = Array(16) { Channel() }
        channels?.copyInto(newChannels)
        channels = newChannels
        return newChannels[channel]
    }

    private fun channelSetVolume(channel: Int, volume: Float): Boolean {
        val c = channelInit(channel) ?: return false
        val gainDb = gainToDecibels(volume)
        if (gainDb == c.gainDB) return true
        val gainDbChange = gainDb - c.gainDB
        for (v in voices) {
            if (v.playingPreset != -1 && v.playingChannel == channel) v.noteGainDB += gainDbChange
        }
        c.gainDB = gainDb
        return true
    }

    private fun channelSetPitchRange(channel: Int, pitchRange: Float): Boolean {
        val c = channelInit(channel) ?: return false
        if (c.pitchRange == pitchRange) return true
        c.pitchRange = pitchRange
        if (c.pitchWheel != 8192) applyPitch(channel, c)
        return true
    }

    private fun channelSetTuning(channel: Int, tuning: Float): Boolean {
        val c = channelInit(channel) ?: return false
        if (c.tuning == tuning) return true
        c.tuning = tuning
        applyPitch(channel, c)
        return true
    }

    private fun channelSetSustain(channel: Int, flagSustain: Boolean): Boolean {
        val c = channelInit(channel) ?: return false
        if (c.sustain == flagSustain) return true
        c.sustain = flagSustain
        if (flagSustain) return true
        for (v in voices) {
            if (v.playingPreset != -1 && v.playingChannel == channel &&
                v.ampenv.segment < SEGMENT_RELEASE && v.heldSustain
            ) {
                voiceEnd(v)
            }
        }
        return true
    }

    private fun setupVoiceFromChannel(v: Voice) {
        val c = channels?.getOrNull(activeChannel) ?: return
        val region = v.region ?: return
        val newPan = region.pan + c.panOffset
        v.playingChannel = activeChannel
        v.noteGainDB += c.gainDB
        calcPitchRatio(
            v,
            if (c.pitchWheel == 8192) c.tuning.toDouble()
            else ((c.pitchWheel / 16383f * c.pitchRange * 2f) - c.pitchRange + c.tuning).toDouble(),
        )
        when {
            newPan <= -0.5f -> { v.panFactorLeft = 1f; v.panFactorRight = 0f }
            newPan >= 0.5f -> { v.panFactorLeft = 0f; v.panFactorRight = 1f }
            else -> {
                v.panFactorLeft = sqrtF(0.5f - newPan)
                v.panFactorRight = sqrtF(0.5f + newPan)
            }
        }
    }

    private fun applyPitch(channel: Int, c: Channel) {
        val pitchShift =
            if (c.pitchWheel == 8192) c.tuning.toDouble()
            else ((c.pitchWheel / 16383f * c.pitchRange * 2f) - c.pitchRange + c.tuning).toDouble()
        for (v in voices) {
            if (v.playingPreset != -1 && v.playingChannel == channel) {
                calcPitchRatio(v, pitchShift)
            }
        }
    }

    private fun endVoiceRange(presetIndex: Int, key: Int, first: Voice, last: Voice) {
        val from = voices.indexOf(first)
        val to = voices.indexOf(last)
        for (idx in from..to) {
            val v = voices[idx]
            if (v !== first && v !== last &&
                (v.playIndex != first.playIndex || v.playingPreset != presetIndex ||
                    v.playingKey != key || v.ampenv.segment >= SEGMENT_RELEASE)
            ) continue
            voiceEnd(v)
        }
    }

    private fun envelopeReleaseSamples(e: VoiceEnvelope) =
        ((if (e.parameters.release <= 0f) FAST_RELEASE_TIME else e.parameters.release) * outSampleRate).toInt()

    private fun envelopeNextSegment(e: VoiceEnvelope, activeSegment: Int) {
        // C switch fall-through: handled by re-entering with the next segment.
        when (activeSegment) {
            SEGMENT_NONE -> {
                e.samplesUntilNextSegment = (e.parameters.delay * outSampleRate).toInt()
                if (e.samplesUntilNextSegment > 0) {
                    e.segment = SEGMENT_DELAY
                    e.segmentIsExponential = false
                    e.level = 0f; e.slope = 0f
                    return
                }
                envelopeNextSegment(e, SEGMENT_DELAY)
            }
            SEGMENT_DELAY -> {
                e.samplesUntilNextSegment = (e.parameters.attack * outSampleRate).toInt()
                if (e.samplesUntilNextSegment > 0) {
                    if (!e.isAmpEnv) {
                        e.samplesUntilNextSegment = (e.parameters.attack *
                            ((145 - e.midiVelocity) / 144f) * outSampleRate).toInt()
                    }
                    e.segment = SEGMENT_ATTACK
                    e.segmentIsExponential = false
                    e.level = 0f
                    e.slope = 1f / e.samplesUntilNextSegment
                    return
                }
                envelopeNextSegment(e, SEGMENT_ATTACK)
            }
            SEGMENT_ATTACK -> {
                e.samplesUntilNextSegment = (e.parameters.hold * outSampleRate).toInt()
                if (e.samplesUntilNextSegment > 0) {
                    e.segment = SEGMENT_HOLD
                    e.segmentIsExponential = false
                    e.level = 1f; e.slope = 0f
                    return
                }
                envelopeNextSegment(e, SEGMENT_HOLD)
            }
            SEGMENT_HOLD -> {
                e.samplesUntilNextSegment = (e.parameters.decay * outSampleRate).toInt()
                if (e.samplesUntilNextSegment > 0) {
                    e.segment = SEGMENT_DECAY
                    e.level = 1f
                    if (e.isAmpEnv) {
                        val mysterySlope = -9.226f / e.samplesUntilNextSegment
                        e.slope = exp(mysterySlope)
                        e.segmentIsExponential = true
                        if (e.parameters.sustain > 0f) {
                            e.samplesUntilNextSegment =
                                (ln(e.parameters.sustain) / mysterySlope).toInt()
                        }
                    } else {
                        e.slope = -1f / e.samplesUntilNextSegment
                        e.samplesUntilNextSegment =
                            (e.parameters.decay * (1f - e.parameters.sustain) * outSampleRate).toInt()
                        e.segmentIsExponential = false
                    }
                    return
                }
                envelopeNextSegment(e, SEGMENT_DECAY)
            }
            SEGMENT_DECAY -> {
                e.segment = SEGMENT_SUSTAIN
                e.level = e.parameters.sustain
                e.slope = 0f
                e.samplesUntilNextSegment = Int.MAX_VALUE
                e.segmentIsExponential = false
            }
            SEGMENT_SUSTAIN -> {
                e.segment = SEGMENT_RELEASE
                e.samplesUntilNextSegment = envelopeReleaseSamples(e)
                if (e.isAmpEnv) {
                    val mysterySlope = -9.226f / e.samplesUntilNextSegment
                    e.slope = exp(mysterySlope)
                    e.segmentIsExponential = true
                } else {
                    e.slope = -e.level / e.samplesUntilNextSegment
                    e.segmentIsExponential = false
                }
            }
            else -> {
                e.segment = SEGMENT_DONE
                e.segmentIsExponential = false
                e.level = 0f; e.slope = 0f
                e.samplesUntilNextSegment = 0x7FFFFFF
            }
        }
    }

    private fun envelopeSetup(
        e: VoiceEnvelope,
        np: EnvParams,
        midiNoteNumber: Int,
        midiVelocity: Int,
        isAmpEnv: Boolean,
    ) {
        e.parameters.copyFrom(np)
        if (e.parameters.keynumToHold != 0f) {
            e.parameters.hold += e.parameters.keynumToHold * (60f - midiNoteNumber)
            e.parameters.hold =
                if (e.parameters.hold < -10000f) 0f else timecentsToSecsF(e.parameters.hold)
        }
        if (e.parameters.keynumToDecay != 0f) {
            e.parameters.decay += e.parameters.keynumToDecay * (60f - midiNoteNumber)
            e.parameters.decay =
                if (e.parameters.decay < -10000f) 0f else timecentsToSecsF(e.parameters.decay)
        }
        e.midiVelocity = midiVelocity
        e.isAmpEnv = isAmpEnv
        envelopeNextSegment(e, SEGMENT_NONE)
    }

    private fun envelopeProcess(e: VoiceEnvelope, numSamples: Int) {
        if (e.slope != 0f) {
            if (e.segmentIsExponential) e.level *= e.slope.pow(numSamples.toFloat())
            else e.level += e.slope * numSamples
        }
        e.samplesUntilNextSegment -= numSamples
        if (e.samplesUntilNextSegment <= 0) envelopeNextSegment(e, e.segment)
    }

    private fun lowpassSetup(e: Lowpass, fc: Float) {
        val k = tan(PI * fc.toDouble())
        val kk = k * k
        val norm = 1.0 / (1.0 + k * e.QInv + kk)
        e.a0 = kk * norm
        e.a1 = 2 * e.a0
        e.b1 = 2 * (kk - 1) * norm
        e.b2 = (1 - k * e.QInv + kk) * norm
    }

    private fun lowpassProcess(e: Lowpass, input: Float): Float {
        val out = input * e.a0 + e.z1
        e.z1 = input * e.a1 + e.z2 - e.b1 * out
        e.z2 = input * e.a0 - e.b2 * out
        return out.toFloat()
    }

    private fun lfoSetup(e: Lfo, delay: Float, freqCents: Int) {
        e.samplesUntil = (delay * outSampleRate).toInt()
        e.delta = 4f * centsToHertz(freqCents.toFloat()) / outSampleRate
        e.level = 0f
    }

    private fun lfoProcess(e: Lfo, blockSamples: Int) {
        if (e.samplesUntil > blockSamples) {
            e.samplesUntil -= blockSamples
            return
        }
        e.level += e.delta * blockSamples
        if (e.level > 1f) {
            e.delta = -e.delta
            e.level = 2f - e.level
        } else if (e.level < -1f) {
            e.delta = -e.delta
            e.level = -2f - e.level
        }
    }

    private fun voiceEnd(v: Voice) {
        val repeats = if (maxVoiceNum != 0) 2 else 1
        repeat(repeats) {
            envelopeNextSegment(v.ampenv, SEGMENT_SUSTAIN)
            envelopeNextSegment(v.modenv, SEGMENT_SUSTAIN)
            if (v.region!!.loopMode == LOOPMODE_SUSTAIN) v.loopEnd = v.loopStart
        }
    }

    private fun voiceEndQuick(v: Voice) {
        val repeats = if (maxVoiceNum != 0) 2 else 1
        repeat(repeats) {
            v.ampenv.parameters.release = 0f
            envelopeNextSegment(v.ampenv, SEGMENT_SUSTAIN)
            v.modenv.parameters.release = 0f
            envelopeNextSegment(v.modenv, SEGMENT_SUSTAIN)
        }
    }

    private fun calcPitchRatio(v: Voice, pitchShift: Double) {
        val region = v.region ?: return
        val note = v.playingKey + region.transpose + region.tune / 100.0
        val adjustedPitch =
            region.pitchKeycenter + (note - region.pitchKeycenter) * (region.pitchKeytrack / 100.0)
        val shifted = if (pitchShift != 0.0) adjustedPitch + pitchShift else adjustedPitch
        v.pitchInputTimecents = shifted * 100.0
        v.pitchOutputFactor =
            region.sampleRate / (timecentsToSecsD(region.pitchKeycenter * 100.0) * outSampleRate)
    }

    private fun voiceRender(v: Voice, out: FloatArray, numSamplesIn: Int) {
        val region = v.region ?: return
        val input = fontSamples
        var numSamples = numSamplesIn
        var outIdx = 0

        val updateModEnv = region.modEnvToPitch != 0 || region.modEnvToFilterFc != 0
        val updateModLfo = v.modlfo.delta != 0f &&
            (region.modLfoToPitch != 0 || region.modLfoToFilterFc != 0 || region.modLfoToVolume != 0)
        val updateVibLfo = v.viblfo.delta != 0f && region.vibLfoToPitch != 0
        val isLooping = v.loopStart < v.loopEnd
        val tmpLoopStart = v.loopStart
        val tmpLoopEnd = v.loopEnd
        val tmpSampleEndDbl = region.end.toDouble()
        val tmpLoopEndDbl = tmpLoopEnd.toDouble() + 1.0
        var pos = v.sourceSamplePosition
        val tmpLowpass = Lowpass().also { it.copyFrom(v.lowpass) }

        val dynamicLowpass = region.modLfoToFilterFc != 0 || region.modEnvToFilterFc != 0
        val sr = outSampleRate
        val tmpInitialFilterFc = if (dynamicLowpass) region.initialFilterFc.toFloat() else 0f
        val tmpModLfoToFilterFc = if (dynamicLowpass) region.modLfoToFilterFc.toFloat() else 0f
        val tmpModEnvToFilterFc = if (dynamicLowpass) region.modEnvToFilterFc.toFloat() else 0f

        val dynamicPitchRatio =
            region.modLfoToPitch != 0 || region.modEnvToPitch != 0 || region.vibLfoToPitch != 0
        var pitchRatio = 0.0
        val tmpModLfoToPitch = if (dynamicPitchRatio) region.modLfoToPitch.toFloat() else 0f
        val tmpVibLfoToPitch = if (dynamicPitchRatio) region.vibLfoToPitch.toFloat() else 0f
        val tmpModEnvToPitch = if (dynamicPitchRatio) region.modEnvToPitch.toFloat() else 0f
        if (!dynamicPitchRatio) {
            pitchRatio = timecentsToSecsD(v.pitchInputTimecents) * v.pitchOutputFactor
        }

        val dynamicGain = region.modLfoToVolume != 0
        var noteGain = 0f
        val tmpModLfoToVolume = if (dynamicGain) region.modLfoToVolume * 0.1f else 0f
        if (!dynamicGain) noteGain = decibelsToGain(v.noteGainDB)

        while (numSamples != 0) {
            val blockSamples =
                if (numSamples > EFFECT_SAMPLE_BLOCK) EFFECT_SAMPLE_BLOCK else numSamples
            numSamples -= blockSamples

            if (dynamicLowpass) {
                val fres = tmpInitialFilterFc + v.modlfo.level * tmpModLfoToFilterFc +
                    v.modenv.level * tmpModEnvToFilterFc
                val lowpassFc = if (fres <= 13500f) centsToHertz(fres) / sr else 1f
                tmpLowpass.active = lowpassFc < 0.499f
                if (tmpLowpass.active) lowpassSetup(tmpLowpass, lowpassFc)
            }

            if (dynamicPitchRatio) {
                pitchRatio = timecentsToSecsD(
                    v.pitchInputTimecents +
                        (v.modlfo.level * tmpModLfoToPitch +
                            v.viblfo.level * tmpVibLfoToPitch +
                            v.modenv.level * tmpModEnvToPitch).toDouble(),
                ) * v.pitchOutputFactor
            }

            if (dynamicGain) {
                noteGain = decibelsToGain(v.noteGainDB + (v.modlfo.level * tmpModLfoToVolume))
            }

            val gainMono = noteGain * v.ampenv.level
            val gainLeft = gainMono * v.panFactorLeft
            val gainRight = gainMono * v.panFactorRight

            envelopeProcess(v.ampenv, blockSamples)
            if (updateModEnv) envelopeProcess(v.modenv, blockSamples)
            if (updateModLfo) lfoProcess(v.modlfo, blockSamples)
            if (updateVibLfo) lfoProcess(v.viblfo, blockSamples)

            var samplesLeft = blockSamples
            while (samplesLeft-- > 0 && pos < tmpSampleEndDbl) {
                val ipos = pos.toInt()
                val nextPos = (
                    if (ipos.toLong() >= tmpLoopEnd && isLooping) tmpLoopStart
                    else ipos.toLong() + 1
                    ).toInt()
                val alpha = (pos - ipos).toFloat()
                var value = input[ipos] * (1f - alpha) + input[nextPos] * alpha
                if (tmpLowpass.active) value = lowpassProcess(tmpLowpass, value)
                out[outIdx] += value * gainLeft
                out[outIdx + 1] += value * gainRight
                outIdx += 2
                pos += pitchRatio
                if (pos >= tmpLoopEndDbl && isLooping) {
                    pos -= (tmpLoopEnd - tmpLoopStart + 1).toDouble()
                }
            }

            if (pos >= tmpSampleEndDbl || v.ampenv.segment == SEGMENT_DONE) {
                v.playingPreset = -1
                return
            }
        }

        v.sourceSamplePosition = pos
        if (tmpLowpass.active || dynamicLowpass) v.lowpass.copyFrom(tmpLowpass)
    }

    companion object {
        private const val PI = Math.PI
        private const val EFFECT_SAMPLE_BLOCK = 64
        private const val FAST_RELEASE_TIME = 0.01f

        private const val LOOPMODE_NONE = 0
        private const val LOOPMODE_CONTINUOUS = 1
        private const val LOOPMODE_SUSTAIN = 2

        private const val SEGMENT_NONE = 0
        private const val SEGMENT_DELAY = 1
        private const val SEGMENT_ATTACK = 2
        private const val SEGMENT_HOLD = 3
        private const val SEGMENT_DECAY = 4
        private const val SEGMENT_SUSTAIN = 5
        private const val SEGMENT_RELEASE = 6
        private const val SEGMENT_DONE = 7

        internal fun timecentsToSecsD(tc: Double) = 2.0.pow(tc / 1200.0)
        internal fun timecentsToSecsF(tc: Float) = 2f.pow(tc / 1200f)
        internal fun centsToHertz(cents: Float) = 8.176f * 2f.pow(cents / 1200f)
        internal fun decibelsToGain(db: Float) = if (db > -100f) 10f.pow(db * 0.05f) else 0f
        internal fun gainToDecibels(gain: Float) =
            if (gain <= 0.00001f) -100f else (20.0 * log10(gain.toDouble())).toFloat()

        private fun sqrtF(v: Float): Float =
            if (v <= 0f) 0f else kotlin.math.sqrt(v.toDouble()).toFloat()

        private fun clampI(v: Int, lo: Int, hi: Int) = v.coerceIn(lo, hi)
        private fun clampF(v: Float, lo: Float, hi: Float) = v.coerceIn(lo, hi)

        /** SF2-envelope seconds conversion (tsf_region_envtosecs). */
        internal fun envToSecs(p: EnvParams, sustainIsGain: Boolean, sampleRateIgnored: Int = 0) {
            p.delay = if (p.delay < -11950f) 0f else timecentsToSecsF(p.delay)
            p.attack = if (p.attack < -11950f) 0f else timecentsToSecsF(p.attack)
            p.release = if (p.release < -11950f) 0f else timecentsToSecsF(p.release)
            if (p.keynumToHold == 0f) p.hold = if (p.hold < -11950f) 0f else timecentsToSecsF(p.hold)
            if (p.keynumToDecay == 0f) {
                p.decay = if (p.decay < -11950f) 0f else timecentsToSecsF(p.decay)
            }
            p.sustain = when {
                p.sustain < 0f -> 0f
                sustainIsGain -> decibelsToGain(-p.sustain / 10f)
                else -> 1f - p.sustain / 1000f
            }
        }

        /** Parses an SF2 image (sfbk). Throws IllegalArgumentException if malformed. */
        fun load(data: ByteArray): TinySoundFont = Sfbk(data).parse()
    }

    /** RIFF/sfbk reader mirroring tsf_load + tsf_load_presets. */
    private class Sfbk(private val b: ByteArray) {
        private var p = 0

        private class Chunk(var id: String = "", var size: Int = 0)

        private fun fourcc(): String {
            val s = String(b, p, 4, Charsets.ISO_8859_1)
            p += 4
            return s
        }

        private fun le16(): Int {
            val v = (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8)
            p += 2
            return v
        }

        private fun le16s(): Int {
            val v = le16()
            return if (v >= 0x8000) v - 0x10000 else v
        }

        private fun le32(): Int {
            val v = (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or
                ((b[p + 2].toInt() and 0xFF) shl 16) or ((b[p + 3].toInt() and 0xFF) shl 24)
            p += 4
            return v
        }

        private fun u8(): Int {
            val v = b[p].toInt() and 0xFF
            p += 1
            return v
        }

        private fun s8(): Int {
            val v = b[p].toInt()
            p += 1
            return if (v >= 0x80) v - 0x100 else v
        }

        private fun str20(): String {
            val s = String(b, p, 20, Charsets.ISO_8859_1)
            p += 20
            return s.substringBefore('\u0000')
        }

        private fun skip(n: Int) {
            p += n
        }

        private fun chunkRead(parent: Chunk?): Chunk? {
            if (parent != null && 8 > parent.size) return null
            if (p + 8 > b.size) return null
            val id = fourcc()
            if (id[0] <= ' ' || id[0] >= 'z') return null
            val size = le32()
            if (parent != null && 8 + size > parent.size) return null
            if (parent != null) parent.size -= 8 + size
            if (id == "RIFF" && parent != null) return null
            val c = Chunk(id, size)
            if (id != "RIFF" && id != "LIST") return c
            if (p + 4 > b.size) return null
            val sub = fourcc()
            if (sub[0] <= ' ' || sub[0] >= 'z') return null
            c.id = sub
            c.size -= 4
            return c
        }

        private class Phdr(val name: String, val preset: Int, val bank: Int, val bagNdx: Int)
        private class Inst(val name: String, val bagNdx: Int)
        private class Shdr(
            val start: Int, val end: Int, val startLoop: Int, val endLoop: Int,
            val sampleRate: Int, val originalPitch: Int, val pitchCorrection: Int,
        )

        fun parse(): TinySoundFont {
            val head = chunkRead(null) ?: throw IllegalArgumentException("not an sf2")
            if (head.id != "sfbk") throw IllegalArgumentException("bad fourcc ${head.id}")

            var phdr: Array<Phdr>? = null
            var pbag: Array<IntArray>? = null
            var pgen: Array<IntArray>? = null
            var inst: Array<Inst>? = null
            var ibag: Array<IntArray>? = null
            var igen: Array<IntArray>? = null
            var shdr: Array<Shdr>? = null
            var samples: FloatArray? = null
            var fontSampleCount = 0

            while (true) {
                val list = chunkRead(head) ?: break
                when (list.id) {
                    "pdta" -> while (true) {
                        val c = chunkRead(list) ?: break
                        val recordSize = when (c.id) {
                            "phdr" -> 38; "pbag" -> 4; "pgen" -> 4; "inst" -> 22
                            "ibag" -> 4; "igen" -> 4; "shdr" -> 46
                            else -> {
                                skip(c.size)
                                continue
                            }
                        }
                        if (c.size % recordSize != 0) {
                            skip(c.size)
                            continue
                        }
                        val n = c.size / recordSize
                        when (c.id) {
                            "phdr" -> phdr = Array(n) {
                                Phdr(str20(), le16(), le16(), le16()).also { skip(12) }
                            }
                            "pbag" -> pbag = Array(n) { intArrayOf(le16(), le16()) }
                            "pgen" -> pgen = Array(n) { intArrayOf(le16(), le16s()) }
                            "inst" -> inst = Array(n) { Inst(str20(), le16()) }
                            "ibag" -> ibag = Array(n) { intArrayOf(le16(), le16()) }
                            "igen" -> igen = Array(n) { intArrayOf(le16(), le16s()) }
                            "shdr" -> shdr = Array(n) {
                                skip(20) // sampleName
                                val start = le32()
                                val end = le32()
                                val sl = le32()
                                val el = le32()
                                val rate = le32()
                                val op = u8()
                                val pc = s8()
                                skip(4) // link + type
                                Shdr(start, end, sl, el, rate, op, pc)
                            }
                            else -> Unit
                        }
                    }
                    "sdta" -> while (true) {
                        val c = chunkRead(list) ?: break
                        if (c.id == "smpl" && samples == null && c.size >= 2) {
                            val count = c.size / 2
                            samples = FloatArray(count) { le16s() / 32767f }
                            fontSampleCount = count
                        } else {
                            skip(c.size)
                        }
                    }
                    else -> skip(list.size)
                }
            }

            val phdrs = phdr ?: throw IllegalArgumentException("sf2 missing pdta")
            val pbags = pbag ?: throw IllegalArgumentException("sf2 missing pbag")
            val pgenList = pgen ?: throw IllegalArgumentException("sf2 missing pgen")
            val insts = inst ?: throw IllegalArgumentException("sf2 missing inst")
            val ibags = ibag ?: throw IllegalArgumentException("sf2 missing ibag")
            val igenList = igen ?: throw IllegalArgumentException("sf2 missing igen")
            val shdrs = shdr ?: throw IllegalArgumentException("sf2 missing shdr")
            val sfSamples = samples ?: throw IllegalArgumentException("sf2 missing smpl")

            // ---- tsf_load_presets ----
            val presetCount = phdrs.size - 1
            val outPresets = arrayOfNulls<Preset>(presetCount)
            for (pi in 0 until presetCount) {
                val pphdr = phdrs[pi]
                var sortedIndex = 0
                for (oi in 0 until presetCount) {
                    val other = phdrs[oi]
                    if (oi == pi || other.bank > pphdr.bank) continue
                    else if (other.bank < pphdr.bank) sortedIndex++
                    else if (other.preset > pphdr.preset) continue
                    else if (other.preset < pphdr.preset) sortedIndex++
                    else if (oi < pi) sortedIndex++
                }
                if (outPresets[sortedIndex] != null) continue

                val bagEnd = phdrs[pi + 1].bagNdx
                val regions = ArrayList<Region>()
                val globalRegion = Region().also { it.clear(true) }

                var bag = pphdr.bagNdx
                while (bag < bagEnd) {
                    val presetRegion = Region().also { it.copyFrom(globalRegion) }
                    var hadGenInstrument = false
                    val genEnd = pbags[bag + 1][0]
                    var g = pbags[bag][0]
                    while (g < genEnd) {
                        val op = pgenList[g][0]
                        val amt = pgenList[g][1]
                        if (op == 41) { // instrument
                            val w = amt and 0xFFFF
                            if (w >= insts.size) {
                                g++
                                continue
                            }
                            val instRegion = Region().also { it.clear(false) }
                            val instBag = insts[w].bagNdx
                            val instBagEnd = insts[w + 1].bagNdx
                            var ib = instBag
                            while (ib < instBagEnd) {
                                val zoneRegion = Region().also { it.copyFrom(instRegion) }
                                var hadSampleID = false
                                val igenEnd = ibags[ib + 1][0]
                                var ig = ibags[ib][0]
                                while (ig < igenEnd) {
                                    val iop = igenList[ig][0]
                                    val iamt = igenList[ig][1]
                                    if (iop == 53) { // sampleID
                                        val shIndex = iamt and 0xFFFF
                                        if (shIndex >= shdrs.size) {
                                            ig++
                                            continue
                                        }
                                        // preset region ranges filter the zone
                                        if (zoneRegion.hikey < presetRegion.lokey ||
                                            zoneRegion.lokey > presetRegion.hikey ||
                                            zoneRegion.hivel < presetRegion.lovel ||
                                            zoneRegion.lovel > presetRegion.hivel
                                        ) {
                                            ig++
                                            continue
                                        }
                                        if (presetRegion.lokey > zoneRegion.lokey) {
                                            zoneRegion.lokey = presetRegion.lokey
                                        }
                                        if (presetRegion.hikey < zoneRegion.hikey) {
                                            zoneRegion.hikey = presetRegion.hikey
                                        }
                                        if (presetRegion.lovel > zoneRegion.lovel) {
                                            zoneRegion.lovel = presetRegion.lovel
                                        }
                                        if (presetRegion.hivel < zoneRegion.hivel) {
                                            zoneRegion.hivel = presetRegion.hivel
                                        }
                                        zoneRegion.mergeFrom(presetRegion)
                                        envToSecs(zoneRegion.ampenv, true)
                                        envToSecs(zoneRegion.modenv, false)
                                        zoneRegion.delayModLFO =
                                            if (zoneRegion.delayModLFO < -11950f) 0f
                                            else timecentsToSecsF(zoneRegion.delayModLFO)
                                        zoneRegion.delayVibLFO =
                                            if (zoneRegion.delayVibLFO < -11950f) 0f
                                            else timecentsToSecsF(zoneRegion.delayVibLFO)

                                        val sh = shdrs[shIndex]
                                        zoneRegion.offset += sh.start.toLong() and 0xFFFFFFFFL
                                        zoneRegion.end += sh.end.toLong() and 0xFFFFFFFFL
                                        zoneRegion.loopStart +=
                                            sh.startLoop.toLong() and 0xFFFFFFFFL
                                        zoneRegion.loopEnd += sh.endLoop.toLong() and 0xFFFFFFFFL
                                        if (sh.endLoop > 0) zoneRegion.loopEnd -= 1
                                        if (zoneRegion.loopEnd > fontSampleCount) {
                                            zoneRegion.loopEnd = fontSampleCount.toLong()
                                        }
                                        if (zoneRegion.pitchKeycenter == -1) {
                                            zoneRegion.pitchKeycenter = sh.originalPitch
                                        }
                                        zoneRegion.tune += sh.pitchCorrection
                                        zoneRegion.sampleRate = sh.sampleRate
                                        zoneRegion.end =
                                            if (zoneRegion.end != 0L &&
                                                zoneRegion.end < fontSampleCount
                                            ) {
                                                zoneRegion.end + 1
                                            } else {
                                                fontSampleCount.toLong()
                                            }

                                        regions.add(Region().also { it.copyFrom(zoneRegion) })
                                        hadSampleID = true
                                    } else {
                                        zoneRegion.applyGen(iop, iamt, iamt and 0xFFFF)
                                    }
                                    ig++
                                }
                                if (ib == instBag && !hadSampleID) {
                                    instRegion.copyFrom(zoneRegion)
                                }
                                ib++
                            }
                            hadGenInstrument = true
                        } else {
                            presetRegion.applyGen(op, amt, amt and 0xFFFF)
                        }
                        g++
                    }
                    if (bag == pphdr.bagNdx && !hadGenInstrument) {
                        globalRegion.copyFrom(presetRegion)
                    }
                    bag++
                }
                outPresets[sortedIndex] =
                    Preset(pphdr.name, pphdr.bank, pphdr.preset, regions.toTypedArray())
            }

            return TinySoundFont(outPresets.filterNotNull().toTypedArray(), sfSamples)
        }
    }
}
