package rs.lostcity.client377.game.wordfilter

import rs.lostcity.client377.game.io.JagFile
import rs.lostcity.client377.game.io.Packet

/**
 * Port of `wordfilter/WordFilter.ts`. Deviations: operates on UTF-16 code
 * units instead of code points (non-BMP input is squashed to spaces by
 * [format] either way); `String.prototype.trim` differences on exotic
 * whitespace (U+FEFF) are not reproduced.
 */
object WordFilter {

    private val PERIOD = intArrayOf('d'.code, 'o'.code, 't'.code)
    private val AMPERSAT = intArrayOf('('.code, 'a'.code, ')'.code)
    private val SLASH = intArrayOf('s'.code, 'l'.code, 'a'.code, 's'.code, 'h'.code)

    private val whitelist = listOf("cook", "cook's", "cooks", "seeks", "sheet", "woop", "woops", "faq", "noob", "noobs")

    private var tlds: Array<IntArray> = emptyArray()
    private lateinit var tldTypes: IntArray
    private var badWords: Array<IntArray> = emptyArray()
    private lateinit var badCombinations: Array<IntArray?>
    private var domains: Array<IntArray> = emptyArray()
    private lateinit var fragments: IntArray

    fun unpack(wordenc: JagFile) {
        val frag = Packet(wordenc.read("fragmentsenc.txt") ?: throw IllegalArgumentException("missing fragmentsenc.txt"))
        val bad = Packet(wordenc.read("badenc.txt") ?: throw IllegalArgumentException("missing badenc.txt"))
        val domain = Packet(wordenc.read("domainenc.txt") ?: throw IllegalArgumentException("missing domainenc.txt"))
        val tld = Packet(wordenc.read("tldlist.txt") ?: throw IllegalArgumentException("missing tldlist.txt"))
        read(bad, domain, frag, tld)
    }

    fun filter(input: String): String {
        val characters = input.toCharArray()
        format(characters)
        val trimmed = String(characters).trim()
        val lowercase = trimmed.lowercase()
        val filtered = lowercase.toCharArray()
        filterTlds(filtered)
        filterBadWords(filtered)
        filterDomains(filtered)
        filterFragments(filtered)
        for (word in whitelist) {
            var offset = -1
            while (lowercase.indexOf(word, offset + 1).also { offset = it } != -1) {
                val whitelisted = word.toCharArray()
                for (charIndex in whitelisted.indices) {
                    filtered[charIndex + offset] = whitelisted[charIndex]
                }
            }
        }
        replaceUppercases(filtered, trimmed.toCharArray())
        formatUppercases(filtered)
        return String(filtered).trim()
    }

    private fun read(bad: Packet, domain: Packet, fragments: Packet, tld: Packet) {
        readBadWords(bad)
        readDomains(domain)
        this.fragments = readFragments(fragments)
        readTld(tld)
    }

    private fun readTld(packet: Packet) {
        val count = packet.g4()
        tldTypes = IntArray(count)
        tlds = Array(count) { index ->
            tldTypes[index] = packet.g1()
            readLenBytes(packet)
        }
    }

    private fun readBadWords(packet: Packet) {
        val count = packet.g4()
        badCombinations = Array(count) { null }
        badWords = Array(count) { index ->
            val word = readLenBytes(packet)
            val comboCount = packet.g1()
            if (comboCount > 0) {
                badCombinations[index] = IntArray(comboCount * 2) { packet.g1b() }
            }
            word
        }
    }

    private fun readDomains(packet: Packet) {
        val count = packet.g4()
        domains = Array(count) { readLenBytes(packet) }
    }

    private fun readFragments(packet: Packet): IntArray {
        val count = packet.g4()
        return IntArray(count) { packet.g2() }
    }

    private fun readLenBytes(packet: Packet): IntArray {
        val len = packet.g1()
        return IntArray(len) { packet.g1() }
    }

    private fun filterTlds(chars: CharArray) {
        val period = chars.copyOf()
        val slash = chars.copyOf()
        filterBadCombinations(null, period, PERIOD)
        filterBadCombinations(null, slash, SLASH)
        for (index in tlds.indices) {
            filterTld(slash, tldTypes[index], chars, tlds[index], period)
        }
    }

    private fun filterBadWords(chars: CharArray) {
        for (comboIndex in 0 until 2) {
            for (index in badWords.indices.reversed()) {
                filterBadCombinations(badCombinations[index], chars, badWords[index])
            }
        }
    }

