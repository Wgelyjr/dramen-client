package rs.lostcity.client377.game.io

/**
 * Port of `webclient500/src/io/Packet.ts` (mechanical translation).
 *
 * Numeric parity: TS `number` sites integer-forced (`|0`, `>>>`, `& 0xff`) map
 * to Kotlin `Int`; 64-bit sites map to `Long`. This class is the shared
 * fixture-test surface (plan §7.3a): vectors must agree with the TS client.
 */
class Packet(val data: ByteArray, var pos: Int = 0) {

    constructor(size: Int) : this(ByteArray(size))

    // TS `gBit*` readers (Packet.ts 377-402), used by entity-update decoding.
    private var bitPos: Int = 0

    /** TS `buf.bitPos` read access (entity new-vis loops bound their reads). */
    fun bitPosReader(): Int = bitPos

    /**
     * TS `gdata_alt1` (engine Packet.ts 743): read `len` forward bytes but
     * store them reversed (the APPEAR block is sent reversed via `pdata_alt1`).
     */
    fun gdata_alt1(len: Int): ByteArray {
        val out = ByteArray(len)
        for (i in len - 1 downTo 0) {
            out[i] = data[pos++]
        }
        return out
    }

    /** Bytes left in the buffer (entity packets size-check against `psize`). */
    fun remaining(): Int = data.size - pos

    fun gBitStart() {
        bitPos = pos shl 3
    }

    fun gBitEnd() {
        pos = (bitPos + 7) ushr 3
    }

    fun gBit(n: Int): Int {
        var n = n
        var bytePos = bitPos ushr 3
        var remaining = 8 - (bitPos and 7)
        var value = 0
        bitPos += n

        while (n > remaining) {
            value += (data[bytePos++].toInt() and BITMASK[remaining]) shl (n - remaining)
            n -= remaining
            remaining = 8
        }

        value += if (n == remaining) {
            data[bytePos].toInt() and BITMASK[remaining]
        } else {
            (data[bytePos].toInt() ushr (remaining - n)) and BITMASK[n]
        }
        return value
    }

    fun g1(): Int = data[pos++].toInt() and 0xff

    fun g1b(): Int = data[pos++].toInt()

    // TS `g*_alt*` accessors (Packet.ts 200-276), used by game-stream handlers.
    fun g1_alt1(): Int = (g1() + 128) and 0xff

    fun g1_alt2(): Int = (0 - g1()) and 0xff

    fun g1_alt3(): Int = (128 - g1()) and 0xff

    fun g1b_alt1(): Int = g1_alt1() shl 24 shr 24

    fun g1b_alt2(): Int = g1_alt2() shl 24 shr 24

    /** TS `g1b_alt3`: signed read of a (128 - v) written byte. */
    fun g1b_alt3(): Int = g1_alt3() shl 24 shr 24

    fun g2_alt1(): Int {
        val b0 = g1()
        val b1 = g1()
        return b0 or (b1 shl 8)
    }

    fun g2_alt2(): Int {
        val b0 = g1()
        val b1 = g1()
        return (b0 shl 8) or ((b1 + 128) and 0xff)
    }

    fun g2_alt3(): Int {
        val b0 = g1()
        val b1 = g1()
        return (b1 shl 8) or ((b0 + 128) and 0xff)
    }

    fun g4_alt1(): Int {
        val b0 = g1()
        val b1 = g1()
        val b2 = g1()
        val b3 = g1()
        return (b3 shl 24) or (b2 shl 16) or (b1 shl 8) or b0
    }

    fun g4_alt2(): Int {
        val b0 = g1()
        val b1 = g1()
        val b2 = g1()
        val b3 = g1()
        return (b2 shl 24) or (b3 shl 16) or (b0 shl 8) or b1
    }

    fun g4_alt3(): Int {
        val b0 = g1()
        val b1 = g1()
        val b2 = g1()
        val b3 = g1()
        return (b1 shl 24) or (b0 shl 16) or (b3 shl 8) or b2
    }

