package rs.lostcity.client377.game.sound

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlin.math.pow

/**
 * Game audio (music + sound effects) for the shell, mirroring the web
 * client's pipeline: MIDI songs/jingles synthesized with [TinySoundFont]
 * (the same engine + soundfont the web `tinymidipcm` wasm runs) and
 * procedural JagFX effects, both at 22050 Hz.
 *
 * The observable web state machine is ported where players can hear it:
 *  - MIDI_SONG: 65535 = stop, `nextMidiSong != id && midiActive &&
 *    nextMusicDelay == 0` guard, fade-swap driven by the wrapper's 0.25 dB
 *    / 50 ms counter (starting at the 200 "reset" step, which makes the
 *    FIRST switch instant — `fade >= 144` commits immediately);
 *  - MIDI_JINGLE: immediate (no-fade) replace + nextMusicDelay countdown
 *    that re-requests the area song with fading on expiry;
 *  - SYNTH_SOUND / SOUND_AREA: per-cycle delay countdown, 50-deep queue,
 *    `delay += JagFX.delays[id]`;
 *  - options clientcodes 3/4: 0..3 = 0/-4/-8/-12 dB, 4 = off (re-enable
 *    re-requests the area song fading).
 *
 * All game-side calls run under the entity lock (packet thread); the
 * render loop owns the AudioTracks. [initMusic] must run before login.
 */
object AudioEngine {

    private const val TAG = "LC377"
    private const val MUSIC_RATE = SmfPlayer.SAMPLE_RATE
    private const val BLOCK = 1024 // frames per render slice

    // web-client fade constants (tinymidipcm.js wrapper)
    private const val FADE_STEP_DB = 0.25f
    private const val FADE_END_STEP = 144
    private const val FADE_RESET_STEP = 200
    private const val BASE_GAIN_DB = -20f // wrapper gainNode 0.1

    @Volatile private var initialised = false
    private var tsf: TinySoundFont? = null
    private var player: SmfPlayer? = null
    private var musicTrack: AudioTrack? = null
    private var fxTrack: AudioTrack? = null

    // ---- music state (guarded by `this`) -----------------------------------
    private var musicActive = true
    private var musicVolumeDb = 0f
    private var fadeCounter = FADE_RESET_STEP
    private var fadePending: ByteArray? = null
    private var musicStarted = false

    private var nextMidiSong = -1
    private var nextMusicDelay = 0

    /** The web `midiSong` the next arriving archive-2 file must match. */
    private var expectedSongId = -1
    private var expectedJingle = false

    /**
     * Set by the engine: fetch archive 2 file [id], deliver via [onSongData].
     * Assigning re-requests a song requested before the fetcher existed (the
     * first MIDI_SONG can beat the audio init); assigning null (world stop)
     * silences everything, like logout.
     */
    var songFetcher: ((Int) -> Unit)? = null
        set(value) {
            field = value
            if (value == null) {
                stopAll()
            } else {
                val pending: Int
                synchronized(this) { pending = expectedSongId }
                if (pending >= 0) value(pending)
            }
        }

    // ---- fx state -----------------------------------------------------------
    private var waveEnabled = true
    private var waveVolumeDb = 0f

    private class Clip(val pcm: ByteArray, var pos: Int)

    private class Queued(val id: Int, val loops: Int, var delay: Int)

    private val waveQueue = ArrayList<Queued>()
    private val activeClips = ArrayList<Clip>()

    private var thread: Thread? = null
    @Volatile private var paused = false

    // ------------------------------------------------------------------ init

    /** Loads the bundled soundfont and opens the output tracks. Idempotent. */
    @Synchronized
    fun initMusic(context: Context) {
        if (initialised) return
        try {
            val sf2 = context.assets.open("soundfonts/SCC1_Florestan.sf2").use { it.readBytes() }
            val font = TinySoundFont.load(sf2)
            font.setOutput(MUSIC_RATE, BASE_GAIN_DB + musicVolumeDb)
            font.setMaxVoices(160)
            tsf = font
            player = SmfPlayer(font)
            musicTrack = streamTrack(2, MUSIC_RATE)
            fxTrack = streamTrack(1, JagFx.WAVE_RATE)
            initialised = true
            startThread()
            Log.i(TAG, "audio: soundfont loaded (${font.presetCount()} presets)")
        } catch (t: Throwable) {
            Log.w(TAG, "audio init failed: $t")
        }
    }