    private fun filterDomains(chars: CharArray) {
        val ampersat = chars.copyOf()
        val period = chars.copyOf()
        filterBadCombinations(null, ampersat, AMPERSAT)
        filterBadCombinations(null, period, PERIOD)
        for (index in domains.indices.reversed()) {
            filterDomain(period, ampersat, domains[index], chars)
        }
    }

    private fun filterFragments(chars: CharArray) {
        var currentIndex = 0
        var count = 0
        var startIndex = 0
        while (true) {
            val numberIndex = indexOfNumber(chars, currentIndex)
            if (numberIndex == -1) {
                return
            }

            var isSymbolOrNotLowercaseAlpha = false
            var index = currentIndex
            while (index >= 0 && index < numberIndex && !isSymbolOrNotLowercaseAlpha) {
                if (!isSymbol(chars[index]) && !isNotLowercaseAlpha(chars[index])) {
                    isSymbolOrNotLowercaseAlpha = true
                }
                index++
            }

            if (isSymbolOrNotLowercaseAlpha) {
                count = 0
            }

            if (count == 0) {
                startIndex = numberIndex
            }

            currentIndex = indexOfNonNumber(numberIndex, chars)

            var value = 0
            for (i in numberIndex until currentIndex) {
                value = value * 10 + chars[i].code - 48
            }

            if (value <= 255 && currentIndex - numberIndex <= 8) {
                count++
            } else {
                count = 0
            }

            if (count == 4) {
                maskChars(startIndex, currentIndex, chars)
                count = 0
            }
        }
    }

    private fun isBadFragment(chars: CharArray): Boolean {
        if (isNumericalChars(chars)) {
            return true
        }

        val value = getInteger(chars)
        val fragments = this.fragments
        val fragmentsLength = fragments.size

        if (fragmentsLength == 0) {
            return false
        }
        if (value == fragments[0] || value == fragments[fragmentsLength - 1]) {
            return true
        }

        var start = 0
        var end = fragmentsLength - 1

        while (start <= end) {
            val mid = (start + end) / 2
            if (value == fragments[mid]) {
                return true
            } else if (value < fragments[mid]) {
                end = mid - 1
            } else {
                start = mid + 1
            }
        }
        return false
    }

    private fun getInteger(chars: CharArray): Int {
        if (chars.size > 6) {
            return 0
        }
        var value = 0
        for (index in chars.indices) {
            val c = chars[chars.size - index - 1]
            if (isLowercaseAlpha(c)) {
                value = value * 38 + c.code + 1 - 'a'.code
            } else if (c == '\'') {
                value = value * 38 + 27
            } else if (isNumerical(c)) {
                value = value * 38 + c.code + 28 - '0'.code
            } else if (c != '\u0000') {
                return 0
            }
        }
        return value
    }

    private fun indexOfNumber(chars: CharArray, offset: Int): Int {
        var index = offset
        while (index < chars.size && index >= 0) {
            if (isNumerical(chars[index])) {
                return index
            }
            index++
        }
        return -1
    }

    private fun indexOfNonNumber(offset: Int, chars: CharArray): Int {
        var index = offset
        while (index < chars.size && index >= 0) {
            if (!isNumerical(chars[index])) {
                return index
            }
            index++
        }
        return chars.size
    }

    private fun getEmulatedDomainCharLen(nextChar: Char, domainChar: Char, currentChar: Char): Int {
        if (domainChar == currentChar) return 1
        if (domainChar == 'o' && currentChar == '0') return 1
        if (domainChar == 'o' && currentChar == '(' && nextChar == ')') return 2
        if (domainChar == 'c' && (currentChar == '(' || currentChar == '<' || currentChar == '[')) return 1
        if (domainChar == 'e' && currentChar == '€') return 1
        if (domainChar == 's' && currentChar == '$') return 1
        if (domainChar == 'l' && currentChar == 'i') return 1
        return 0
    }

    private class MatchResult(val matched: Boolean, val currentIndex: Int, val step: Int)