    // Kotlin Byte has no mixed-width `and`; every mask goes through toInt().
    fun g2(): Int =
        ((data[pos++].toInt() and 0xff) shl 8) or (data[pos++].toInt() and 0xff)

    /** Java-377 `g2b_alt1` == `g2_alt2` (same word reversal). Kotlin client
     * names it `g2b` for the big-endian signed read; alias here for port
     * readability. */
    fun g2b_alt1(): Int = g2b()

    /** Signed little-endian-variant 16-bit (TS `g2b_alt2`). */
    fun g2b_alt2(): Int = g2_alt2() shl 16 shr 16

    /** Signed big-endian 16-bit (TS `getInt16`). */
    fun g2b(): Int {
        val p = pos
        pos = p + 2
        return ((data[p].toInt() and 0xff) shl 8 or (data[p + 1].toInt() and 0xff)).toShort().toInt()
    }

    fun g3(): Int =
        ((data[pos++].toInt() and 0xff) shl 16) or
            ((data[pos++].toInt() and 0xff) shl 8) or
            (data[pos++].toInt() and 0xff)

    /** TS `g3_alt3`: byte-swapped 3-byte read (MIDI_JINGLE delay). */
    fun g3_alt3(): Int {
        val b0 = g1()
        val b1 = g1()
        val b2 = g1()
        return (b1 shl 16) or (b0 shl 8) or b2
    }

    fun g4(): Int =
        ((data[pos++].toInt() and 0xff) shl 24) or
            ((data[pos++].toInt() and 0xff) shl 16) or
            ((data[pos++].toInt() and 0xff) shl 8) or
            (data[pos++].toInt() and 0xff)

    fun g8(): Long = (g4().toLong() and 0xffffffffL) shl 32 or (g4().toLong() and 0xffffffffL)

    /** Smart encoding as used by Js5Archive lengths (< 0x8000: 2 bytes, else 4). */
    fun g2Smart(): Int {
        val high = data[pos].toInt() and 0xff
        return if (high < 0x80) {
            g1()
        } else {
            g2() - 0x8000
        }
    }

