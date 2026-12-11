package rs.lostcity.client377.game.sound

/**
 * Minimal Standard MIDI File player driving a [TinySoundFont] — the role
 * TinyMidiLoader plays in the web client's `tinymidipcm` pipeline. Parses
 * type-0/1 SMFs (RS music is all format 0/1 with metronome-free event
 * lists), bakes the tempo map into an absolute sample timeline and feeds
 * events as they come due, looping at song end (like `tml_loop_all`).
 *
 * Not thread-safe: the music render thread owns instances.
 */
class SmfPlayer(private val tsf: TinySoundFont) {

    class SmfException(message: String) : Exception(message)

    internal class Ev(val sample: Float, val a: Int, val b: Int, val c: Int)
    // a: type|ch; b/c: params

    class Song internal constructor(
        internal val events: Array<Ev>,
        val lengthSamples: Float,
    )

    private var song: Song? = null
    private var looping = true
    private var nextIdx = 0
    private var position = 0.0

    /** true while a one-shot song still has material ahead (false → engine idle). */
    var finished: Boolean = false
        private set

    fun play(midi: ByteArray, loop: Boolean) {
        val s = parse(midi)
        song = s
        looping = loop
        nextIdx = 0
        position = 0.0
        finished = false
        tsf.reset()
        process(0)
    }

    fun stop() {
        song = null
        finished = true
    }

    /** Advances the timeline by [frames] and applies every event that falls due. */
    fun process(frames: Int) {
        val s = song ?: return
        if (finished) return
        var target = position + frames
        while (true) {
            if (nextIdx >= s.events.size) {
                if (s.lengthSamples <= 0f) break
                if (target < s.lengthSamples.toDouble()) break
                if (looping) {
                    target -= s.lengthSamples.toDouble()
                    position -= s.lengthSamples.toDouble()
                    nextIdx = 0
                    continue
                }
                // one-shot: give releases a tail, then go idle
                if (target - s.lengthSamples > TAIL_SECONDS * SAMPLE_RATE) {
                    finished = true
                }
                break
            }
            val ev = s.events[nextIdx]
            if (ev.sample > target) break
            apply(ev)
            nextIdx++
        }
        position = target.coerceAtLeast(0.0)
    }

    private fun apply(ev: Ev) {
        val type = (ev.a shr 4) and 0xF
        val ch = ev.a and 0xF
        when (type) {
            0x9 -> if (ev.c > 0) tsf.channelNoteOn(ch, ev.b, ev.c / 127f) else tsf.channelNoteOff(ch, ev.b)
            0x8 -> tsf.channelNoteOff(ch, ev.b)
            0xB -> tsf.channelMidiControl(ch, ev.b, ev.c)
            0xC -> tsf.channelSetPresetNumber(ch, ev.b, ch == 9)
            0xE -> tsf.channelSetPitchWheel(ch, ev.b)
        }
    }

    // ------------------------------------------------------------------ parse