    private fun filterDomain(period: CharArray, ampersat: CharArray, domain: IntArray, chars: CharArray) {
        val domainLength = domain.size
        val charsLength = chars.size
        var index = 0
        while (index <= charsLength - domainLength) {
            val matchStart = index
            val result = findMatchingDomain(matchStart, domain, chars)
            index += result.step
            if (!result.matched) {
                continue
            }
            val ampersatStatus = prefixSymbolStatus(matchStart, chars, 3, ampersat, charArrayOf('@'))
            val periodStatus = suffixSymbolStatus(result.currentIndex - 1, chars, 3, period, charArrayOf('.', ','))
            val shouldFilter = ampersatStatus > 2 || periodStatus > 2
            if (!shouldFilter) {
                continue
            }
            maskChars(matchStart, result.currentIndex, chars)
        }
    }

    private fun findMatchingDomain(startIndex: Int, domain: IntArray, chars: CharArray): MatchResult {
        val domainLength = domain.size
        var currentIndex = startIndex
        var domainIndex = 0
        var step = 1

        while (currentIndex < chars.size) {
            val currentChar = chars[currentIndex]
            val nextChar = if (currentIndex + 1 < chars.size) chars[currentIndex + 1] else '\u0000'
            var currentLength = 0

            if (domainIndex < domainLength && getEmulatedDomainCharLen(nextChar, domain[domainIndex].toChar(), currentChar).also { currentLength = it } > 0) {
                currentIndex += currentLength
                domainIndex++
            } else {
                if (domainIndex == 0) break
                val previousLength = getEmulatedDomainCharLen(nextChar, domain[domainIndex - 1].toChar(), currentChar)

                if (previousLength > 0) {
                    currentIndex += previousLength
                    if (domainIndex == 1) step++
                } else {
                    if (domainIndex >= domainLength || !isSymbol(currentChar)) break
                    currentIndex++
                }
            }
        }

        return MatchResult(domainIndex >= domainLength, currentIndex, step)
    }

    private class BadMatchResult(val currentIndex: Int, val badIndex: Int, val hasSymbol: Boolean, val hasNumber: Boolean, val hasDigit: Boolean, val step: Int)

    private fun filterBadCombinations(combos: IntArray?, chars: CharArray, bads: IntArray) {
        if (bads.size > chars.size) {
            return
        }
        var startIndex = 0
        var step: Int
        while (startIndex <= chars.size - bads.size) {
            val currentIndex: Int
            val badIndex: Int
            val hasSymbol: Boolean
            val hasNumber: Boolean
            val hasDigit: Boolean
            val matchStart = startIndex
            run {
                val r = processBadCharacters(chars, bads, startIndex)
                currentIndex = r.currentIndex
                badIndex = r.badIndex
                hasSymbol = r.hasSymbol
                hasNumber = r.hasNumber
                hasDigit = r.hasDigit
                step = r.step
            }
            var currentChar: Char
            var nextChar: Char
            if (!(badIndex >= bads.size && (!hasNumber || !hasDigit))) {
                startIndex += step
                continue
            }
            var shouldFilter = true
            if (hasSymbol) {
                var isBeforeSymbol = false
                var isAfterSymbol = false
                if (matchStart - 1 < 0 || (isSymbol(chars[matchStart - 1]) && chars[matchStart - 1] != '\'')) {
                    isBeforeSymbol = true
                }
                if (currentIndex >= chars.size || (isSymbol(chars[currentIndex]) && chars[currentIndex] != '\'')) {
                    isAfterSymbol = true
                }
                if (!isBeforeSymbol || !isAfterSymbol) {
                    var isSubstringValid = false
                    var localIndex = matchStart - 2
                    if (isBeforeSymbol) {
                        localIndex = matchStart
                    }
                    while (!isSubstringValid && localIndex < currentIndex) {
                        if (localIndex >= 0 && (!isSymbol(chars[localIndex]) || chars[localIndex] == '\'')) {
                            val localSubString = CharArray(3)
                            var localSubStringIndex = 0
                            while (localSubStringIndex < 3 && localIndex + localSubStringIndex < chars.size &&
                                (!isSymbol(chars[localIndex + localSubStringIndex]) || chars[localIndex + localSubStringIndex] == '\'')
                            ) {
                                localSubString[localSubStringIndex] = chars[localIndex + localSubStringIndex]
                                localSubStringIndex++
                            }
                            var isSubStringValidCondition = true
                            if (localSubStringIndex == 0) {
                                isSubStringValidCondition = false
                            }
                            if (localSubStringIndex < 3 && localIndex - 1 >= 0 &&
                                (!isSymbol(chars[localIndex - 1]) || chars[localIndex - 1] == '\'')
                            ) {
                                isSubStringValidCondition = false
                            }
                            if (isSubStringValidCondition && !isBadFragment(localSubString.copyOfRange(0, localSubStringIndex))) {
                                isSubstringValid = true
                            }
                        }
                        localIndex++
                    }
                    if (!isSubstringValid) {
                        shouldFilter = false
                    }
                }
                currentChar = ' '
                nextChar = ' '
            } else {
                currentChar = ' '
                if (matchStart - 1 >= 0) {
                    currentChar = chars[matchStart - 1]
                }
                nextChar = ' '
                if (currentIndex < chars.size) {
                    nextChar = chars[currentIndex]
                }
                val current = getIndex(currentChar)
                val next = getIndex(nextChar)
                if (combos != null && comboMatches(current, combos, next)) {
                    shouldFilter = false
                }
            }
            if (!shouldFilter) {
                startIndex += step
                continue
            }
            var numeralCount = 0
            var alphaCount = 0
            var lastAlphaIndex = -1
            for (index in matchStart until currentIndex) {
                if (isNumerical(chars[index])) {
                    numeralCount++
                } else if (isAlpha(chars[index])) {
                    alphaCount++
                    lastAlphaIndex = index
                }
            }
            if (lastAlphaIndex > -1) {
                numeralCount -= currentIndex - lastAlphaIndex - 1
            }
            if (numeralCount <= alphaCount) {
                maskChars(matchStart, currentIndex, chars)
            } else {
                step = 1
            }
            startIndex += step
        }
    }