    /** `sounds.dat` from the cache's `sounds` jag. */
    fun initJagFx(dat: ByteArray) {
        try {
            JagFx.init(rs.lostcity.client377.game.io.Packet(dat))
            Log.i(TAG, "jagfx: synths loaded")
        } catch (t: Throwable) {
            Log.w(TAG, "jagfx init failed: $t")
        }
    }

    private fun streamTrack(channels: Int, rate: Int): AudioTrack {
        val chans = if (channels == 2) {
            AudioFormat.CHANNEL_OUT_STEREO
        } else {
            AudioFormat.CHANNEL_OUT_MONO
        }
        val minBuf = AudioTrack.getMinBufferSize(
            rate, chans, AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(BLOCK * channels * 2 * 4)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(rate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(chans)
                    .build(),
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    // ------------------------------------------------------------ game side

    /** MIDI_SONG packet: p2_alt3(songId); 65535 = stop. */
    fun onMidiSong(songId: Int) {
        var id = songId
        if (id == 65535) id = -1
        var fetch = -1
        synchronized(this) {
            if (nextMidiSong != id && musicActive && nextMusicDelay == 0) {
                expectedSongId = id
                expectedJingle = false
                if (id >= 0) fetch = id else stopMusic()
            }
            nextMidiSong = id
        }
        if (fetch >= 0) {
            Log.i("LC377", "music: fetch song $fetch")
            songFetcher?.invoke(fetch)
        }
    }

    /** MIDI_JINGLE packet: p2_alt1(id), g3_alt3(delay ms). */
    fun onMidiJingle(jingleId: Int, delayMs: Int) {
        synchronized(this) {
            if (!musicActive) return
            expectedSongId = jingleId
            expectedJingle = true
            nextMusicDelay = delayMs
        }
        songFetcher?.invoke(jingleId)
    }

    /** SYNTH_SOUND packet: p2(synthId), p1(loops), p2(delay cycles). */
    fun onSynthSound(id: Int, loops: Int, delay: Int) {
        Log.i("LC377", "sfx: synth $id loops=$loops delay=$delay")
        synchronized(this) {
            if (!waveEnabled || waveQueue.size >= 50) return
            waveQueue.add(Queued(id, loops, delay + JagFx.delays.getOrElse(id) { 0 }))
        }
    }

    /** SOUND_AREA zone packet, already range-checked by the caller. */
    fun onAreaSound(id: Int, loops: Int) {
        synchronized(this) {
            if (!waveEnabled || waveQueue.size >= 50) return
            waveQueue.add(Queued(id, loops, JagFx.delays.getOrElse(id) { 0 }))
        }
    }

    /** Options clientcode 3 (music): 0..3 = 0/-4/-8/-12 dB, 4 = off. */
    fun setMusicSetting(value: Int) {
        var resumeId = -1
        var shouldFetch = false
        synchronized(this) {
            val last = musicActive
            when (value) {
                0 -> { musicVolumeDb = 0f; musicActive = true }
                1 -> { musicVolumeDb = -4f; musicActive = true }
                2 -> { musicVolumeDb = -8f; musicActive = true }
                3 -> { musicVolumeDb = -12f; musicActive = true }
                4 -> musicActive = false
                else -> return
            }
            tsf?.setGlobalGainDb(BASE_GAIN_DB + musicVolumeDb)
            if (musicActive != last) {
                if (musicActive) {
                    resumeId = nextMidiSong
                    shouldFetch = resumeId >= 0
                    expectedSongId = resumeId
                    expectedJingle = false
                } else {
                    stopMusic()
                }
                nextMusicDelay = 0
            }
        }
        if (shouldFetch) songFetcher?.invoke(resumeId)
    }

    /** Options clientcode 4 (sound effects). */
    fun setSfxSetting(value: Int) {
        synchronized(this) {
            when (value) {
                0 -> { waveVolumeDb = 0f; waveEnabled = true }
                1 -> { waveVolumeDb = -4f; waveEnabled = true }
                2 -> { waveVolumeDb = -8f; waveEnabled = true }
                3 -> { waveVolumeDb = -12f; waveEnabled = true }
                4 -> waveEnabled = false
            }
            if (!waveEnabled) {
                waveQueue.clear()
            }
        }
    }

    /** One client cycle (TS `soundsDoQueue`): jingle countdown + fx delays. */
    fun tick() {
        var refetch = -1
        synchronized(this) {
            if (waveEnabled) {
                var i = 0
                while (i < waveQueue.size) {
                    val q = waveQueue[i]
                    if (q.delay <= 0) {
                        JagFx.generate(q.id, q.loops)?.let { pcm ->
                            activeClips.add(Clip(pcm, 0))
                            ensureFxRunning()
                        }
                        waveQueue.removeAt(i)
                    } else {
                        q.delay-- // TS decrements one cycle per tick
                        i++
                    }
                }
            }
            if (nextMusicDelay > 0) {
                nextMusicDelay -= 20
                if (nextMusicDelay < 0) nextMusicDelay = 0
                if (nextMusicDelay == 0 && musicActive) {
                    val id = nextMidiSong
                    if (id >= 0) {
                        expectedSongId = id
                        expectedJingle = false
                        refetch = id
                    }
                }
            }
        }
        if (refetch >= 0) songFetcher?.invoke(refetch)
    }

    // --------------------------------------------------------- data arrived

    /**
     * Archive-2 file (song/jingle) fetched by [songFetcher]. Ignored unless
     * it is still the song the server asked for (TS `midiSong === req.file`).
     */
    fun onSongData(id: Int, bytes: ByteArray?) {
        val jingle: Boolean
        Log.i("LC377", "music: data song $id = ${bytes?.size ?: "null"} B")
        synchronized(this) {
            if (!initialised || id != expectedSongId || bytes == null ||
                bytes.isEmpty() || !musicActive
            ) {
                return
            }
            jingle = expectedJingle
            if (jingle) {
                // playMidi(fading=false): stop + start immediately, counter reset
                fadePending = null
                fadeCounter = FADE_RESET_STEP
                startPlayback(bytes, loop = false)
                return
            }
            if (fadeCounter >= FADE_END_STEP) {
                // first switch after a reset: stepFade commits instantly
                fadePending = null
                startPlayback(bytes, loop = true)
                fadeCounter = (-(musicVolumeDb / FADE_STEP_DB)).toInt()
                musicStarted = true
            } else {
                fadePending = bytes
            }
        }
    }

    private fun stopMusic() {
        fadePending = null
        musicStarted = false
        fadeCounter = FADE_RESET_STEP
        player?.stop()
        musicTrack?.let {
            try {
                it.pause()
                it.flush()
            } catch (_: IllegalStateException) {
            }
        }
    }

    private fun startPlayback(midi: ByteArray, loop: Boolean) {
        val p = player ?: return
        tsf?.noteOffAll()
        try {
            p.play(midi, loop)
            Log.i("LC377", "music: playback started (${midi.size} B midi, loop=$loop)")
        } catch (t: Throwable) {
            // A corrupt/unsupported .mid (bad fetch, unknown format) must never
            // take the world down; log and stay silent until the next song.
            Log.w(TAG, "midi play failed (${midi.size} bytes, head=${
                midi.take(4).joinToString(" ") { (it.toInt() and 0xff).toString(16) }
            }): $t")
            return
        }
        musicTrack?.let {
            try {
                it.play()
            } catch (_: IllegalStateException) {
            }
        }
        startThread()
    }

    // ------------------------------------------------------------- threads

    private fun ensureFxRunning() {
        fxTrack?.let {
            try {
                it.play()
            } catch (_: IllegalStateException) {
            }
        }
    }

    @Synchronized
    fun pause() {
        paused = true
        try {
            musicTrack?.pause()
            fxTrack?.pause()
        } catch (_: IllegalStateException) {
        }
    }

    @Synchronized
    fun resume() {
        paused = false
        if (musicStarted || activeClips.isNotEmpty()) {
            try {
                musicTrack?.play()
                fxTrack?.play()
            } catch (_: IllegalStateException) {
            }
        }
    }

    /** Silence music + drop queued effects (world stop / logout). */
    @Synchronized
    fun stopAll() {
        stopMusic()
        waveQueue.clear()
        activeClips.clear()
        nextMidiSong = -1
        nextMusicDelay = 0
        expectedSongId = -1
    }

    /** Tear down on session end so a fresh login starts clean tracks. */
    @Synchronized
    fun shutdown() {
        if (!initialised) return
        initialised = false
        stopMusic()
        activeClips.clear()
        waveQueue.clear()
        runCatching { musicTrack?.release() }
        runCatching { fxTrack?.release() }
        musicTrack = null
        fxTrack = null
        tsf = null
        player = null
        nextMidiSong = -1
        nextMusicDelay = 0
        expectedSongId = -1
    }

    private fun startThread() {
        if (thread?.isAlive == true) return
        thread = Thread({ audioLoop() }, "lc377-audio").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY + 1
            start()
        }
    }

    private val musicBuf = FloatArray(BLOCK * 2)
    private val musicShorts = ShortArray(BLOCK * 2)
    private val fxShorts = ShortArray(BLOCK)

    private fun audioLoop() {
        var lastFadeStepAt = System.nanoTime()
        while (initialised) {
            if (paused) {
                sleepQuietly(100)
                continue
            }
            val wantMusic: Boolean
            val gainDb: Float
            synchronized(this) {
                // fade counter advances every 50 ms (web fadeInterval)
                if (fadePending != null && System.nanoTime() - lastFadeStepAt >= 50_000_000L) {
                    lastFadeStepAt = System.nanoTime()
                    fadeCounter++
                    if (fadeCounter >= FADE_END_STEP) {
                        val next = fadePending!!
                        fadePending = null
                        startPlayback(next, loop = true)
                        fadeCounter = (-(musicVolumeDb / FADE_STEP_DB)).toInt()
                        musicStarted = true
                    }
                }
                wantMusic = musicStarted && player?.let { !it.finished } == true
                gainDb = if (fadePending != null) {
                    BASE_GAIN_DB - fadeCounter * FADE_STEP_DB
                } else {
                    BASE_GAIN_DB + musicVolumeDb
                }
            }

            val playedMusic = if (wantMusic && musicTrack != null) {
                tsf?.setGlobalGainDb(gainDb)
                synchronized(this) {
                    player?.process(BLOCK)
                    tsf?.renderFloat(musicBuf, BLOCK)
                }
                for (i in 0 until BLOCK * 2) {
                    val v = musicBuf[i]
                    musicShorts[i] = when {
                        v < -1f -> Short.MIN_VALUE
                        v > 1f -> Short.MAX_VALUE
                        else -> (v * 32767.5f).toInt().toShort()
                    }
                }
                writeBlocking(musicTrack, musicShorts, musicShorts.size)
                true
            } else {
                false
            }

            val playedFx = pumpFx()
            if (!playedMusic && !playedFx) sleepQuietly(20)
        }
    }

    /** @return true if it consumed a block (i.e. fx were active). */
    private fun pumpFx(): Boolean {
        val clips: List<Clip>
        val fxGain: Float
        synchronized(this) {
            clips = activeClips.toList()
            fxGain = 10f.pow(waveVolumeDb / 20f)
        }
        if (clips.isEmpty()) return false
        var i = 0
        while (i < clips.size) {
            if (clips[i].pos >= clips[i].pcm.size) {
                synchronized(this) { activeClips.remove(clips[i]) }
            }
            i++
        }

        for (f in 0 until BLOCK) fxShorts[f] = 0
        var anyAlive = false
        for (c in clips) {
            if (c.pos >= c.pcm.size) continue
            anyAlive = true
            var f = 0
            while (f < BLOCK && c.pos < c.pcm.size) {
                val sample = ((c.pcm[c.pos].toInt() and 0xFF) - 128) * 256
                val acc = fxShorts[f] + (sample * fxGain).toInt()
                fxShorts[f] = acc.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
                c.pos++
                f++
            }
        }
        if (!anyAlive) return false
        writeBlocking(fxTrack, fxShorts, BLOCK)
        return true
    }

    private fun writeBlocking(track: AudioTrack?, shorts: ShortArray, count: Int) {
        val t = track ?: return
        try {
            t.write(shorts, 0, count)
        } catch (_: Exception) {
            sleepQuietly(20)
        }
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }
}
