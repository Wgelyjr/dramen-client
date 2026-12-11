package rs.lostcity.client377.game.wordfilter

import rs.lostcity.client377.game.io.Packet

/** Port of `wordfilter/WordPack.ts`. */
object WordPack {

    private val TABLE: CharArray =
        (" etaoihnsrdlumwcyfgpbvkxjqz0123456789 !?.,:;()-&*\\'@#+=£\$%\"[]").toCharArray()

    // TS builder is an unbounded array; 512 covers the 100-byte chat buffer × 2 nibbles
    private val builder = CharArray(512)
    private val temp = Packet(ByteArray(100))

    fun unpack(word: Packet, length: Int): String {
        var pos = 0
        var carry = -1
        for (index in 0 until length) {
            val value = word.g1()
            var nibble = value shr 4 and 0xf
            if (carry != -1) {
                builder[pos++] = TABLE[(carry shl 4) + nibble - 195]
                carry = -1
            } else if (nibble < 13) {
                builder[pos++] = TABLE[nibble]
            } else {
                carry = nibble
            }

            nibble = value and 0xf
            if (carry != -1) {
                builder[pos++] = TABLE[(carry shl 4) + nibble - 195]
                carry = -1
            } else if (nibble < 13) {
                builder[pos++] = TABLE[nibble]
            } else {
                carry = nibble
            }
        }

        var uppercase = true
        for (index in 0 until pos) {
            val c = builder[index]
            if (uppercase && c in 'a'..'z') {
                builder[index] = c.uppercaseChar()
                uppercase = false
            }
            if (c == '.' || c == '!' || c == '?') {
                uppercase = true
            }
        }
        return String(builder, 0, pos)
    }

    fun sanitize(str: String): String {
        temp.pos = 0
        pack(temp, str)
        val length = temp.pos
        temp.pos = 0
        return unpack(temp, length)
    }

    fun pack(word: Packet, strIn: String) {
        var str = strIn
        if (str.length > 80) {
            str = str.substring(0, 80)
        }
        str = str.lowercase()
        var carry = -1
        for (index in 0 until str.length) {
            val c = str[index]
            var currentChar = 0
            for (lookupIndex in TABLE.indices) {
                if (c == TABLE[lookupIndex]) {
                    currentChar = lookupIndex
                    break
                }
            }
            if (currentChar > 12) {
                currentChar += 195
            }
            if (carry == -1) {
                if (currentChar < 13) {
                    carry = currentChar
                } else {
                    word.p1(currentChar)
                }
            } else if (currentChar < 13) {
                word.p1((carry shl 4) + currentChar)
                carry = -1
            } else {
                word.p1((carry shl 4) + (currentChar shr 4))
                carry = currentChar and 0xf
            }
        }
        if (carry != -1) {
            word.p1(carry shl 4)
        }
    }
}