    private fun processBadCharacters(chars: CharArray, bads: IntArray, startIndex: Int): BadMatchResult {
        var index = startIndex
        var step = 1
        var badIndex = 0
        var count = 0
        var hasSymbol = false
        var hasNumber = false
        var hasDigit = false

        while (index < chars.size && !(hasNumber && hasDigit)) {
            val currentChar = chars[index]
            val nextChar = if (index + 1 < chars.size) chars[index + 1] else '\u0000'
            var currentLength = 0

            if (badIndex < bads.size && getEmulatedBadCharLen(nextChar, bads[badIndex].toChar(), currentChar).also { currentLength = it } > 0) {
                if (currentLength == 1 && isNumerical(currentChar)) {
                    hasNumber = true
                }
                if (currentLength == 2 && (isNumerical(currentChar) || isNumerical(nextChar))) {
                    hasNumber = true
                }
                index += currentLength
                badIndex++
            } else {
                if (badIndex == 0) {
                    break
                }
                var previousLength: Int
                if (getEmulatedBadCharLen(nextChar, bads[badIndex - 1].toChar(), currentChar).also { previousLength = it } > 0) {
                    index += previousLength
                    if (badIndex == 1) {
                        step++
                    }
                } else {
                    if (badIndex >= bads.size || !isNotLowercaseAlpha(currentChar)) {
                        break
                    }
                    if (isSymbol(currentChar) && currentChar != '\'') {
                        hasSymbol = true
                    }
                    if (isNumerical(currentChar)) {
                        hasDigit = true
                    }
                    index++
                    count++
                    if (count * 100 / (index - startIndex) > 90) {
                        break
                    }
                }
            }
        }
        return BadMatchResult(index, badIndex, hasSymbol, hasNumber, hasDigit, step)
    }

