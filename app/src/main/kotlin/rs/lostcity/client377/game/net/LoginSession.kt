package rs.lostcity.client377.game.net

import rs.lostcity.client377.game.constants.Legacy289

import java.math.BigInteger
import rs.lostcity.client377.game.constants.ServerProt
import rs.lostcity.client377.game.constants.ServerZoneProt
import rs.lostcity.client377.game.datastruct.JString
import rs.lostcity.client377.game.io.Isaac
import rs.lostcity.client377.game.io.Packet
import kotlin.random.Random

/** Dev-RSA defaults from `webclient289/bundle.ts` (the running engine's pair). */
val DEV_RSA_N: BigInteger = BigInteger(
    "7162900525229798032761816791230527296329313291232324290237849263501208207972894053929065636522363163621000728841182238772712427862772219676577293600221789",
)
val DEV_RSA_E: BigInteger = BigInteger(
    "58778699976184461502525193738213253649000149147835990136706041084440742975821",
)

const val CLIENT_VERSION = 377

/** Fork revision (2004Scape worlds reject 377 and demand 289). */
const val LEGACY_REVISION = 289

/**
 * The shell's dev account (login form left blank). The engine's wire login
 * rejects empty username/password (`World.ts` requires 1–12 / 1–20 chars),
 * so "empty credentials on the form" maps to this stable throwaway pair —
 * auto-registered by the engine on first login, same save every time.
 */
const val DEV_USER = "ktdev"
const val DEV_PASS = "ktdevpass"

sealed class LoginResult {
    class Success(val session: LoginSession, val staffmodlevel: Int, val mouseTracked: Boolean) : LoginResult()

    companion object {
        /** Human text for the engine's login-reject codes (World.ts `onClientData`). */
        fun describeCode(code: Int): String = when (code) {
            3 -> "invalid username or password"
            4 -> "account has been disabled"
            5 -> "previous session is still logging out — wait a few seconds and try again"
            6 -> "client is out of date"
            7 -> "world is full"
            8 -> "login server offline"
            9 -> "login attempts exceeded"
            11 -> "rejected"
            12 -> "this account cannot enter members areas on this world"
            16 -> "too many login attempts"
            else -> "login rejected"
        }
    }

    class Rejected(val responseCode: Int) : LoginResult()
    class Failed(val reason: String) : LoginResult()
}

/**
 * Login + message stream (port of the `Client.ts` login92 path). Deviation:
 * the TS retries `response === 1` indefinitely; bounded here.
 */
