package rs.lostcity.client377.game.datastruct

/** Port of `datastruct/JString.ts`. TS bigints fit signed 64-bit here: userhashes are < 37^12 < Long.MAX and [hashCode] masks to 56 bits. */
object JString {

    private val USERHASH_CHAR: CharArray = charArrayOf('_') + ('a'..'z').toList().toCharArray() + ('0'..'9').toList().toCharArray()

    fun toUserhash(str: String): Long {
        var l = 0L
        var i = 0
        while (i < str.length && i < 12) {
            val c = str[i].code
            l *= 37
            when (c) {
                in 0x41..0x5A -> l += (c + 1 - 0x41).toLong()
                in 0x61..0x7A -> l += (c + 1 - 0x61).toLong()
                in 0x30..0x39 -> l += (c + 27 - 0x30).toLong()
            }
            i++
        }

        while (l % 37L == 0L && l != 0L) {
            l /= 37L
        }
        return l
    }

    fun toRawUsername(value: Long): String {
        // >= 37 to the 12th power
        if (value < 0 || value >= 6582952005840035281L) {
            return "invalid_name"
        }
        if (value % 37L == 0L) {
            return "invalid_name"
        }

        var v = value
        var len = 0
        val chars = CharArray(12)
        while (v != 0L) {
            val l1 = v
            v /= 37L
            chars[11 - len++] = USERHASH_CHAR[(l1 - v * 37L).toInt()]
        }
        return String(chars, 12 - len, len)
    }

    fun toSentenceCase(input: String): String {
        val chars = input.lowercase().toCharArray()
        var punctuation = true
        for (index in chars.indices) {
            val c = chars[index]
            if (punctuation && c in 'a'..'z') {
                chars[index] = c.uppercaseChar()
                punctuation = false
            }
            if (c == '.' || c == '!') {
                punctuation = true
            }
        }
        return String(chars)
    }

    fun getRepeatedCharacter(str: String): String = "*".repeat(str.length)

    fun formatIPv4(ip: Int): String = "${ip shr 24 and 0xff}.${ip shr 16 and 0xff}.${ip shr 8 and 0xff}.${ip and 0xff}"

    fun toScreenName(str: String): String {
        if (str.isEmpty()) {
            return str
        }
        val chars = str.toCharArray()
        for (i in chars.indices) {
            if (chars[i] == '_') {
                chars[i] = ' '
                if (i + 1 < chars.size && chars[i + 1] in 'a'..'z') {
                    chars[i + 1] = (chars[i + 1].code + 'A'.code - 97).toChar()
                }
            }
        }
        if (chars[0] in 'a'..'z') {
            chars[0] = (chars[0].code + 'A'.code - 97).toChar()
        }
        return String(chars)
    }

    fun hashCode(str: String): Long {
        val upper = str.uppercase()
        var hash = 0L
        for (i in upper.indices) {
            hash = hash * 61 + upper[i].code - 32
            hash = (hash + (hash ushr 56)) and 0x00FFFFFFFFFFFFFFL
        }
        return hash
    }
}