    @Suppress("CyclomaticComplexMethod", "ComplexMethod", "LongMethod")
    private fun getEmulatedBadCharLen(nextChar: Char, badChar: Char, currentChar: Char): Int {
        if (badChar == currentChar) return 1
        if (badChar in 'a'..'m') {
            when (badChar) {
                'a' ->
                    if (currentChar != '4' && currentChar != '@' && currentChar != '^') {
                        if (currentChar == '/' && nextChar == '\\') return 2
                        return 0
                    } else {
                        return 1
                    }
                'b' ->
                    if (currentChar != '6' && currentChar != '8') {
                        if ((currentChar == '1' && nextChar == '3') || (currentChar == 'i' && nextChar == '3')) return 2
                        return 0
                    } else {
                        return 1
                    }
                'c' -> if (currentChar != '(' && currentChar != '<' && currentChar != '{' && currentChar != '[') return 0 else return 1
                'd' ->
                    if ((currentChar == '[' && nextChar == ')') || (currentChar == 'i' && nextChar == ')')) {
                        return 2
                    } else {
                        return 0
                    }
                'e' -> if (currentChar != '3' && currentChar != '€') return 0 else return 1
                'f' -> {
                    if (currentChar == 'p' && nextChar == 'h') return 2
                    if (currentChar == '£') return 1
                    return 0
                }
                'g' -> if (currentChar != '9' && currentChar != '6' && currentChar != 'q') return 0 else return 1
                'h' -> return if (currentChar == '#') 1 else 0
                'i' ->
                    if (currentChar != 'y' && currentChar != 'l' && currentChar != 'j' && currentChar != '1' &&
                        currentChar != '!' && currentChar != ':' && currentChar != ';' && currentChar != '|'
                    ) {
                        return 0
                    } else {
                        return 1
                    }
                'j' -> return 0
                'k' -> return 0
                'l' -> if (currentChar != '1' && currentChar != '|' && currentChar != 'i') return 0 else return 1
                else -> return 0 // 'm'
            }
        }
        if (badChar in 'n'..'z') {
            when (badChar) {
                'n' -> return 0
                'o' ->
                    if (currentChar != '0' && currentChar != '*') {
                        if ((currentChar != '(' || nextChar != ')') && (currentChar != '[' || nextChar != ']') &&
                            (currentChar != '{' || nextChar != '}') && (currentChar != '<' || nextChar != '>')
                        ) {
                            return 0
                        }
                        return 2
                    } else {
                        return 1
                    }
                'p' -> return 0
                'q' -> return 0
                'r' -> return 0
                's' -> if (currentChar != '5' && currentChar != 'z' && currentChar != '$' && currentChar != '2') return 0 else return 1
                't' -> if (currentChar != '7' && currentChar != '+') return 0 else return 1
                'u' -> {
                    if (currentChar == 'v') return 1
                    if ((currentChar != '\\' || nextChar != '/') && (currentChar != '\\' || nextChar != '|') && (currentChar != '|' || nextChar != '/')) {
                        return 0
                    }
                    return 2
                }
                'v' ->
                    if ((currentChar != '\\' || nextChar != '/') && (currentChar != '\\' || nextChar != '|') && (currentChar != '|' || nextChar != '/')) {
                        return 0
                    } else {
                        return 2
                    }
                'w' -> return if (currentChar == 'v' && nextChar == 'v') 2 else 0
                'x' ->
                    if ((currentChar != ')' || nextChar != '(') && (currentChar != '}' || nextChar != '{') &&
                        (currentChar != ']' || nextChar != '[') && (currentChar != '>' || nextChar != '<')
                    ) {
                        return 0
                    } else {
                        return 2
                    }
                'y' -> return 0
                else -> return 0 // 'z'
            }
        }
        if (badChar in '0'..'9') {
            if (badChar == '0') {
                if (currentChar == 'o' || currentChar == 'O') {
                    return 1
                } else if ((currentChar != '(' || nextChar != ')') && (currentChar != '{' || nextChar != '}') && (currentChar != '[' || nextChar != ']')) {
                    return 0
                } else {
                    return 2
                }
            } else if (badChar == '1') {
                return if (currentChar == 'l') 1 else 0
            } else {
                return 0
            }
        } else if (badChar == ',') {
            return if (currentChar == '.') 1 else 0
        } else if (badChar == '.') {
            return if (currentChar == ',') 1 else 0
        } else if (badChar == '!') {
            return if (currentChar == 'i') 1 else 0
        }
        return 0
    }

    private fun comboMatches(currentIndex: Int, combos: IntArray, nextIndex: Int): Boolean {
        val pairCount = combos.size / 2
        var start = 0
        var end = pairCount - 1

        while (start <= end) {
            val mid = (start + end) / 2
            if (combos[mid * 2] == currentIndex && combos[mid * 2 + 1] == nextIndex) {
                return true
            } else if (currentIndex < combos[mid * 2] || (currentIndex == combos[mid * 2] && nextIndex < combos[mid * 2 + 1])) {
                end = mid - 1
            } else {
                start = mid + 1
            }
        }
        return false
    }

    private fun getIndex(char: Char): Int {
        return when {
            isLowercaseAlpha(char) -> char.code + 1 - 'a'.code
            char == '\'' -> 28
            isNumerical(char) -> char.code + 29 - '0'.code
            else -> 27
        }
    }

    private class TldMatchResult(val currentIndex: Int, val tldIndex: Int, val step: Int)

