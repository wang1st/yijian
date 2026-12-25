/*
 * Copyright (C) 2026 The yijian Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.patrickgold.florisboard.yijian.core.pinyin

/**
 * Standard Chinese 9-key (T9) keypad mapping:
 * 2=ABC, 3=DEF, 4=GHI, 5=JKL, 6=MNO, 7=PQRS, 8=TUV, 9=WXYZ, 1=' (syllable separator).
 */
object T9KeyMap {
    const val SEPARATOR: Char = '\''

    private val CHAR_TO_DIGIT = CharArray(128).apply {
        fun bind(digit: Char, letters: String) {
            for (c in letters) {
                this[c.code] = digit
                this[c.uppercaseChar().code] = digit
            }
        }
        bind('2', "abc")
        bind('3', "def")
        bind('4', "ghi")
        bind('5', "jkl")
        bind('6', "mno")
        bind('7', "pqrs")
        bind('8', "tuv")
        bind('9', "wxyz")
    }

    private val DIGIT_TO_LETTERS = arrayOf(
        "",     // 0
        "",     // 1 (separator)
        "abc",  // 2
        "def",  // 3
        "ghi",  // 4
        "jkl",  // 5
        "mno",  // 6
        "pqrs", // 7
        "tuv",  // 8
        "wxyz", // 9
    )

    fun isT9Digit(ch: Char): Boolean = ch in '2'..'9'

    fun charToDigit(ch: Char): Char {
        val code = ch.code
        if (code in 0 until 128) {
            val d = CHAR_TO_DIGIT[code]
            if (d != '\u0000') return d
        }
        return '\u0000'
    }

    fun lettersForDigit(digit: Char): String {
        val idx = digit - '0'
        return if (idx in DIGIT_TO_LETTERS.indices) DIGIT_TO_LETTERS[idx] else ""
    }

    /** Converts a pinyin string (ignoring apostrophes) to its compact T9 digit sequence. */
    fun pinyinToDigits(pinyin: String): String {
        val sb = StringBuilder(pinyin.length)
        for (i in pinyin.indices) {
            val d = charToDigit(pinyin[i])
            if (d != '\u0000') sb.append(d)
        }
        return sb.toString()
    }

    /** Converts an apostrophe-separated pinyin string like `ni'hao` to `64'426`. */
    fun syllablePinyinToDigitsWithSep(syllablePinyin: String): String {
        val sb = StringBuilder(syllablePinyin.length)
        for (i in syllablePinyin.indices) {
            val ch = syllablePinyin[i]
            if (ch == SEPARATOR) {
                sb.append(SEPARATOR)
            } else {
                val d = charToDigit(ch)
                if (d != '\u0000') sb.append(d)
            }
        }
        return sb.toString()
    }

    /** Returns true if every letter in [pinyin] matches the corresponding digit in [digits]. */
    fun matchesDigits(pinyin: String, digits: String): Boolean {
        if (pinyin.length != digits.length) return false
        for (i in pinyin.indices) {
            if (charToDigit(pinyin[i]) != digits[i]) return false
        }
        return true
    }

    private val ADJACENT_DIGITS = arrayOf(
        "",      // 0
        "",      // 1
        "35",    // 2 (adjacent: 3, 5)
        "26",    // 3 (adjacent: 2, 6)
        "57",    // 4 (adjacent: 5, 7)
        "2468",  // 5 (adjacent: 2, 4, 6, 8)
        "359",   // 6 (adjacent: 3, 5, 9)
        "48",    // 7 (adjacent: 4, 8)
        "579",   // 8 (adjacent: 5, 7, 9)
        "68",    // 9 (adjacent: 6, 8)
    )

    /** Returns physically adjacent T9 letter-keys (`'2'..'9'`) on the 3×3 keypad for typo recovery. */
    fun adjacentDigits(digit: Char): String {
        val idx = digit - '0'
        return if (idx in ADJACENT_DIGITS.indices) ADJACENT_DIGITS[idx] else ""
    }
}