    /** TS `gjstr`: LF(10)-terminated; a byte at EOF without terminator is dropped, like the reference. */
    fun gjstr(): String {
        val sb = StringBuilder()
        while (true) {
            val b = data[pos++].toInt() and 0xff
            if (b == 10) {
                break
            }
            if (pos >= data.size) {
                break
            }
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    /** TS `gsmarts`: signed smart-encoding around 0x40 (`g1-0x40` / `g2-0xC000`). */
    fun gsmarts(): Int =
        if ((data[pos].toInt() and 0xff) < 0x80) g1() - 0x40 else g2() - 0xC000

    /** TS `gsmart`: unsigned smart-encoding (`g1` / `g2-0x8000`); map loc deltas. */
    fun gsmart(): Int =
        if ((data[pos].toInt() and 0xff) < 0x80) g1() else g2() - 0x8000

    fun gdata(len: Int): ByteArray {
        val out = ByteArray(len)
        System.arraycopy(data, pos, out, 0, len)
        pos += len
        return out
    }

    fun gdataInto(dst: ByteArray, off: Int, len: Int) {
        System.arraycopy(data, pos, dst, off, len)
        pos += len
    }

    /** TS `gdata_alt2`: +128-obfuscated read (player chat packets). */
    fun gdata_alt2(len: Int): ByteArray {
        val out = ByteArray(len)
        for (i in 0 until len) {
            out[i] = ((data[pos + i].toInt() and 0xff) + 128).toByte()
        }
        pos += len
        return out
    }

    fun p1(value: Int) {
        data[pos++] = value.toByte()
    }

    /** Signed 16-bit, value-reversed word (java 377 `p2b` = `p2_alt2`). */
    fun p2b(value: Int) = p2_alt2(value)

    fun p2(value: Int) {
        data[pos++] = (value ushr 8).toByte()
        data[pos++] = value.toByte()
    }

    /** TS `p1_alt1` (377 alt writer): `(value + 128) & 0xff`. */
    fun p1_alt1(value: Int) {
        data[pos++] = ((value + 128) and 0xff).toByte()
    }

    /** TS `p1_alt3` (377 alt writer): `(128 - value) & 0xff`. */
    fun p1_alt3(value: Int) {
        data[pos++] = ((128 - value) and 0xff).toByte()
    }

    /** TS `p2_alt1`: low byte, then high byte. */
    fun p2_alt1(value: Int) {
        data[pos++] = (value and 0xff).toByte()
        data[pos++] = ((value shr 8) and 0xff).toByte()
    }

    /** TS `p2_alt2`: high byte, then `(value + 128)`. */
    fun p2_alt2(value: Int) {
        data[pos++] = ((value shr 8) and 0xff).toByte()
        data[pos++] = ((value + 128) and 0xff).toByte()
    }

    /** TS `psize1`: stamp the payload size into the byte before it. */
    fun psize1(size: Int) {
        data[pos - size - 1] = size.toByte()
    }

    /** TS `p2_alt3` (377 alt writer): low `(value + 128)`, then high byte. */
    fun p2_alt3(value: Int) {
        data[pos++] = ((value + 128) and 0xff).toByte()
        data[pos++] = ((value shr 8) and 0xff).toByte()
    }

    fun p3(value: Int) {
        data[pos++] = (value ushr 16).toByte()
        data[pos++] = (value ushr 8).toByte()
        data[pos++] = value.toByte()
    }

    fun p4(value: Int) {
        data[pos++] = (value ushr 24).toByte()
        data[pos++] = (value ushr 16).toByte()
        data[pos++] = (value ushr 8).toByte()
        data[pos++] = value.toByte()
    }

    fun pdata(src: ByteArray, off: Int = 0, len: Int = src.size) {
        System.arraycopy(src, off, data, pos, len)
        pos += len
    }

    /** TS `pjstr`: raw UTF-16 code units, LF-terminated. */
    fun pjstr(str: String) {
        for (c in str) {
            p1(c.code)
        }
        p1(10)
    }

    /** ISAAC-masked opcode byte (TS `p1Enc`). */
    fun p1Enc(opcode: Int) {
        p1((opcode + (random?.nextInt ?: 0)) and 0xff)
    }

    /**
     * RSA-in-place like TS `rsaenc`: read the [0, pos) payload as a signed
     * big-endian integer (TS `BigInt.asIntN` ≙ `BigInteger(byte[])`),
     * modPow, then overwrite with `p1(len)` + encoded block. `toByteArray`
     * matches `bigIntToBytes` (minimal two's complement, sign byte padded).
     */
    fun rsaenc(mod: java.math.BigInteger, exp: java.math.BigInteger) {
        val length = pos
        val temp = data.copyOfRange(0, length)
        val rawEnc = java.math.BigInteger(temp).modPow(exp, mod).toByteArray()
        pos = 0
        p1(rawEnc.size)
        pdata(rawEnc)
    }

    var random: Isaac? = null

    companion object {
        /** TS `Packet.bitmask` (Uint32Array(33), i.e. mod-32 index wrap preserved). */
        private val BITMASK = IntArray(33) { (1 shl (it and 31)) - 1 }

        private val CRC_TABLE = IntArray(256).also { table ->
            for (i in 0 until 256) {
                var v = i
                for (bit in 0 until 8) {
                    v = if (v and 1 != 0) (v ushr 1) xor 0xEDB88320.toInt() else v ushr 1
                }
                table[i] = v
            }
        }

        /** JS5 CRC32: `~crc` of the table walk, as in `Packet.getcrc`. */
        fun getcrc(src: ByteArray, off: Int, len: Int): Int {
            var c = -1
            for (i in 0 until len) {
                c = (c ushr 8) xor CRC_TABLE[(c xor src[off + i].toInt()) and 0xff]
            }
            return c.inv()
        }

        fun getcrc(src: ByteArray): Int = getcrc(src, 0, src.size)
    }
}