    fun parse(midi: ByteArray): Song {
        if (midi.size < 14) throw SmfException("midi too short")
        if (String(midi, 0, 4, Charsets.ISO_8859_1) != "MThd") throw SmfException("no MThd")
        val format = be16(midi, 8)
        val ntracks = be16(midi, 10)
        val division = be16(midi, 12)
        if (format == 2) throw SmfException("format 2 unsupported")
        val tpqn = if (division and 0x8000 != 0) 480 else division.coerceIn(1, 32767)

        // raw events per track: (tick, a, b, c)
        data class Raw(val tick: Int, val a: Int, val b: Int, val c: Int)
        val all = ArrayList<Raw>()
        val tempos = ArrayList<Pair<Int, Int>>() // (tick, usPerQuarter)
        var maxTick = 0

        var pos = 14
        for (t in 0 until ntracks) {
            if (pos + 8 > midi.size) break
            if (String(midi, pos, 4, Charsets.ISO_8859_1) != "MTrk") throw SmfException("no MTrk")
            val len = be32(midi, pos + 4)
            val end = (pos + 8 + len).coerceAtMost(midi.size)
            pos += 8
            var tick = 0
            var running = -1
            while (pos < end) {
                // delta time (VLQ)
                var delta = 0
                while (true) {
                    if (pos >= end) break
                    val v = midi[pos++].toInt() and 0xFF
                    delta = (delta shl 7) or (v and 0x7F)
                    if (v and 0x80 == 0) break
                }
                tick += delta
                if (tick > maxTick) maxTick = tick
                if (pos >= end) break
                var status = midi[pos].toInt() and 0xFF
                if (status and 0x80 == 0) {
                    status = running
                } else {
                    pos++
                    if (status < 0xF0) running = status
                }
                if (status == 0xFF) { // meta
                    if (pos >= end) break
                    val meta = midi[pos++].toInt() and 0xFF
                    val mlen = readVLQ(midi, pos, end).let { pos = it[1]; it[0] }
                    if (meta == 0x51 && mlen == 3 && pos + 3 <= midi.size) {
                        val us = ((midi[pos].toInt() and 0xFF) shl 16) or
                            ((midi[pos + 1].toInt() and 0xFF) shl 8) or
                            (midi[pos + 2].toInt() and 0xFF)
                        if (us > 0) tempos += tick to us
                    }
                    pos += mlen
                    continue
                }
                if (status == 0xF0 || status == 0xF7) { // sysex
                    val slen = readVLQ(midi, pos, end).let { pos = it[1]; it[0] }
                    pos += slen
                    continue
                }
                if (status in 0xF1..0xFE) { // sysrt etc — no operands
                    continue
                }
                val type = status and 0xF0
                val ch = status and 0x0F
                when (type) {
                    0xC0, 0xD0 -> {
                        if (pos >= end) break
                        val v = midi[pos++].toInt() and 0xFF
                        all += Raw(tick, type or ch, v, 0)
                    }
                    else -> {
                        if (pos + 2 > end) break
                        val d1 = midi[pos].toInt() and 0xFF
                        val d2 = midi[pos + 1].toInt() and 0xFF
                        pos += 2
                        all += Raw(tick, type or ch, d1, d2)
                    }
                }
            }
            pos = end
        }

        // ---- bake tempo map into sample times ----
        tempos.sortBy { it.first }
        val events = ArrayList<Ev>(all.size + 1)
        var usPerQn = 500_000
        var lastTick = 0
        var posSeconds = 0.0

        val sorted = all.sortedWith(compareBy({ it.tick }, { it.a }, { it.b }))
        // walk in tick order, applying tempo changes at/before each tick
        var i = 0
        var pendingTempoChanges = ArrayList<Pair<Int, Int>>()
        tempos.forEach { (t, u) -> pendingTempoChanges.add(t to u) }
        var tIdx = 0
        lastTick = 0
        posSeconds = 0.0
        while (i < sorted.size) {
            val tick = sorted[i].tick
            // flush tempo changes up to this tick
            while (tIdx < pendingTempoChanges.size && pendingTempoChanges[tIdx].first <= tick) {
                val (t, u) = pendingTempoChanges[tIdx]
                posSeconds += (t - lastTick).toDouble() * usPerQn / 1_000_000.0 / tpqn
                lastTick = t
                usPerQn = u
                tIdx++
            }
            val sample =
                ((posSeconds + (tick - lastTick).toDouble() * usPerQn / 1_000_000.0 / tpqn) *
                    SAMPLE_RATE).toFloat()
            while (i < sorted.size && sorted[i].tick == tick) {
                val r = sorted[i]
                // skip note-offs with no matching on beyond voice logic (tsf handles it)
                events.add(Ev(sample, r.a, r.b, r.c))
                i++
            }
        }

        val endSeconds = posSeconds +
            (maxTick - lastTick).toDouble() * usPerQn / 1_000_000.0 / tpqn
        val length = (endSeconds * SAMPLE_RATE).coerceAtLeast(1.0).toFloat()
        return Song(events.toTypedArray(), length)
    }

    companion object {
        const val SAMPLE_RATE = 22050
        private const val TAIL_SECONDS = 1.0

        private fun be16(b: ByteArray, o: Int) =
            ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

        private fun be32(b: ByteArray, o: Int) =
            ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
                ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)

        private fun readVLQ(b: ByteArray, from: Int, end: Int): IntArray {
            var v = 0
            var p = from
            while (p < end) {
                val x = b[p++].toInt() and 0xFF
                v = (v shl 7) or (x and 0x7F)
                if (x and 0x80 == 0) break
            }
            return intArrayOf(v, p)
        }
    }
}