    private fun filterTld(slash: CharArray, tldType: Int, chars: CharArray, tld: IntArray, period: CharArray) {
        if (tld.size > chars.size) {
            return
        }
        var index = 0
        var step: Int
        while (index <= chars.size - tld.size) {
            val result = processTlds(chars, tld, index)
            step = result.step
            if (result.tldIndex >= tld.size) filterTldMatched(index, result.currentIndex, tldType, chars, slash, period)
            index += step
        }
    }

    private fun filterTldMatched(index: Int, matchEnd: Int, tldType: Int, chars: CharArray, slash: CharArray, period: CharArray) {
        run {
            var shouldFilter = false
            val periodFilterStatus = prefixSymbolStatus(index, chars, 3, period, charArrayOf(',', '.'))
            val slashFilterStatus = suffixSymbolStatus(matchEnd - 1, chars, 5, slash, charArrayOf('\\', '/'))
            if (tldType == 1 && periodFilterStatus > 0 && slashFilterStatus > 0) {
                shouldFilter = true
            }
            if (tldType == 2 && ((periodFilterStatus > 2 && slashFilterStatus > 0) || (periodFilterStatus > 0 && slashFilterStatus > 2))) {
                shouldFilter = true
            }
            if (tldType == 3 && periodFilterStatus > 0 && slashFilterStatus > 2) {
                shouldFilter = true
            }
            if (!shouldFilter) {
                return
            }
            var startFilterIndex = index
            var endFilterIndex = matchEnd - 1
            var foundPeriod: Boolean
            var periodIndex: Int
            if (periodFilterStatus > 2) {
                if (periodFilterStatus == 4) {
                    foundPeriod = false
                    periodIndex = index - 1
                    while (periodIndex >= 0) {
                        if (foundPeriod) {
                            if (period[periodIndex] != '*') {
                                break
                            }
                            startFilterIndex = periodIndex
                        } else if (period[periodIndex] == '*') {
                            startFilterIndex = periodIndex
                            foundPeriod = true
                        }
                        periodIndex--
                    }
                }
                foundPeriod = false
                periodIndex = startFilterIndex - 1
                while (periodIndex >= 0) {
                    if (foundPeriod) {
                        if (isSymbol(chars[periodIndex])) {
                            break
                        }
                        startFilterIndex = periodIndex
                    } else if (!isSymbol(chars[periodIndex])) {
                        foundPeriod = true
                        startFilterIndex = periodIndex
                    }
                    periodIndex--
                }
            }
            if (slashFilterStatus > 2) {
                if (slashFilterStatus == 4) {
                    foundPeriod = false
                    periodIndex = endFilterIndex + 1
                    while (periodIndex < chars.size) {
                        if (foundPeriod) {
                            if (slash[periodIndex] != '*') {
                                break
                            }
                            endFilterIndex = periodIndex
                        } else if (slash[periodIndex] == '*') {
                            endFilterIndex = periodIndex
                            foundPeriod = true
                        }
                        periodIndex++
                    }
                }
                foundPeriod = false
                periodIndex = endFilterIndex + 1
                while (periodIndex < chars.size) {
                    if (foundPeriod) {
                        if (isSymbol(chars[periodIndex])) {
                            break
                        }
                        endFilterIndex = periodIndex
                    } else if (!isSymbol(chars[periodIndex])) {
                        foundPeriod = true
                        endFilterIndex = periodIndex
                    }
                    periodIndex++
                }
            }
            maskChars(startFilterIndex, endFilterIndex + 1, chars)
        }
    }

    private fun processTlds(chars: CharArray, tld: IntArray, startIndex: Int): TldMatchResult {
        var currentIndex = startIndex
        var tldIndex = 0
        var step = 1
        while (currentIndex < chars.size) {
            val currentChar = chars[currentIndex]
            val nextChar = if (currentIndex + 1 < chars.size) chars[currentIndex + 1] else '\u0000'
            var currentLength = 0

            if (tldIndex < tld.size && getEmulatedDomainCharLen(nextChar, tld[tldIndex].toChar(), currentChar).also { currentLength = it } > 0) {
                currentIndex += currentLength
                tldIndex++
            } else {
                if (tldIndex == 0) {
                    break
                }
                var previousLength: Int
                if (getEmulatedDomainCharLen(nextChar, tld[tldIndex - 1].toChar(), currentChar).also { previousLength = it } > 0) {
                    currentIndex += previousLength
                    if (tldIndex == 1) {
                        step++
                    }
                } else {
                    if (tldIndex >= tld.size || !isSymbol(currentChar)) {
                        break
                    }
                    currentIndex++
                }
            }
        }
        return TldMatchResult(currentIndex, tldIndex, step)
    }

