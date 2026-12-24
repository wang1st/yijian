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
 * Configuration for Chinese fuzzy pinyin (模糊拼音) matching, mirroring Doubao and Sogou IMEs.
 *
 * When [enabled] is false, no fuzzy expansion is applied regardless of individual flags.
 */
data class FuzzyPinyinConfig(
    val enabled: Boolean = false,
    // Initial (声母) fuzzy rules
    val zZh: Boolean = true,
    val cCh: Boolean = true,
    val sSh: Boolean = true,
    val nL: Boolean = false,
    val fH: Boolean = false,
    val lR: Boolean = false,
    // Final (韵母) fuzzy rules
    val anAng: Boolean = true,
    val enEng: Boolean = true,
    val inIng: Boolean = true,
    val ianIang: Boolean = false,
    val uanUang: Boolean = false,
) {
    /** True when fuzzy pinyin is enabled and at least one rule is active. */
    val isActive: Boolean
        get() = enabled && (
            zZh || cCh || sSh || nL || fH || lR ||
                anAng || enEng || inIng || ianIang || uanUang
            )

    /**
     * Expands a single Mandarin syllable [syl] into all valid fuzzy-equivalent syllables present
     * in [validSyllables]. The original [syl] is always returned first if valid.
     */
    fun expandSyllable(syl: String, validSyllables: Set<String>): List<String> {
        if (!isActive || syl.isEmpty()) {
            return if (syl in validSyllables) listOf(syl) else emptyList()
        }

        val (initial, finalPart) = splitInitialFinal(syl)

        val initialVariants = ArrayList<String>(3)
        initialVariants.add(initial)
        if (zZh) {
            if (initial == "z") initialVariants.add("zh")
            else if (initial == "zh") initialVariants.add("z")
        }
        if (cCh) {
            if (initial == "c") initialVariants.add("ch")
            else if (initial == "ch") initialVariants.add("c")
        }
        if (sSh) {
            if (initial == "s") initialVariants.add("sh")
            else if (initial == "sh") initialVariants.add("s")
        }
        if (nL) {
            if (initial == "n") initialVariants.add("l")
            else if (initial == "l") initialVariants.add("n")
        }
        if (fH) {
            if (initial == "f") initialVariants.add("h")
            else if (initial == "h") initialVariants.add("f")
        }
        if (lR) {
            if (initial == "l") initialVariants.add("r")
            else if (initial == "r") initialVariants.add("l")
        }

        val finalVariants = ArrayList<String>(2)
        finalVariants.add(finalPart)
        when (finalPart) {
            "an" -> if (anAng) finalVariants.add("ang")
            "ang" -> if (anAng) finalVariants.add("an")
            "en" -> if (enEng) finalVariants.add("eng")
            "eng" -> if (enEng) finalVariants.add("en")
            "in" -> if (inIng) finalVariants.add("ing")
            "ing" -> if (inIng) finalVariants.add("in")
            "ian" -> if (ianIang) finalVariants.add("iang")
            "iang" -> if (ianIang) finalVariants.add("ian")
            "uan" -> if (uanUang) finalVariants.add("uang")
            "uang" -> if (uanUang) finalVariants.add("uan")
        }

        val result = ArrayList<String>(initialVariants.size * finalVariants.size)
        for (ini in initialVariants) {
            for (fin in finalVariants) {
                val candidate = ini + fin
                if (candidate in validSyllables && candidate !in result) {
                    result.add(candidate)
                }
            }
        }
        return result
    }

    /**
     * Expands a 1-letter initial (used for jianpin / initials matching) under enabled initial rules.
     */
    fun expandInitialChar(ch: Char): List<Char> {
        if (!isActive) return listOf(ch)
        val out = ArrayList<Char>(3)
        out.add(ch)
        if (nL) {
            if (ch == 'n') out.add('l')
            else if (ch == 'l') out.add('n')
        }
        if (fH) {
            if (ch == 'f') out.add('h')
            else if (ch == 'h') out.add('f')
        }
        if (lR) {
            if (ch == 'l') out.add('r')
            else if (ch == 'r') out.add('l')
        }
        return out
    }

    companion object {
        val Disabled = FuzzyPinyinConfig(enabled = false)

        val AllEnabled = FuzzyPinyinConfig(
            enabled = true,
            zZh = true,
            cCh = true,
            sSh = true,
            nL = true,
            fH = true,
            lR = true,
            anAng = true,
            enEng = true,
            inIng = true,
            ianIang = true,
            uanUang = true,
        )

        private fun splitInitialFinal(syl: String): Pair<String, String> {
            if (syl.startsWith("zh") || syl.startsWith("ch") || syl.startsWith("sh")) {
                return syl.substring(0, 2) to syl.substring(2)
            }
            val first = syl[0]
            return if (first in "bpmfdtnlgkhjqxrzcsyw") {
                syl.substring(0, 1) to syl.substring(1)
            } else {
                "" to syl
            }
        }
    }
}