class LoginSession private constructor(
    val stream: ClientStream,
    val out: Packet,
    val randomIn: Isaac,
    val staffmodlevel: Int,
    val mouseTracked: Boolean,
    /** Negotiated fork revision: 289 opcode tables + no ISAAC (v0.31.29). */
    val legacy: Boolean,
) {

    companion object {
        /**
         * Wire opcodes after `Legacy289.outbound` that carry a position:
         * MOVE_CLICK 155, MOVE_MINIMAPCLICK 236, MOVE_OPCLICK 67. Forensics
         * for the 289 server-side position warp (docs/android-bugs.md).
         */
        private val MOVE_WIRE_OPS = setOf(155, 236, 67)

        /** Nine `/crc` ints for the login packet (TS `getJagChecksums`). */
        fun fetchJagChecksum(host: String, secure: Boolean = false): IntArray {
            val scheme = if (secure) "https" else "http"
            val crc = java.net.URL("$scheme://$host/crc").openStream().use { it.readBytes() }
            val packet = Packet(crc)
            return IntArray(9) { packet.g4() }
        }

        /** Performs handshake + login92. [jagChecksum] = nine `/crc` ints. */
        fun login(
            host: String,
            username: String,
            password: String,
            jagChecksum: IntArray,
            reconnect: Boolean = false,
            rsaN: BigInteger = DEV_RSA_N,
            rsaE: BigInteger = DEV_RSA_E,
            maxAttempts: Int = 5,
            random: Random = Random.Default,
            secure: Boolean = false,
            clientVersion: Int = CLIENT_VERSION,
        ): LoginResult {
            var attempts = 0
            while (++attempts <= maxAttempts) {
                when (val r = attempt(host, username, password, jagChecksum, reconnect, rsaN, rsaE, random, secure, clientVersion)) {
                    is LoginResult.Rejected -> when {
                        r.responseCode == 1 -> continue
                        // code 6 doubles as "client is out of date": forks
                        // stamp their own revision (rs2.elyworks.net is
                        // 2004Scape and demands 289, not our 377). Retry once
                        // with the legacy revision, then give up (v0.31.28).
                        r.responseCode == 6 && clientVersion == CLIENT_VERSION ->
                            return login(
                                host, username, password, jagChecksum, reconnect,
                                rsaN, rsaE, maxAttempts, random, secure, LEGACY_REVISION,
                            )
                        else -> return r
                    }
                    else -> return r
                }
            }
            return LoginResult.Failed("login retried $maxAttempts times")
        }

        private fun attempt(
            host: String,
            username: String,
            password: String,
            jagChecksum: IntArray,
            reconnect: Boolean,
            rsaN: BigInteger,
            rsaE: BigInteger,
            random: Random,
            secure: Boolean,
            clientVersion: Int,
        ): LoginResult {
            val stream = try {
                ClientStream.open(host, secure)
            } catch (e: Exception) {
                return LoginResult.Failed("connect: ${e.message}")
            }
            return try {
                doAttempt(stream, username, password, jagChecksum, reconnect, rsaN, rsaE, random, clientVersion)
            } catch (e: Exception) {
                stream.close()
                LoginResult.Failed("login: ${e.message}")
            }
        }

        private fun doAttempt(
            stream: ClientStream,
            username: String,
            password: String,
            jagChecksum: IntArray,
            reconnect: Boolean,
            rsaN: BigInteger,
            rsaE: BigInteger,
            random: Random,
            clientVersion: Int = CLIENT_VERSION,
        ): LoginResult {
            val userhash = JString.toUserhash(username)
            val loginServer = ((userhash shr 16) and 0x1f).toInt()

            val out = Packet(5000)
            out.pos = 0
            out.p1(14)
            out.p1(loginServer)
            stream.write(out.data, 2)

            val discard = ByteArray(8)
            stream.readBytes(discard, 0, 8)
            var response = stream.readByte()
            if (response == 0) {
                val seedBuf = ByteArray(8)
                stream.readBytes(seedBuf, 0, 8)
                val loginSeed = Packet(seedBuf).g8()

                val seed = intArrayOf(
                    random.nextInt(99999999),
                    random.nextInt(99999999),
                    (loginSeed shr 32).toInt(),
                    (loginSeed and 0xffffffff).toInt(),
                )

                out.pos = 0
                out.p1(10)
                out.p4(seed[0])
                out.p4(seed[1])
                out.p4(seed[2])
                out.p4(seed[3])
                out.p4(1337) // uid
                out.pjstr(username)
                out.pjstr(password)
                out.rsaenc(rsaN, rsaE)

                val loginout = Packet(5000)
                loginout.pos = 0
                loginout.p1(if (reconnect) 18 else 16)
                loginout.p1(out.pos + 36 + 1 + 2 + 1)
                loginout.p1(255)
                loginout.p2(clientVersion)
                loginout.p1(0) // lowMem
                for (i in 0 until 9) {
                    loginout.p4(jagChecksum[i])
                }
                loginout.pdata(out.data, 0, out.pos)

                // 2004-lineage forks DO run ISAAC: opcode-only masking driven
                // by the client-supplied seed (+50 for the inbound direction,
                // World.ts processLogin `prot.id + encryptor.nextInt()`);
                // only the opcode NUMBERS differ at rev 289 (Legacy289).
                out.random = Isaac(seed)
                for (i in 0 until 4) {
                    seed[i] += 50
                }
                val randomIn = Isaac(seed)

                stream.write(loginout.data, loginout.pos)
                response = stream.readByte()

                if (response == 2 || response == 15) {
                    // 2 = login ok (staff byte + mouse-tracking byte follow);
                    // 15 = login reconnected (ghost session taken over, no
                    // extra bytes on the wire)
                    var staff = 0
                    var mouse = false
                    if (response == 2) {
                        staff = stream.readByte()
                        mouse = stream.readByte() == 1
                    }
                    return LoginResult.Success(
                        LoginSession(stream, out, randomIn, staff, mouse, clientVersion == LEGACY_REVISION),
                        staff,
                        mouse,
                    )
                }
            }
            return LoginResult.Rejected(response)
        }
    }

    /**
     * Reads one server message (port of `Client.tcpIn` framing): ISAAC-offset
     * opcode, size from the generated [ServerProt.SIZES] table (-1/−2 = inline
     * lengths), then the payload.
     */
    fun nextMessage(): Pair<Int, Packet> {
        var ptype = stream.readByte()
        ptype = (ptype - randomIn.nextInt) and 0xff
        var psize = if (legacy) Legacy289.LEGACY_SIZES[ptype] else ServerProt.SIZES[ptype]
        if (psize == 0) {
            // TS `ServerProtSizes` also carries the zone prots (the engine can
            // send OBJ_* top-level, TS lines 7484-7501); codegen keeps those
            // in a separate table, so fall back to it.
            psize = if (legacy) Legacy289.LEGACY_ZONE_SIZES[ptype] else ServerZoneProt.SIZES[ptype]
        }

        if (psize == -1) {
            psize = stream.readByte()
        } else if (psize == -2) {
            val hdr = ByteArray(2)
            stream.readBytes(hdr, 0, 2)
            psize = Packet(hdr).g2()
        }

        val payload = ByteArray(psize)
        stream.readBytes(payload, 0, psize)
        if (legacy) {
            // fork numbers -> canonical 377 opcode (zone prots can arrive
            // top-level too); -1 = fork packet we do not speak, dropped
            val op = Legacy289.canon(ptype)
            return (if (op >= 0) op else Legacy289.zoneCanon(ptype)) to Packet(payload)
        }
        return ptype to Packet(payload)
    }

    /**
     * ISAAC-masked opcode send (payload writers still set [out] `pos` manually).
     *
     * `out` is a single shared buffer, and sends arrive from the game-loop
     * thread *and* the UI/Compose thread (taps, chat, console). Without
     * serialization a UI `beginOut` reset the buffer while the cycle was
     * mid-build and the engine read a corrupt stream and dropped the socket
     * (docs/android-bugs.md #46): the lock is taken here and released by
     * [flushOut], which every call site pairs with this method.
     */
    private val outLock = java.util.concurrent.locks.ReentrantLock()

    private var outDropped = false // fork has no such packet; guarded by outLock

    fun beginOut(opcode: Int): Packet {
        outLock.lock()
        val wire = if (legacy) Legacy289.outbound(opcode) else opcode
        outDropped = wire < 0
        out.pos = 0
        if (!outDropped) out.p1Enc(wire)
        return out
    }

    fun flushOut() {
        try {
            if (!outDropped) {
                stream.write(out.data, out.pos)
                // Forensics (v0.31.38): a 289 server-side warp of ktdev to
                // z+6400 during a zone crossing (docs/android-bugs.md) needs
                // the exact bytes the engine saw. Move packets are the only
                // position-carrying client sends, so log those verbatim —
                // a handful of lines/sec at most, none while idle.
                if ((out.data[0].toInt() and 0xFF) in MOVE_WIRE_OPS) {
                    android.util.Log.i(
                        "LC377WIRE", "out op=${out.data[0].toInt() and 0xFF} " +
                            out.data.take(minOf(out.pos, 40)).joinToString("") { "%02x".format(it) },
                    )
                }
            }
        } finally {
            if (outLock.isHeldByCurrentThread) outLock.unlock()
        }
    }

    fun close() = stream.close()
}