    private fun isSymbol(char: Char): Boolean = !isAlpha(char) && !isNumerical(char)

    private fun isNotLowercaseAlpha(char: Char): Boolean =
        if (isLowercaseAlpha(char)) char == 'v' || char == 'x' || char == 'j' || char == 'q' || char == 'z' else true

    private fun isAlpha(char: Char): Boolean = isLowercaseAlpha(char) || isUppercaseAlpha(char)

    private fun isNumerical(char: Char): Boolean = char in '0'..'9'

    private fun isLowercaseAlpha(char: Char): Boolean = char in 'a'..'z'

    private fun isUppercaseAlpha(char: Char): Boolean = char in 'A'..'Z'

    private fun isNumericalChars(chars: CharArray): Boolean {
        for (c in chars) {
            if (!isNumerical(c) && c != '\u0000') {
                return false
            }
        }
        return true
    }

    private fun maskChars(offset: Int, length: Int, chars: CharArray) {
        var index = offset
        while (index < length) {
            chars[index] = '*'
            index++
        }
    }

    private fun maskedCountBackwards(chars: CharArray, offset: Int): Int {
        var count = 0
        var index = offset - 1
        while (index >= 0 && isSymbol(chars[index])) {
            if (chars[index] == '*') {
                count++
            }
            index--
        }
        return count
    }

    private fun maskedCountForwards(chars: CharArray, offset: Int): Int {
        var count = 0
        var index = offset + 1
        while (index < chars.size && isSymbol(chars[index])) {
            if (chars[index] == '*') {
                count++
            }
            index++
        }
        return count
    }

    private fun maskedCharsStatus(chars: CharArray, filtered: CharArray, offset: Int, length: Int, prefix: Boolean): Int {
        val count = if (prefix) maskedCountBackwards(filtered, offset) else maskedCountForwards(filtered, offset)
        if (count >= length) {
            return 4
        } else if (isSymbol(chars[if (prefix) offset - 1 else offset + 1])) {
            return 1
        }
        return 0
    }

    private fun prefixSymbolStatus(offset: Int, chars: CharArray, length: Int, symbolChars: CharArray, symbols: CharArray): Int {
        if (offset == 0) {
            return 2
        }
        var index = offset - 1
        while (index >= 0 && isSymbol(chars[index])) {
            if (symbols.contains(chars[index])) {
                return 3
            }
            index--
        }
        return maskedCharsStatus(chars, symbolChars, offset, length, true)
    }

    private fun suffixSymbolStatus(offset: Int, chars: CharArray, length: Int, symbolChars: CharArray, symbols: CharArray): Int {
        if (offset + 1 == chars.size) {
            return 2
        }
        var index = offset + 1
        while (index < chars.size && isSymbol(chars[index])) {
            if (symbols.contains(chars[index])) {
                return 3
            }
            index++
        }
        return maskedCharsStatus(chars, symbolChars, offset, length, false)
    }

    private fun format(chars: CharArray) {
        var pos = 0
        for (index in chars.indices) {
            chars[pos] = if (isCharacterAllowed(chars[index])) chars[index] else ' '
            if (pos == 0 || chars[pos] != ' ' || chars[pos - 1] != ' ') {
                pos++
            }
        }
        for (index in pos until chars.size) {
            chars[index] = ' '
        }
    }

    private fun isCharacterAllowed(char: Char): Boolean {
        return char.code in 32..0x7F || char == '\n' || char == '\t' || char == '£' || char == '€'
    }

    private fun replaceUppercases(chars: CharArray, comparison: CharArray) {
        for (index in comparison.indices) {
            if (chars[index] != '*' && isUppercaseAlpha(comparison[index])) {
                chars[index] = comparison[index]
            }
        }
    }

    private fun formatUppercases(chars: CharArray) {
        var flagged = true
        for (index in chars.indices) {
            val char = chars[index]
            if (!isAlpha(char)) {
                flagged = true
            } else if (flagged) {
                if (isLowercaseAlpha(char)) {
                    flagged = false
                }
            } else if (isUppercaseAlpha(char)) {
                chars[index] = (char.code + 'a'.code - 65).toChar()
            }
        }
    }
}
