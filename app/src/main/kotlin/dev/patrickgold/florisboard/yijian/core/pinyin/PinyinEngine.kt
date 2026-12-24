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

import android.content.Context
import dev.patrickgold.florisboard.lib.devtools.flogError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ln

/**
 * Rich candidate produced by the T9 / Pinyin engine.
 *
 * @property word Chinese text to commit.
 * @property pinyin Apostrophe-separated syllable pinyin, e.g. `ni'hao` or `wo'jin'tian`.
 * @property consumedDigits Number of pure T9 digits (`2`–`9`) consumed by this candidate.
 *           When smaller than the total typed digits, selecting this candidate performs
 *           progressive (step-by-step) selection and leaves the remaining digits composing.
 * @property isSentence True when assembled by the Viterbi whole-sentence decoder.
 * @property isExactFull True when this candidate matches the entire active digit sequence.
 * @property isPrediction True when this is a contextual next-word prediction (联想词).
 */
data class T9Candidate(
    val word: String,
    val pinyin: String,
    val consumedDigits: Int,
    val isSentence: Boolean = false,
    val isExactFull: Boolean = false,
    val isPrediction: Boolean = false,
)

/**
 * Complete result of a T9 query, powering both the horizontal/grid candidate views and the
 * left-side syllable disambiguation column.
 */
data class T9QueryResult(
    val candidates: List<T9Candidate>,
    val leadingSyllables: List<String>,
    val displayPinyin: String,
    val bestRawLatin: String,
) {
    companion object {
        val Empty = T9QueryResult(
            candidates = emptyList(),
            leadingSyllables = emptyList(),
            displayPinyin = "",
            bestRawLatin = "",
        )
    }
}

/**
 * Pinyin and 9-key (T9) dictionary, Viterbi whole-sentence decoder, fuzzy pinyin expander,
 * and offline next-word predictor.
 *
 * Assets file format (`pinyin_dict.txt`), one entry per line:
 * ```
 * ni'hao,nh,你好,332885
 * ```
 * where the fields are apostrophe-separated syllable pinyin, initials, the word, and frequency.
 * Legacy compact lines without apostrophes are also tolerated gracefully.
 */
class PinyinEngine private constructor(
    private val streamProvider: () -> InputStream,
) {
    constructor(context: Context) : this({ context.assets.open(ASSET_NAME) })

    companion object {
        private const val ASSET_NAME = "pinyin_dict.txt"
        private const val MAX_INITIAL_ENTRIES = 120
        private const val MAX_NEXT_WORDS_PER_KEY = 16
        private const val MAX_DECODE_DIGITS = 60
        private const val MAX_WORD_DIGITS = 28
        private const val BEAM_WIDTH = 8
        private const val LOG_TOTAL_TOKENS = 18.0
        private const val PHRASE_COHESION_BONUS = 1.6
        private const val PREFIX_PENALTY = 2.2
        private const val JIANPIN_PENALTY = 5.4
        private const val FUZZY_SYLLABLE_PENALTY = 1.4

        private val COMMON_FOLLOWUPS = listOf(
            "的", "了", "吗", "呢", "啊", "吧", "是", "在", "我", "你", "他", "也", "都", "就", "不", "很",
        )

        /** Factory for JVM unit tests loading directly from a file or resource stream. */
        fun fromStreamProvider(provider: () -> InputStream): PinyinEngine = PinyinEngine(provider)
    }

    data class Entry(val word: String, val freq: Int)

    data class DictEntry(
        val word: String,
        val syllablePinyin: String,
        val freq: Int,
    )

    private class Index(
        // 26-key full pinyin indices (compact keys only to minimize heap on 580k+ dict)
        val byFullPinyin: Map<String, List<Entry>>,
        val byInitials: Map<String, List<Entry>>,
        val singleChars: List<Entry>,
        val singleByPinyin: Map<String, List<Entry>>,
        // 9-key T9 indices
        val t9ByFullDigits: Map<String, List<DictEntry>>,
        val t9ByInitialDigits: Map<String, List<DictEntry>>,
        val t9SingleByDigits: Map<String, List<DictEntry>>,
        val syllablesByDigits: Map<String, List<String>>,
        val syllablePrefixesByDigits: Map<String, List<String>>,
        val syllableFreqSum: Map<String, Long>,
        // Offline next-word prediction index (prefix -> [(suffix, freq)])
        val nextWordIndex: Map<String, List<Entry>>,
    ) {
        val validSyllables: Set<String> get() = syllableFreqSum.keys

        val sortedKeys: Array<String> by lazy {
            byFullPinyin.keys.sorted().toTypedArray()
        }

        val sortedSingleKeys: Array<String> by lazy {
            singleByPinyin.keys.sorted().toTypedArray()
        }

        val sortedT9FullKeys: Array<String> by lazy {
            t9ByFullDigits.keys.sorted().toTypedArray()
        }

        val sortedT9SingleKeys: Array<String> by lazy {
            t9SingleByDigits.keys.sorted().toTypedArray()
        }
    }

    /** Cached T9 digit-key fuzzy equivalence map for the active [FuzzyPinyinConfig]. */
    private class FuzzyDigitCache(
        val config: FuzzyPinyinConfig,
        /** Single-syllable digit key -> distinct fuzzy-equivalent digit keys (excluding self). */
        val singleDigitAlts: Map<String, List<String>>,
        /** Single-letter digit -> fuzzy-equivalent jianpin digits (excluding self). */
        val initialDigitAlts: Map<Char, List<Char>>,
    )

    private val indexRef = AtomicReference<Index?>(null)
    private val fuzzyCacheRef = AtomicReference<FuzzyDigitCache?>(null)
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    @Volatile
    private var loading = false

    val isReady: Boolean get() = indexRef.get() != null

    /** Loads the dictionary synchronously on the calling thread (mainly for tests). */
    fun loadSync() {
        if (isReady) return
        val built = loadFromStream()
        indexRef.set(built)
        _ready.value = true
    }

    fun preload() {
        if (isReady || loading) return
        loading = true
        Thread({
            try {
                val built = loadFromStream()
                indexRef.set(built)
                _ready.value = true
            } catch (e: Exception) {
                runCatching { flogError { "yijian pinyin: failed to load dictionary: ${e.message}" } }
            } finally {
                loading = false
            }
        }, "yijian-pinyin-load").start()
    }

    private fun getFuzzyCache(config: FuzzyPinyinConfig, index: Index): FuzzyDigitCache? {
        if (!config.isActive) return null
        val cached = fuzzyCacheRef.get()
        if (cached != null && cached.config == config) return cached

        val valid = index.validSyllables
        val singleAlts = HashMap<String, List<String>>(256)
        for ((digitKey, syls) in index.syllablesByDigits) {
            val altDigits = LinkedHashSet<String>()
            for (syl in syls) {
                if (!isStandaloneSyllable(syl, index)) continue
                for (exp in config.expandSyllable(syl, valid)) {
                    val expDigits = T9KeyMap.pinyinToDigits(exp)
                    if (expDigits.isNotEmpty() && expDigits != digitKey) {
                        altDigits.add(expDigits)
                    }
                }
            }
            if (altDigits.isNotEmpty()) {
                singleAlts[digitKey] = altDigits.toList()
            }
        }

        val initAlts = HashMap<Char, List<Char>>(10)
        for (d in '2'..'9') {
            val alts = LinkedHashSet<Char>()
            for (ch in T9KeyMap.lettersForDigit(d)) {
                for (expCh in config.expandInitialChar(ch)) {
                    val expD = T9KeyMap.charToDigit(expCh)
                    if (expD != '\u0000' && expD != d) alts.add(expD)
                }
            }
            if (alts.isNotEmpty()) initAlts[d] = alts.toList()
        }

        val built = FuzzyDigitCache(config, singleAlts, initAlts)
        fuzzyCacheRef.set(built)
        return built
    }

    private fun loadFromStream(): Index {
        val byFull = HashMap<String, MutableList<Entry>>(360_000)
        val byInitialsRaw = HashMap<String, MutableList<Entry>>(60_000)
        val singles = ArrayList<Entry>(24_000)
        val singleByPinyin = HashMap<String, MutableList<Entry>>(512)

        val t9ByFull = HashMap<String, MutableList<DictEntry>>(320_000)
        val t9ByInit = HashMap<String, MutableList<DictEntry>>(16_000)
        val t9Single = HashMap<String, MutableList<DictEntry>>(300)
        val syllableFreqSum = HashMap<String, Long>(512)
        val nextWordRaw = HashMap<String, MutableMap<String, Int>>(40_000)

        streamProvider().bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.isEmpty()) continue
                val c1 = line.indexOf(',')
                if (c1 <= 0) continue
                val c2 = line.indexOf(',', c1 + 1)
                if (c2 <= c1) continue
                val c3 = line.indexOf(',', c2 + 1)
                if (c3 <= c2) continue
                val full = line.substring(0, c1)
                val initials = line.substring(c1 + 1, c2)
                val word = line.substring(c2 + 1, c3)
                val freq = line.substring(c3 + 1).toIntOrNull() ?: continue

                val hasApos = full.indexOf('\'') >= 0
                val isSingle = word.length == 1

                if (isSingle) {
                    val entry = Entry(word, freq)
                    byFull.getOrPut(full) { ArrayList(4) }.add(entry)
                    byInitialsRaw.getOrPut(initials) { ArrayList(4) }.add(entry)
                    singles.add(entry)
                    singleByPinyin.getOrPut(full) { ArrayList(8) }.add(entry)

                    val t9 = T9KeyMap.pinyinToDigits(full)
                    if (t9.isNotEmpty()) {
                        val de = DictEntry(word, full, freq)
                        t9ByFull.getOrPut(t9) { ArrayList(4) }.add(de)
                        t9Single.getOrPut(t9) { ArrayList(8) }.add(de)
                    }
                    syllableFreqSum[full] = (syllableFreqSum[full] ?: 0L) + freq
                } else if (hasApos) {
                    val compact = full.replace("'", "")
                    val entry = Entry(word, freq)
                    byFull.getOrPut(compact) { ArrayList(2) }.add(entry)
                    byInitialsRaw.getOrPut(initials) { ArrayList(4) }.add(entry)

                    val t9Full = T9KeyMap.pinyinToDigits(compact)
                    val de = DictEntry(word, full, freq)
                    if (t9Full.isNotEmpty()) {
                        t9ByFull.getOrPut(t9Full) { ArrayList(3) }.add(de)
                    }
                    val t9Init = T9KeyMap.pinyinToDigits(initials)
                    if (t9Init.isNotEmpty()) {
                        t9ByInit.getOrPut(t9Init) { ArrayList(4) }.add(de)
                    }

                    // Populate offline next-word prediction index from high-frequency phrases.
                    if (freq >= 500 && word.length in 2..4) {
                        val p1 = word.substring(0, 1)
                        val s1 = word.substring(1)
                        val map1 = nextWordRaw.getOrPut(p1) { HashMap(8) }
                        map1[s1] = maxOf(map1[s1] ?: 0, freq)
                        if (word.length >= 3) {
                            val p2 = word.substring(0, 2)
                            val s2 = word.substring(2)
                            val map2 = nextWordRaw.getOrPut(p2) { HashMap(4) }
                            map2[s2] = maxOf(map2[s2] ?: 0, freq)
                        }
                    }
                }
            }
        }

        // Sort 26-key buckets & cap initials buckets to keep RAM lean
        byFull.values.forEach { it.sortByDescending { e -> e.freq } }
        val byInitials = HashMap<String, List<Entry>>(byInitialsRaw.size)
        for ((k, list) in byInitialsRaw) {
            list.sortByDescending { it.freq }
            val dedup = ArrayList<Entry>(minOf(list.size, MAX_INITIAL_ENTRIES))
            val seen = HashSet<String>(MAX_INITIAL_ENTRIES)
            for (e in list) {
                if (seen.add(e.word)) {
                    dedup.add(e)
                    if (dedup.size >= MAX_INITIAL_ENTRIES) break
                }
            }
            byInitials[k] = dedup
        }
        singles.sortByDescending { it.freq }
        singleByPinyin.values.forEach { it.sortByDescending { e -> e.freq } }

        // Sort T9 buckets
        t9ByFull.values.forEach { it.sortByDescending { e -> e.freq } }
        t9Single.values.forEach { it.sortByDescending { e -> e.freq } }
        val t9ByInitTrimmed = HashMap<String, List<DictEntry>>(t9ByInit.size)
        for ((k, list) in t9ByInit) {
            list.sortByDescending { it.freq }
            val dedup = ArrayList<DictEntry>(minOf(list.size, MAX_INITIAL_ENTRIES))
            val seen = HashSet<String>(MAX_INITIAL_ENTRIES)
            for (de in list) {
                if (seen.add(de.word)) {
                    dedup.add(de)
                    if (dedup.size >= MAX_INITIAL_ENTRIES) break
                }
            }
            t9ByInitTrimmed[k] = dedup
        }

        // Build valid syllable & syllable-prefix maps keyed by T9 digits
        val sylByDigitsMut = HashMap<String, MutableList<String>>(300)
        val prefixFreqSum = HashMap<String, Long>(1024)
        for ((syl, totalFreq) in syllableFreqSum) {
            val d = T9KeyMap.pinyinToDigits(syl)
            if (d.isNotEmpty()) {
                sylByDigitsMut.getOrPut(d) { ArrayList(4) }.add(syl)
            }
            for (len in 1..syl.length) {
                val p = syl.substring(0, len)
                prefixFreqSum[p] = (prefixFreqSum[p] ?: 0L) + totalFreq
            }
        }
        val syllablesByDigits = HashMap<String, List<String>>(sylByDigitsMut.size)
        for ((d, list) in sylByDigitsMut) {
            list.sortByDescending { syllableFreqSum[it] ?: 0L }
            syllablesByDigits[d] = list
        }

        val prefixByDigitsMut = HashMap<String, MutableList<String>>(600)
        for (p in prefixFreqSum.keys) {
            val d = T9KeyMap.pinyinToDigits(p)
            if (d.isNotEmpty()) {
                prefixByDigitsMut.getOrPut(d) { ArrayList(4) }.add(p)
            }
        }
        val syllablePrefixesByDigits = HashMap<String, List<String>>(prefixByDigitsMut.size)
        for ((d, list) in prefixByDigitsMut) {
            list.sortByDescending { prefixFreqSum[it] ?: 0L }
            syllablePrefixesByDigits[d] = list
        }

        // Finalize next-word index
        val nextWordIndex = HashMap<String, List<Entry>>(nextWordRaw.size)
        for ((k, map) in nextWordRaw) {
            nextWordIndex[k] = map.entries
                .sortedByDescending { it.value }
                .take(MAX_NEXT_WORDS_PER_KEY)
                .map { Entry(it.key, it.value) }
        }

        runCatching {
            flogError { "yijian pinyin: loaded ${byFull.size} pinyin keys, ${t9ByFull.size} T9 keys" }
        }
        return Index(
            byFullPinyin = byFull,
            byInitials = byInitials,
            singleChars = singles,
            singleByPinyin = singleByPinyin,
            t9ByFullDigits = t9ByFull,
            t9ByInitialDigits = t9ByInitTrimmed,
            t9SingleByDigits = t9Single,
            syllablesByDigits = syllablesByDigits,
            syllablePrefixesByDigits = syllablePrefixesByDigits,
            syllableFreqSum = syllableFreqSum,
            nextWordIndex = nextWordIndex,
        )
    }

    // -------------------------------------------------------------------------
    // 26-key Full Pinyin API (with Fuzzy Pinyin support)
    // -------------------------------------------------------------------------

    /**
     * Returns up to [limit] candidates for a 26-key Latin pinyin query (e.g. `"nihao"`).
     */
    fun query(
        input: String,
        limit: Int = 30,
        fuzzyConfig: FuzzyPinyinConfig = FuzzyPinyinConfig.Disabled,
    ): List<String> {
        if (input.isEmpty()) return emptyList()
        val index = indexRef.get() ?: run {
            preload()
            return emptyList()
        }
        val typed = input.lowercase().trim().replace("'", "")
        if (typed.isEmpty()) return emptyList()

        val exactSingle = LinkedHashMap<String, Int>(32)
        val multi = LinkedHashMap<String, Int>(64)
        val prefixSingle = LinkedHashMap<String, Int>(32)

        fun add(e: Entry, pinyin: String, weightScale: Double = 1.0) {
            val map = when {
                e.word.length == 1 && pinyin == typed -> exactSingle
                e.word.length == 1 -> prefixSingle
                else -> multi
            }
            val eff = (e.freq * weightScale).toInt().coerceAtLeast(1)
            map[e.word] = maxOf(map[e.word] ?: 0, eff)
        }

        fun addAll(entries: List<Entry>?, pinyin: String, weightScale: Double = 1.0) {
            entries ?: return
            for (e in entries) {
                if (exactSingle.size + multi.size + prefixSingle.size >= limit * 4) return
                add(e, pinyin, weightScale)
            }
        }

        addAll(index.byFullPinyin[typed], typed)
        addAll(index.byInitials[typed], typed)

        // Fuzzy pinyin expansion for 26-key input
        if (fuzzyConfig.isActive) {
            val fuzzyVariants = expandLatinFuzzy(typed, fuzzyConfig, index)
            for (variant in fuzzyVariants) {
                addAll(index.byFullPinyin[variant], typed, weightScale = 0.45)
            }
        }

        var i = lowerBound(index.sortedKeys, typed)
        while (i < index.sortedKeys.size && index.sortedKeys[i].startsWith(typed)) {
            val key = index.sortedKeys[i]
            addAll(index.byFullPinyin[key], key)
            if (exactSingle.size + multi.size + prefixSingle.size >= limit * 4) break
            i++
        }
        var j = lowerBound(index.sortedSingleKeys, typed)
        while (j < index.sortedSingleKeys.size && index.sortedSingleKeys[j].startsWith(typed)) {
            val key = index.sortedSingleKeys[j]
            addAll(index.singleByPinyin[key], key)
            j++
        }

        val exactSorted = exactSingle.entries.sortedByDescending { it.value }.map { it.key }
        val multiSorted = multi.entries.sortedByDescending { it.value }.map { it.key }
        val prefixSorted = prefixSingle.entries.sortedByDescending { it.value }.map { it.key }
        return (exactSorted + multiSorted + prefixSorted).take(300)
    }

    /** Segments a 26-key compact pinyin string into syllables and generates fuzzy variants. */
    private fun expandLatinFuzzy(
        compact: String,
        config: FuzzyPinyinConfig,
        index: Index,
    ): List<String> {
        val valid = index.validSyllables
        // Simple greedy + alternate segmentation into valid syllables (up to 4 syllables)
        val segs = ArrayList<List<String>>(4)
        fun dfs(pos: Int, cur: MutableList<String>) {
            if (segs.size >= 4) return
            if (pos == compact.length) {
                segs.add(cur.toList())
                return
            }
            if (cur.size >= 4) return
            val maxLen = minOf(6, compact.length - pos)
            for (len in maxLen downTo 1) {
                val sub = compact.substring(pos, pos + len)
                if (isStandaloneSyllable(sub, index)) {
                    cur.add(sub)
                    dfs(pos + len, cur)
                    cur.removeAt(cur.lastIndex)
                }
            }
        }
        dfs(0, ArrayList())

        val out = LinkedHashSet<String>()
        for (seg in segs) {
            var combos = listOf("")
            for (syl in seg) {
                val alts = config.expandSyllable(syl, valid)
                val next = ArrayList<String>(minOf(24, combos.size * alts.size))
                for (prefix in combos) {
                    for (alt in alts) {
                        next.add(prefix + alt)
                        if (next.size >= 24) break
                    }
                    if (next.size >= 24) break
                }
                combos = next
            }
            for (c in combos) {
                if (c != compact) out.add(c)
            }
        }
        return out.toList()
    }

    /** Candidates for an empty query, useful as a starting row. */
    fun commonCharacters(limit: Int = 20): List<String> {
        val index = indexRef.get() ?: return emptyList()
        return index.singleChars.take(limit).map { it.word }
    }

    // -------------------------------------------------------------------------
    // 9-key T9 Decoding Engine (Doubao / Sogou grade + Fuzzy Pinyin)
    // -------------------------------------------------------------------------

    private data class ParsedT9Input(
        val digits: String,
        val forcedBreaks: BooleanArray,
        val trailingSep: Boolean,
        val effectivePinned: List<String>,
        val pinnedDigitSpans: List<IntRange>,
        val pinnedDigitLen: Int,
    )

    private fun parseT9Input(
        rawDigits: String,
        pinnedSyllables: List<String>,
    ): ParsedT9Input {
        val cleanDigits = StringBuilder(rawDigits.length)
        val breakIndices = ArrayList<Int>(4)
        var trailingSep = false

        for (ch in rawDigits) {
            when {
                T9KeyMap.isT9Digit(ch) -> {
                    if (cleanDigits.length < MAX_DECODE_DIGITS) {
                        cleanDigits.append(ch)
                        trailingSep = false
                    }
                }
                ch == T9KeyMap.SEPARATOR -> {
                    if (cleanDigits.isNotEmpty() && (breakIndices.isEmpty() || breakIndices.last() != cleanDigits.length)) {
                        breakIndices.add(cleanDigits.length)
                        trailingSep = true
                    }
                }
            }
        }
        val digits = cleanDigits.toString()
        val n = digits.length
        val forcedBreaks = BooleanArray(n + 1)
        for (idx in breakIndices) {
            if (idx in 1 until n) {
                forcedBreaks[idx] = true
            }
        }

        val effectivePinned = ArrayList<String>(pinnedSyllables.size)
        val spans = ArrayList<IntRange>(pinnedSyllables.size)
        var offset = 0
        for (rawPin in pinnedSyllables) {
            val pin = rawPin.lowercase()
            if (pin.isEmpty() || offset + pin.length > n) break
            val sub = digits.substring(offset, offset + pin.length)
            if (!T9KeyMap.matchesDigits(pin, sub)) break
            effectivePinned.add(pin)
            spans.add(offset until (offset + pin.length))
            offset += pin.length
        }

        return ParsedT9Input(
            digits = digits,
            forcedBreaks = forcedBreaks,
            trailingSep = trailingSep,
            effectivePinned = effectivePinned,
            pinnedDigitSpans = spans,
            pinnedDigitLen = offset,
        )
    }

    private fun isStandaloneSyllable(syl: String, index: Index): Boolean {
        if (syl.isEmpty()) return false
        if (syl.length == 1) {
            return syl == "a" || syl == "e" || syl == "o"
        }
        return index.syllableFreqSum.containsKey(syl)
    }

    private fun matchesConstraints(
        syllablePinyin: String,
        startPos: Int,
        parsed: ParsedT9Input,
        index: Index,
        requireEndBoundaryAtInputEnd: Boolean = false,
    ): Boolean {
        val n = parsed.digits.length
        var pos = startPos
        var sylStart = 0
        var pinIdx = 0
        while (pinIdx < parsed.pinnedDigitSpans.size && parsed.pinnedDigitSpans[pinIdx].last < startPos) {
            pinIdx++
        }

        val len = syllablePinyin.length
        while (sylStart < len) {
            val nextSep = syllablePinyin.indexOf('\'', sylStart).let { if (it < 0) len else it }
            val syl = syllablePinyin.substring(sylStart, nextSep)
            val sylEnd = pos + syl.length

            val checkLimit = minOf(sylEnd, n)
            for (b in (pos + 1) until checkLimit) {
                if (parsed.forcedBreaks[b]) return false
            }
            if (requireEndBoundaryAtInputEnd && parsed.trailingSep && pos < n && sylEnd > n) {
                return false
            }

            while (pinIdx < parsed.pinnedDigitSpans.size) {
                val span = parsed.pinnedDigitSpans[pinIdx]
                if (span.first >= sylEnd) break
                val pin = parsed.effectivePinned[pinIdx]
                val pinIsCompleteSyllable = isStandaloneSyllable(pin, index)
                if (pinIsCompleteSyllable) {
                    if (span.first != pos || span.last + 1 != sylEnd || syl != pin) return false
                } else {
                    if (span.first != pos || !syl.startsWith(pin)) return false
                }
                pinIdx++
            }

            pos = sylEnd
            sylStart = nextSep + 1
        }

        if (pinIdx < parsed.pinnedDigitSpans.size) {
            val span = parsed.pinnedDigitSpans[pinIdx]
            if (pos > span.first && pos <= span.last) return false
        }
        return true
    }

    private fun matchesJianpinConstraints(
        syllablePinyin: String,
        startPos: Int,
        parsed: ParsedT9Input,
        index: Index,
    ): Boolean {
        if (parsed.effectivePinned.isEmpty()) return true
        val syls = syllablePinyin.split('\'')
        var pinIdx = 0
        var digitPos = startPos
        for (syl in syls) {
            while (pinIdx < parsed.pinnedDigitSpans.size && parsed.pinnedDigitSpans[pinIdx].last < digitPos) {
                pinIdx++
            }
            if (pinIdx < parsed.pinnedDigitSpans.size) {
                val span = parsed.pinnedDigitSpans[pinIdx]
                val pin = parsed.effectivePinned[pinIdx]
                if (digitPos in span) {
                    if (pin.length == 1) {
                        if (!syl.startsWith(pin)) return false
                    } else if (isStandaloneSyllable(pin, index)) {
                        return false
                    } else {
                        if (!syl.startsWith(pin)) return false
                    }
                }
            }
            digitPos++
        }
        return true
    }

    /**
     * Generates top fuzzy-expanded T9 digit strings for a full digit sequence (respecting
     * forced breaks), returning pairs of `(fuzzyDigits, fuzzySyllableCount)`.
     */
    private fun generateFuzzyT9FullVariants(
        parsed: ParsedT9Input,
        index: Index,
        fuzzyCache: FuzzyDigitCache,
    ): List<Pair<String, Int>> {
        val digits = parsed.digits
        val n = digits.length
        if (n == 0 || n > 20 || parsed.effectivePinned.isNotEmpty()) return emptyList()

        // Find top syllable-digit segmentations of `digits` (up to 4 syllables)
        val segs = ArrayList<List<String>>(6)
        fun dfs(pos: Int, cur: MutableList<String>) {
            if (segs.size >= 6) return
            if (pos == n) {
                segs.add(cur.toList())
                return
            }
            if (cur.size >= 4) return
            var maxEnd = minOf(n, pos + 6)
            for (b in (pos + 1) until maxEnd) {
                if (parsed.forcedBreaks[b]) {
                    maxEnd = b
                    break
                }
            }
            for (end in maxEnd downTo (pos + 1)) {
                val sub = digits.substring(pos, end)
                if (index.syllablesByDigits.containsKey(sub)) {
                    cur.add(sub)
                    dfs(end, cur)
                    cur.removeAt(cur.lastIndex)
                }
            }
        }
        dfs(0, ArrayList())

        val out = LinkedHashMap<String, Int>(24)
        for (seg in segs) {
            var combos = listOf("" to 0)
            for (chunk in seg) {
                val alts = fuzzyCache.singleDigitAlts[chunk]
                val options = if (alts == null) {
                    listOf(chunk to 0)
                } else {
                    buildList(1 + alts.size) {
                        add(chunk to 0)
                        for (a in alts) add(a to 1)
                    }
                }
                val next = ArrayList<Pair<String, Int>>(minOf(24, combos.size * options.size))
                for ((pref, pDiff) in combos) {
                    for ((opt, oDiff) in options) {
                        val totalDiff = pDiff + oDiff
                        if (totalDiff <= 2) {
                            next.add((pref + opt) to totalDiff)
                            if (next.size >= 24) break
                        }
                    }
                    if (next.size >= 24) break
                }
                combos = next
            }
            for ((variant, diff) in combos) {
                if (diff > 0 && variant != digits) {
                    val prev = out[variant]
                    if (prev == null || diff < prev) out[variant] = diff
                }
            }
        }
        return out.entries.map { it.key to it.value }
    }

    private data class BeamNode(
        val text: String,
        val pinyin: String,
        val score: Double,
        val segments: Int,
    )

    private fun wordTransitionScore(
        word: String,
        freq: Int,
        userFreq: UserWordFrequency?,
        penalty: Double = 0.0,
        cohesionScale: Double = PHRASE_COHESION_BONUS,
    ): Double {
        val effFreq = freq.toLong() + (userFreq?.boostFor(word)?.toLong() ?: 0L)
        // Rare dictionary words (freq < 20) get reduced cohesion bonus so natural high-frequency
        // single-char pairs aren't beaten by obscure transliterations.
        val effCohesion = if (word.length > 1 && effFreq < 20L) cohesionScale * 0.4 else cohesionScale
        return ln(effFreq.toDouble() + 1.0) - LOG_TOTAL_TOKENS +
            (word.length - 1) * effCohesion - penalty
    }

    /**
     * Viterbi beam search decoding arbitrary-length T9 digit sequences into full sentences,
     * handling multi-char phrases, single chars, fuzzy equivalents, user-learned phrases,
     * and trailing incomplete syllables.
     */
    private fun decodeSentenceBeam(
        parsed: ParsedT9Input,
        index: Index,
        userFreq: UserWordFrequency?,
        fuzzyCache: FuzzyDigitCache?,
    ): List<Pair<T9Candidate, Double>> {
        val digits = parsed.digits
        val n = digits.length
        if (n == 0) return emptyList()

        val dp = Array<ArrayList<BeamNode>>(n + 1) { ArrayList(BEAM_WIDTH) }
        dp[0].add(BeamNode(text = "", pinyin = "", score = 0.0, segments = 0))

        fun pushNode(pos: Int, node: BeamNode) {
            val bucket = dp[pos]
            val existingIdx = bucket.indexOfFirst { it.text == node.text }
            if (existingIdx >= 0) {
                if (node.score > bucket[existingIdx].score) {
                    bucket[existingIdx] = node
                    bucket.sortByDescending { it.score }
                }
                return
            }
            if (bucket.size < BEAM_WIDTH) {
                bucket.add(node)
                bucket.sortByDescending { it.score }
            } else if (node.score > bucket.last().score) {
                bucket[bucket.lastIndex] = node
                bucket.sortByDescending { it.score }
            }
        }

        for (pos in 0 until n) {
            val beam = dp[pos]
            if (beam.isEmpty()) continue
            val maxEnd = minOf(n, pos + MAX_WORD_DIGITS)

            // 1. Exact dictionary + user-learned transitions covering [pos, end)
            for (end in (pos + 1)..maxEnd) {
                val sub = digits.substring(pos, end)

                // User-learned phrases at [pos, end)
                if (userFreq != null) {
                    val learned = userFreq.learnedPhrasesFor(sub)
                    for (lp in learned) {
                        if (!matchesConstraints(lp.syllablePinyin, pos, parsed, index)) continue
                        val gain = wordTransitionScore(lp.word, 80_000 + lp.count * 40_000, userFreq)
                        for (prev in beam) {
                            pushNode(
                                end,
                                BeamNode(
                                    text = prev.text + lp.word,
                                    pinyin = if (prev.pinyin.isEmpty()) lp.syllablePinyin else "${prev.pinyin}'${lp.syllablePinyin}",
                                    score = prev.score + gain,
                                    segments = prev.segments + 1,
                                ),
                            )
                        }
                    }
                }

                // Static dictionary entries at [pos, end)
                val entries = index.t9ByFullDigits[sub]
                if (entries != null) {
                    var added = 0
                    val cap = if (end - pos <= 6) 6 else 4
                    for (e in entries) {
                        if (!matchesConstraints(e.syllablePinyin, pos, parsed, index)) continue
                        val gain = wordTransitionScore(e.word, e.freq, userFreq)
                        for (prev in beam) {
                            pushNode(
                                end,
                                BeamNode(
                                    text = prev.text + e.word,
                                    pinyin = if (prev.pinyin.isEmpty()) e.syllablePinyin else "${prev.pinyin}'${e.syllablePinyin}",
                                    score = prev.score + gain,
                                    segments = prev.segments + 1,
                                ),
                            )
                        }
                        added++
                        if (added >= cap) break
                    }
                }

                // Fuzzy single-syllable transitions inside sentences
                val spanLen = end - pos
                if (fuzzyCache != null && spanLen in 1..6 && parsed.effectivePinned.isEmpty()) {
                    val fuzzyAlts = fuzzyCache.singleDigitAlts[sub]
                    if (fuzzyAlts != null) {
                        for (altDigits in fuzzyAlts) {
                            val altEntries = index.t9SingleByDigits[altDigits] ?: continue
                            for (e in altEntries.take(3)) {
                                val gain = wordTransitionScore(e.word, e.freq, userFreq, penalty = FUZZY_SYLLABLE_PENALTY)
                                for (prev in beam) {
                                    pushNode(
                                        end,
                                        BeamNode(
                                            text = prev.text + e.word,
                                            pinyin = if (prev.pinyin.isEmpty()) e.syllablePinyin else "${prev.pinyin}'${e.syllablePinyin}",
                                            score = prev.score + gain,
                                            segments = prev.segments + 1,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }

                // Jianpin transitions for short 2..3 digit spans inside a sentence
                if (spanLen in 2..3 && entries.isNullOrEmpty()) {
                    val initEntries = index.t9ByInitialDigits[sub]
                    if (initEntries != null) {
                        var added = 0
                        for (e in initEntries) {
                            if (!matchesJianpinConstraints(e.syllablePinyin, pos, parsed, index)) continue
                            val gain = wordTransitionScore(
                                word = e.word,
                                freq = e.freq,
                                userFreq = userFreq,
                                penalty = JIANPIN_PENALTY,
                                cohesionScale = 0.0,
                            )
                            for (prev in beam) {
                                pushNode(
                                    end,
                                    BeamNode(
                                        text = prev.text + e.word,
                                        pinyin = if (prev.pinyin.isEmpty()) e.syllablePinyin else "${prev.pinyin}'${e.syllablePinyin}",
                                        score = prev.score + gain,
                                        segments = prev.segments + 1,
                                    ),
                                )
                            }
                            added++
                            if (added >= 2) break
                        }
                    }
                }
            }

            // 2. Trailing incomplete syllable/word prefix at the very end [pos, n)
            val tailLen = n - pos
            if (tailLen in 1..6 && !parsed.trailingSep) {
                val tail = digits.substring(pos, n)
                if (index.syllablePrefixesByDigits.containsKey(tail)) {
                    var j = lowerBound(index.sortedT9SingleKeys, tail)
                    var added = 0
                    while (j < index.sortedT9SingleKeys.size && index.sortedT9SingleKeys[j].startsWith(tail)) {
                        val key = index.sortedT9SingleKeys[j]
                        if (key != tail) {
                            val list = index.t9SingleByDigits[key]
                            if (list != null) {
                                for (e in list.take(2)) {
                                    if (!matchesConstraints(e.syllablePinyin, pos, parsed, index)) continue
                                    val gain = wordTransitionScore(e.word, e.freq, userFreq, penalty = PREFIX_PENALTY)
                                    for (prev in beam) {
                                        pushNode(
                                            n,
                                            BeamNode(
                                                text = prev.text + e.word,
                                                pinyin = if (prev.pinyin.isEmpty()) e.syllablePinyin else "${prev.pinyin}'${e.syllablePinyin}",
                                                score = prev.score + gain,
                                                segments = prev.segments + 1,
                                            ),
                                        )
                                    }
                                    added++
                                    if (added >= 4) break
                                }
                            }
                        }
                        if (added >= 4) break
                        j++
                    }
                }
            }
        }

        return dp[n].map { node ->
            T9Candidate(
                word = node.text,
                pinyin = node.pinyin,
                consumedDigits = n,
                isSentence = node.segments > 1,
                isExactFull = true,
            ) to node.score
        }
    }

    /**
     * Queries the T9 engine for [rawDigits] (digits `'2'..'9'` plus optional `'\''` separators)
     * with optional [pinnedSyllables] and [fuzzyConfig].
     */
    fun queryT9(
        rawDigits: String,
        pinnedSyllables: List<String> = emptyList(),
        limit: Int = 80,
        userFreq: UserWordFrequency? = null,
        fuzzyConfig: FuzzyPinyinConfig = FuzzyPinyinConfig.Disabled,
    ): T9QueryResult {
        if (rawDigits.isEmpty()) return T9QueryResult.Empty
        val index = indexRef.get() ?: run {
            preload()
            return T9QueryResult.Empty
        }

        val parsed = parseT9Input(rawDigits, pinnedSyllables)
        val digits = parsed.digits
        val n = digits.length
        if (n == 0) return T9QueryResult.Empty

        val fuzzyCache = getFuzzyCache(fuzzyConfig, index)
        val scored = LinkedHashMap<String, Pair<T9Candidate, Double>>(limit * 2)

        fun offer(cand: T9Candidate, score: Double) {
            val prev = scored[cand.word]
            if (prev == null || score > prev.second) {
                scored[cand.word] = cand to score
            }
        }

        // Track syllable support scores for ranking the left-side syllable column.
        val syllableSupport = HashMap<String, Double>(32)
        fun recordSyllableSupport(pinyin: String, score: Double) {
            val unpinnedOffset = parsed.pinnedDigitLen
            if (unpinnedOffset >= n) return
            var dPos = 0
            var sStart = 0
            val pLen = pinyin.length
            while (sStart < pLen) {
                val sep = pinyin.indexOf('\'', sStart).let { if (it < 0) pLen else it }
                val syl = pinyin.substring(sStart, sep)
                if (dPos == unpinnedOffset) {
                    val existing = syllableSupport[syl]
                    if (existing == null || score > existing) {
                        syllableSupport[syl] = score
                    }
                    return
                }
                dPos += syl.length
                if (dPos > unpinnedOffset) return
                sStart = sep + 1
            }
        }

        // 1. User-learned exact full phrases (highest priority if learned)
        if (userFreq != null) {
            for (lp in userFreq.learnedPhrasesFor(digits)) {
                if (!matchesConstraints(lp.syllablePinyin, 0, parsed, index)) continue
                val s = 128.0 + ln((lp.count + 1).toDouble()) * 5.0
                offer(T9Candidate(lp.word, lp.syllablePinyin, n, isExactFull = true), s)
                recordSyllableSupport(lp.syllablePinyin, s)
            }
        }

        // 2. Exact full T9 matches from dictionary (calibrated on unified probability scale)
        val exactEntries = index.t9ByFullDigits[digits]
        if (exactEntries != null) {
            for (e in exactEntries) {
                if (!matchesConstraints(e.syllablePinyin, 0, parsed, index)) continue
                val effFreq = e.freq.toLong() + (userFreq?.boostFor(e.word)?.toLong() ?: 0L)
                // Rare freq < 20 dictionary entries get no multi-char boost so natural Viterbi
                // combinations outrank obscure transliterations.
                val bonus = when {
                    e.word.length == 1 -> 95.0
                    effFreq < 20L -> 94.0
                    else -> 96.2
                }
                val s = bonus + ln(effFreq.toDouble() + 1.0)
                offer(T9Candidate(e.word, e.syllablePinyin, n, isExactFull = true), s)
                recordSyllableSupport(e.syllablePinyin, s)
            }
        }

        // 2b. Fuzzy full T9 matches (when Fuzzy Pinyin is enabled)
        if (fuzzyCache != null) {
            val fuzzyVariants = generateFuzzyT9FullVariants(parsed, index, fuzzyCache)
            for ((variantDigits, diffCount) in fuzzyVariants) {
                val entries = index.t9ByFullDigits[variantDigits] ?: continue
                val fuzzyPenalty = diffCount * FUZZY_SYLLABLE_PENALTY
                for (e in entries.take(12)) {
                    val effFreq = e.freq.toLong() + (userFreq?.boostFor(e.word)?.toLong() ?: 0L)
                    val bonus = if (e.word.length > 1) 96.0 else 94.5
                    val s = bonus + ln(effFreq.toDouble() + 1.0) - fuzzyPenalty
                    offer(T9Candidate(e.word, e.syllablePinyin, n, isExactFull = true), s)
                }
            }
        }

        // 3. Viterbi whole-sentence beam decoding (aligned on the same scale as exact matches:
        //    beamScore = ln(freq+1) - 18.0 + (len-1)*1.6 -> offset 113.0 puts single exact char at
        //    95.0 + ln(freq+1) and 2-char exact word at 96.6 + ln(freq+1), so strong multi-word
        //    combinations cleanly beat freq-3 dictionary noise while exact high-freq words still win!)
        val beamResults = decodeSentenceBeam(parsed, index, userFreq, fuzzyCache)
        for ((cand, beamScore) in beamResults) {
            val rankScore = 113.0 + beamScore
            offer(cand, rankScore)
            recordSyllableSupport(cand.pinyin, rankScore)
        }

        // 4. Jianpin (initials) exact match for 2..6 digits (+ fuzzy initial equivalents)
        if (n in 2..6 && !parsed.trailingSep) {
            val initEntries = index.t9ByInitialDigits[digits]
            if (initEntries != null) {
                for (e in initEntries) {
                    if (!matchesJianpinConstraints(e.syllablePinyin, 0, parsed, index)) continue
                    val effFreq = e.freq.toLong() + (userFreq?.boostFor(e.word)?.toLong() ?: 0L)
                    // 2-digit jianpin (e.g. "94" 中国/一个, "96" 我们) sits close to exact single chars;
                    // 3+ digit jianpin sits cleanly below exact full-pinyin matches so 4-char jianpin
                    // does not crowd out exact syllables like "小"/"先" (9426) or "中" (9466).
                    val base = if (n == 2) 93.4 else 91.5
                    val s = base + ln(effFreq.toDouble() + 1.0)
                    offer(T9Candidate(e.word, e.syllablePinyin, n, isExactFull = true), s)
                }
            }
            if (fuzzyCache != null && n in 2..4 && parsed.effectivePinned.isEmpty()) {
                var combos = listOf("" to 0)
                for (d in digits) {
                    val alts = fuzzyCache.initialDigitAlts[d]
                    val next = ArrayList<Pair<String, Int>>(16)
                    for ((pref, diff) in combos) {
                        next.add((pref + d) to diff)
                        if (alts != null && diff == 0) {
                            for (a in alts) next.add((pref + a) to 1)
                        }
                    }
                    combos = next.take(16)
                }
                for ((altInit, diff) in combos) {
                    if (diff == 0 || altInit == digits) continue
                    val altEntries = index.t9ByInitialDigits[altInit] ?: continue
                    for (e in altEntries.take(8)) {
                        val effFreq = e.freq.toLong() + (userFreq?.boostFor(e.word)?.toLong() ?: 0L)
                        val s = 90.0 + ln(effFreq.toDouble() + 1.0)
                        offer(T9Candidate(e.word, e.syllablePinyin, n, isExactFull = true), s)
                    }
                }
            }
        }

        // 5. Prefix full-T9 matches (e.g. "946644" -> "中国", "6442" -> "你好")
        if (n <= 12) {
            var i = lowerBound(index.sortedT9FullKeys, digits)
            var visitedKeys = 0
            while (i < index.sortedT9FullKeys.size && index.sortedT9FullKeys[i].startsWith(digits)) {
                val key = index.sortedT9FullKeys[i]
                if (key != digits) {
                    val entries = index.t9ByFullDigits[key]
                    if (entries != null) {
                        for (e in entries.take(3)) {
                            if (!matchesConstraints(e.syllablePinyin, 0, parsed, index, requireEndBoundaryAtInputEnd = true)) continue
                            val effFreq = e.freq.toLong() + (userFreq?.boostFor(e.word)?.toLong() ?: 0L)
                            val extraDigits = key.length - n
                            val base = if (e.word.length > 1) 89.0 else 80.0
                            val s = base + ln(effFreq.toDouble() + 1.0) - extraDigits * 0.65
                            offer(T9Candidate(e.word, e.syllablePinyin, n), s)
                            recordSyllableSupport(e.syllablePinyin, s)
                        }
                    }
                }
                visitedKeys++
                if (visitedKeys >= 600) break
                i++
            }
        }

        // 6. Single-character prefix matches when input is short (1..5 digits), e.g. "9466" -> "中"
        if (n <= 5 && !parsed.trailingSep) {
            var j = lowerBound(index.sortedT9SingleKeys, digits)
            while (j < index.sortedT9SingleKeys.size && index.sortedT9SingleKeys[j].startsWith(digits)) {
                val key = index.sortedT9SingleKeys[j]
                if (key != digits) {
                    val entries = index.t9SingleByDigits[key]
                    if (entries != null) {
                        val gap = key.length - n
                        val base = if (gap == 1) 91.0 else 82.0
                        for (e in entries.take(8)) {
                            if (!matchesConstraints(e.syllablePinyin, 0, parsed, index)) continue
                            val effFreq = e.freq.toLong() + (userFreq?.boostFor(e.word)?.toLong() ?: 0L)
                            val s = base + ln(effFreq.toDouble() + 1.0) - gap * 0.6
                            offer(T9Candidate(e.word, e.syllablePinyin, n), s)
                            recordSyllableSupport(e.syllablePinyin, s)
                        }
                    }
                }
                j++
            }
        }

        // 7. Progressive / partial-prefix candidates (step-by-step selection!)
        if (n >= 3) {
            val maxPrefix = minOf(n - 1, 16)
            for (prefixLen in maxPrefix downTo 1) {
                if (parsed.pinnedDigitLen in 1 until n && prefixLen < parsed.pinnedDigitLen) continue
                val sub = digits.substring(0, prefixLen)
                val entries = index.t9ByFullDigits[sub] ?: continue
                var count = 0
                val cap = if (prefixLen <= 6) 10 else 3
                for (e in entries) {
                    if (!matchesConstraints(e.syllablePinyin, 0, parsed, index)) continue
                    val effFreq = e.freq.toLong() + (userFreq?.boostFor(e.word)?.toLong() ?: 0L)
                    val coverageBonus = (prefixLen.toDouble() / n.toDouble()) * 14.0
                    val multiBonus = if (e.word.length > 1) 4.0 else 0.0
                    val s = 50.0 + coverageBonus + multiBonus + ln(effFreq.toDouble() + 1.0)
                    offer(T9Candidate(e.word, e.syllablePinyin, consumedDigits = prefixLen), s)
                    recordSyllableSupport(e.syllablePinyin, s)
                    count++
                    if (count >= cap) break
                }
            }
        }

        val sortedCandidates = scored.values
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }

        val leadingSyllables = computeLeadingSyllables(parsed, index, syllableSupport)
        val topCand = sortedCandidates.firstOrNull()
        val displayPinyin = buildDisplayPinyin(parsed, topCand, leadingSyllables)
        val bestRawLatin = displayPinyin.replace("'", "")

        return T9QueryResult(
            candidates = sortedCandidates,
            leadingSyllables = leadingSyllables,
            displayPinyin = displayPinyin,
            bestRawLatin = bestRawLatin,
        )
    }

    /** Returns true if [syl] is a standalone complete Mandarin syllable (e.g. "ni", "zhong", "a"). */
    fun isCompleteSyllable(syl: String): Boolean {
        val index = indexRef.get() ?: return false
        return isStandaloneSyllable(syl.lowercase(), index)
    }

    /**
     * Computes the ranked list of leading pinyin syllables for the unpinned portion of [parsed],
     * displayed in the left-side T9 syllable column.
     */
    private fun computeLeadingSyllables(
        parsed: ParsedT9Input,
        index: Index,
        syllableSupport: Map<String, Double>,
    ): List<String> {
        val n = parsed.digits.length
        val lastPin = parsed.effectivePinned.lastOrNull()
        val expandingIncompletePin = lastPin != null && !isStandaloneSyllable(lastPin, index)
        val start = if (expandingIncompletePin) {
            parsed.pinnedDigitSpans.last().first
        } else {
            parsed.pinnedDigitLen
        }
        if (start >= n) return emptyList()

        var maxEnd = minOf(n, start + 6)
        for (b in (start + 1) until maxEnd) {
            if (parsed.forcedBreaks[b]) {
                maxEnd = b
                break
            }
        }

        val rem = parsed.digits.substring(start, maxEnd)
        val completeRanked = LinkedHashMap<String, Double>()
        val prefixFallback = LinkedHashMap<String, Double>()

        for (len in rem.length downTo 1) {
            val sub = rem.substring(0, len)
            val tailAfter = start + len
            val tailValid = tailAfter == n ||
                index.syllablePrefixesByDigits.containsKey(parsed.digits.substring(tailAfter, minOf(n, tailAfter + 1)))

            val complete = index.syllablesByDigits[sub]
            if (complete != null && tailValid) {
                for (syl in complete) {
                    if (!isStandaloneSyllable(syl, index)) continue
                    if (expandingIncompletePin && (!syl.startsWith(lastPin!!) || syl == lastPin)) continue
                    val support = syllableSupport[syl] ?: 0.0
                    val baseFreq = ln((index.syllableFreqSum[syl] ?: 1L).toDouble() + 1.0)
                    val score = support * 2.0 + baseFreq + len * 1.5
                    completeRanked[syl] = maxOf(completeRanked[syl] ?: -1e9, score)
                }
            }

            if (len == rem.length || len <= 2) {
                val prefixes = index.syllablePrefixesByDigits[sub]
                if (prefixes != null) {
                    for (p in prefixes) {
                        if (completeRanked.containsKey(p)) continue
                        if (p.length == 1) continue
                        if (expandingIncompletePin && (!p.startsWith(lastPin!!) || p.length <= lastPin.length)) continue
                        val support = syllableSupport[p] ?: 0.0
                        prefixFallback[p] = maxOf(prefixFallback[p] ?: -1e9, support + p.length * 0.5)
                    }
                }
            }
        }

        val result = ArrayList<String>(12)
        completeRanked.entries
            .sortedByDescending { it.value }
            .forEach { result.add(it.key) }

        prefixFallback.entries
            .sortedByDescending { it.value }
            .take(4)
            .forEach { if (it.key !in result) result.add(it.key) }

        if (!expandingIncompletePin) {
            val firstLetters = T9KeyMap.lettersForDigit(parsed.digits[start])
            for (ch in firstLetters) {
                val s = ch.toString()
                if (s !in result) result.add(s)
            }
        }

        return result.take(16)
    }

    private fun buildDisplayPinyin(
        parsed: ParsedT9Input,
        topCandidate: T9Candidate?,
        leadingSyllables: List<String>,
    ): String {
        if (topCandidate != null && topCandidate.consumedDigits == parsed.digits.length && topCandidate.pinyin.isNotEmpty()) {
            return topCandidate.pinyin
        }
        val sb = StringBuilder()
        for (pin in parsed.effectivePinned) {
            if (sb.isNotEmpty()) sb.append('\'')
            sb.append(pin)
        }
        val remStart = parsed.pinnedDigitLen
        if (remStart < parsed.digits.length) {
            val firstSyl = leadingSyllables.firstOrNull()
            if (firstSyl != null && firstSyl.length <= parsed.digits.length - remStart) {
                if (sb.isNotEmpty()) sb.append('\'')
                sb.append(firstSyl)
                val tail = parsed.digits.substring(remStart + firstSyl.length)
                if (tail.isNotEmpty()) {
                    sb.append('\'').append(tail)
                }
            } else {
                if (sb.isNotEmpty()) sb.append('\'')
                sb.append(parsed.digits.substring(remStart))
            }
        }
        return sb.toString()
    }

    // -------------------------------------------------------------------------
    // Offline Contextual Next-Word Prediction (联想词)
    // -------------------------------------------------------------------------

    /**
     * Returns contextual next-word predictions following [lastCommitted].
     */
    fun predictNext(
        lastCommitted: String,
        limit: Int = 16,
        userFreq: UserWordFrequency? = null,
    ): List<T9Candidate> {
        if (lastCommitted.isEmpty()) return emptyList()
        val index = indexRef.get() ?: return emptyList()

        val scored = LinkedHashMap<String, Double>(limit * 2)

        if (userFreq != null) {
            for ((next, count) in userFreq.predictNext(lastCommitted, limit)) {
                scored[next] = 10_000_000.0 + count * 100_000.0
            }
        }

        if (lastCommitted.length >= 2) {
            val p2 = lastCommitted.takeLast(2)
            index.nextWordIndex[p2]?.forEach { e ->
                scored[e.word] = maxOf(scored[e.word] ?: 0.0, e.freq.toDouble() * 3.0)
            }
        }
        val p1 = lastCommitted.takeLast(1)
        index.nextWordIndex[p1]?.forEach { e ->
            scored[e.word] = maxOf(scored[e.word] ?: 0.0, e.freq.toDouble())
        }

        if (scored.size < 6) {
            for ((idx, particle) in COMMON_FOLLOWUPS.withIndex()) {
                if (particle != p1 && !scored.containsKey(particle)) {
                    scored[particle] = (COMMON_FOLLOWUPS.size - idx).toDouble()
                }
            }
        }

        return scored.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { (word, _) ->
                T9Candidate(
                    word = word,
                    pinyin = "",
                    consumedDigits = 0,
                    isPrediction = true,
                )
            }
    }

    private fun lowerBound(keys: Array<String>, key: String): Int {
        var lo = 0
        var hi = keys.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (keys[mid] < key) lo = mid + 1 else hi = mid
        }
        return lo
    }
}
