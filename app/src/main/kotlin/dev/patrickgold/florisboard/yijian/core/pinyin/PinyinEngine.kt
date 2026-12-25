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
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.exp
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
 * @property isCloud True when this candidate came from the asynchronous cloud context reranker.
 */
data class T9Candidate(
    val word: String,
    val pinyin: String,
    val consumedDigits: Int,
    val isSentence: Boolean = false,
    val isExactFull: Boolean = false,
    val isPrediction: Boolean = false,
    val isCloud: Boolean = false,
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
 * High-performance Chinese Pinyin & 9-key (T9) engine backed by a pre-compiled compact binary
 * flat-primitive-array index (`pinyin_dict.bin`, magic `"YJT9"`).
 *
 * Architecture:
 * - Zero HashMap overhead for the 500k-entry lexicon: all entries live in pre-sorted primitive
 *   `LongArray` / `IntArray` / `ShortArray` / `ByteArray` buffers (~20 MB steady-state RAM,
 *   ~60–100 ms cold load, ~0.5–3 ms T9 queries including full-sentence Viterbi decoding).
 * - T9 digit strings (`'2'..'9'`, length 1..18) are encoded left-aligned into 18-digit base-10
 *   `Long` keys so numeric order == exact lexicographic order and prefix ranges are O(log N)
 *   binary searches with zero `String` allocations.
 */
class PinyinEngine private constructor(
    private val streamProvider: () -> InputStream,
) {
    constructor(context: Context) : this({ context.assets.open(ASSET_NAME) })

    companion object {
        private const val ASSET_NAME = "pinyin_dict.bin"
        private const val MAGIC = 0x594A5439 // "YJT9"
        private const val VERSION = 1
        private const val MAX_T9_DIGITS = 18
        private const val MAX_DECODE_DIGITS = 60
        private const val BEAM_WIDTH = 6
        private const val LOG_TOTAL_TOKENS = 18.0
        private const val PHRASE_COHESION_BONUS = 1.6
        private const val PREFIX_PENALTY = 4.2
        private const val JIANPIN_PENALTY = 5.4
        private const val FUZZY_SYLLABLE_PENALTY = 1.4
        private const val MAX_PREFIX_SCAN_SHORT = 4_000
        private const val MAX_PREFIX_SCAN_LONG = 16_000
        private const val MAX_PREFIX_WINNERS = 24
        private const val MAX_SINGLE_PREFIX_WINNERS = 20

        private val POW10 = LongArray(MAX_T9_DIGITS + 1).apply {
            this[0] = 1L
            for (i in 1..MAX_T9_DIGITS) {
                this[i] = this[i - 1] * 10L
            }
        }

        private val COMMON_FOLLOWUPS = listOf(
            "的", "了", "吗", "呢", "啊", "吧", "是", "在", "我", "你", "他", "也", "都", "就", "不", "很",
        )

        /** Factory for JVM unit tests loading directly from a file or resource stream. */
        fun fromStreamProvider(provider: () -> InputStream): PinyinEngine = PinyinEngine(provider)

        private fun encodeDigitsSlice(digits: String, start: Int, end: Int): Long {
            val len = end - start
            var v = 0L
            for (i in start until end) {
                v = v * 10L + (digits[i] - '0')
            }
            return v * POW10[MAX_T9_DIGITS - len]
        }

        private fun encodeDigits(digits: String): Long = encodeDigitsSlice(digits, 0, digits.length)

        private fun prefixUpperKey(loKey: Long, len: Int): Long {
            return if (len >= MAX_T9_DIGITS) loKey + 1L else loKey + POW10[MAX_T9_DIGITS - len]
        }

        private fun lowerBoundLong(arr: LongArray, target: Long): Int {
            var lo = 0
            var hi = arr.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (arr[mid] < target) lo = mid + 1 else hi = mid
            }
            return lo
        }

        private fun readLongArray(dis: DataInputStream, count: Int, buf: ByteArray): LongArray {
            val out = LongArray(count)
            val bb = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN)
            val maxPerChunk = buf.size / 8
            var pos = 0
            while (pos < count) {
                val chunk = minOf(maxPerChunk, count - pos)
                dis.readFully(buf, 0, chunk * 8)
                bb.position(0)
                bb.limit(chunk * 8)
                bb.asLongBuffer().get(out, pos, chunk)
                pos += chunk
            }
            return out
        }

        private fun readIntArray(dis: DataInputStream, count: Int, buf: ByteArray): IntArray {
            val out = IntArray(count)
            val bb = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN)
            val maxPerChunk = buf.size / 4
            var pos = 0
            while (pos < count) {
                val chunk = minOf(maxPerChunk, count - pos)
                dis.readFully(buf, 0, chunk * 4)
                bb.position(0)
                bb.limit(chunk * 4)
                bb.asIntBuffer().get(out, pos, chunk)
                pos += chunk
            }
            return out
        }

        private fun readShortArray(dis: DataInputStream, count: Int, buf: ByteArray): ShortArray {
            val out = ShortArray(count)
            val bb = ByteBuffer.wrap(buf).order(ByteOrder.BIG_ENDIAN)
            val maxPerChunk = buf.size / 2
            var pos = 0
            while (pos < count) {
                val chunk = minOf(maxPerChunk, count - pos)
                dis.readFully(buf, 0, chunk * 2)
                bb.position(0)
                bb.limit(chunk * 2)
                bb.asShortBuffer().get(out, pos, chunk)
                pos += chunk
            }
            return out
        }
    }

    /**
     * Flat primitive-array backing store loaded directly from `pinyin_dict.bin`.
     */
    private class BinaryIndex(
        // Section 1: Syllable table (~414 entries)
        val sylStrings: Array<String>,
        val sylLengths: IntArray,
        val sylFreqSums: LongArray,
        val sylIdByText: HashMap<String, Int>,
        val validSyllables: Set<String>,
        val syllablesByDigits: HashMap<String, List<String>>,
        val syllablePrefixesByDigits: HashMap<String, List<String>>,
        val syllablePrefixKeys: HashSet<Long>,
        // Section 2: Main entries sorted by (t9Key ASC, freq DESC)
        val entryCount: Int,
        val t9Keys: LongArray,
        val freqs: IntArray,
        val wordOffsets: IntArray,
        val wordBytes: ByteArray,
        val sylOffsets: IntArray,
        val sylIds: ShortArray,
        // Section 3: Pre-built Jianpin T9 index
        val initKeys: LongArray,
        val initOffsets: IntArray,
        val initEntryIndices: IntArray,
        // Section 4: Pre-built single-character T9 index
        val singleT9Keys: LongArray,
        val singleEntryIndices: IntArray,
        // Section 5: Pre-built offline next-word prediction index
        val nextKeyCount: Int,
        val nextKeyOffsets: IntArray,
        val nextKeyBytes: ByteArray,
        val nextValGroupOffsets: IntArray,
        val nextValStrOffsets: IntArray,
        val nextValBytes: ByteArray,
        // Precomputed top common single characters for empty 26-key state
        val topCommonChars: List<String>,
    ) {
        fun wordCharCount(entryIdx: Int): Int = sylOffsets[entryIdx + 1] - sylOffsets[entryIdx]

        fun decodeWord(entryIdx: Int): String {
            val start = wordOffsets[entryIdx]
            val end = wordOffsets[entryIdx + 1]
            return String(wordBytes, start, end - start, Charsets.UTF_8)
        }

        fun decodePinyin(entryIdx: Int): String {
            val sStart = sylOffsets[entryIdx]
            val sEnd = sylOffsets[entryIdx + 1]
            if (sEnd - sStart == 1) {
                return sylStrings[sylIds[sStart].toInt() and 0xFFFF]
            }
            val sb = StringBuilder((sEnd - sStart) * 5)
            for (k in sStart until sEnd) {
                if (k > sStart) sb.append('\'')
                sb.append(sylStrings[sylIds[k].toInt() and 0xFFFF])
            }
            return sb.toString()
        }

        fun t9DigitLen(entryIdx: Int): Int {
            val sStart = sylOffsets[entryIdx]
            val sEnd = sylOffsets[entryIdx + 1]
            var total = 0
            for (k in sStart until sEnd) {
                total += sylLengths[sylIds[k].toInt() and 0xFFFF]
            }
            return total
        }

        fun matchesCompactLatin(entryIdx: Int, latin: String): Boolean {
            val sStart = sylOffsets[entryIdx]
            val sEnd = sylOffsets[entryIdx + 1]
            var pos = 0
            val targetLen = latin.length
            for (k in sStart until sEnd) {
                val syl = sylStrings[sylIds[k].toInt() and 0xFFFF]
                val sl = syl.length
                if (pos + sl > targetLen) return false
                for (i in 0 until sl) {
                    if (syl[i] != latin[pos + i]) return false
                }
                pos += sl
            }
            return pos == targetLen
        }

        fun startsWithCompactLatin(entryIdx: Int, prefix: String): Boolean {
            val sStart = sylOffsets[entryIdx]
            val sEnd = sylOffsets[entryIdx + 1]
            var pos = 0
            val targetLen = prefix.length
            for (k in sStart until sEnd) {
                val syl = sylStrings[sylIds[k].toInt() and 0xFFFF]
                val sl = syl.length
                for (i in 0 until sl) {
                    if (pos == targetLen) return true
                    if (syl[i] != prefix[pos]) return false
                    pos++
                }
                if (pos == targetLen) return true
            }
            return pos == targetLen
        }

        fun matchesInitialsLatin(entryIdx: Int, initials: String): Boolean {
            val sStart = sylOffsets[entryIdx]
            val sEnd = sylOffsets[entryIdx + 1]
            if (sEnd - sStart != initials.length) return false
            for (i in 0 until initials.length) {
                val syl = sylStrings[sylIds[sStart + i].toInt() and 0xFFFF]
                if (syl.isEmpty() || syl[0] != initials[i]) return false
            }
            return true
        }

        fun findInitBucketIndex(key: Long): Int {
            val idx = lowerBoundLong(initKeys, key)
            return if (idx < initKeys.size && initKeys[idx] == key) idx else -1
        }

        fun findNextWordGroup(prefix: String): Int {
            if (nextKeyCount == 0 || prefix.isEmpty()) return -1
            val needle = prefix.toByteArray(Charsets.UTF_8)
            var lo = 0
            var hi = nextKeyCount - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val cmp = compareNextKey(mid, needle)
                when {
                    cmp < 0 -> lo = mid + 1
                    cmp > 0 -> hi = mid - 1
                    else -> return mid
                }
            }
            return -1
        }

        private fun compareNextKey(keyIdx: Int, needle: ByteArray): Int {
            val start = nextKeyOffsets[keyIdx]
            val len = nextKeyOffsets[keyIdx + 1] - start
            val minLen = minOf(len, needle.size)
            for (i in 0 until minLen) {
                val a = nextKeyBytes[start + i].toInt() and 0xFF
                val b = needle[i].toInt() and 0xFF
                if (a != b) return a - b
            }
            return len - needle.size
        }

        fun decodeNextWord(valIdx: Int): String {
            val start = nextValStrOffsets[valIdx]
            val end = nextValStrOffsets[valIdx + 1]
            return String(nextValBytes, start, end - start, Charsets.UTF_8)
        }

        /**
         * Returns the rank (0..15) if [word] is a known next-word continuation after [prefix]
         * in Section 5, or a weaker prefix rank (8..23) if [word] starts with a predicted char,
         * or -1 if no bigram signal exists.
         */
        fun nextWordRank(prefix: String, word: String): Int {
            if (prefix.isEmpty() || word.isEmpty() || nextKeyCount == 0) return -1
            val grp = findNextWordGroup(prefix)
            if (grp < 0) return -1
            val vStart = nextValGroupOffsets[grp]
            val vEnd = nextValGroupOffsets[grp + 1]
            val firstChar = word[0]
            var partialRank = -1
            for (k in vStart until vEnd) {
                val cand = decodeNextWord(k)
                if (cand == word) return k - vStart
                if (partialRank < 0 && cand.isNotEmpty() && (word.startsWith(cand) || cand[0] == firstChar)) {
                    partialRank = (k - vStart) + 8
                }
            }
            return partialRank
        }
    }

    /** Cached T9 digit-key fuzzy equivalence tables for the active [FuzzyPinyinConfig]. */
    private class FuzzyDigitCache(
        val config: FuzzyPinyinConfig,
        /** Single-syllable T9 Long key -> distinct fuzzy-equivalent T9 Long keys (excluding self). */
        val singleKeyAlts: HashMap<Long, LongArray>,
        /** Single-syllable digit string -> distinct fuzzy-equivalent digit strings (excluding self). */
        val singleDigitAlts: HashMap<String, List<String>>,
        /** Single-letter digit -> fuzzy-equivalent jianpin digits (excluding self). */
        val initialDigitAlts: HashMap<Char, List<Char>>,
    )

    private val indexRef = AtomicReference<BinaryIndex?>(null)
    private val fuzzyCacheRef = AtomicReference<FuzzyDigitCache?>(null)
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    @Volatile
    private var loading = false

    val isReady: Boolean get() = indexRef.get() != null

    /** Loads the binary dictionary synchronously on the calling thread (mainly for tests). */
    fun loadSync() {
        if (isReady) return
        val built = loadFromStream()
        indexRef.set(built)
        _ready.value = true
    }

    /** Asynchronously loads the binary dictionary off the UI thread. Safe to call repeatedly. */
    fun preload() {
        if (isReady || loading) return
        loading = true
        Thread({
            try {
                val built = loadFromStream()
                indexRef.set(built)
                _ready.value = true
            } catch (t: Throwable) {
                runCatching {
                    flogError { "yijian pinyin: failed to load binary dict: ${t.javaClass.simpleName}: ${t.message}" }
                }
            } finally {
                loading = false
            }
        }, "yijian-pinyin-load").start()
    }

    private fun loadFromStream(): BinaryIndex {
        val t0 = System.nanoTime()
        val buf = ByteArray(65_536)

        streamProvider().use { rawStream ->
            val dis = DataInputStream(BufferedInputStream(rawStream, 65_536))
            val magic = dis.readInt()
            val version = dis.readInt()
            check(magic == MAGIC && version == VERSION) {
                "Unsupported pinyin_dict.bin header: magic=0x${magic.toString(16)} version=$version"
            }

            // Section 1: Syllables
            val sylCount = dis.readInt()
            val sylStrings = Array(sylCount) { "" }
            val sylLengths = IntArray(sylCount)
            val sylFreqSums = LongArray(sylCount)
            val sylIdByText = HashMap<String, Int>(sylCount * 2)
            val validSyllables = HashSet<String>(sylCount * 2)

            for (i in 0 until sylCount) {
                val len = dis.readUnsignedByte()
                dis.readFully(buf, 0, len)
                val s = String(buf, 0, len, Charsets.US_ASCII)
                val freqSum = dis.readLong()
                sylStrings[i] = s
                sylLengths[i] = len
                sylFreqSums[i] = freqSum
                sylIdByText[s] = i
                if (freqSum > 0L) {
                    validSyllables.add(s)
                }
            }

            // Section 2: Main entries
            val entryCount = dis.readInt()
            val t9Keys = readLongArray(dis, entryCount, buf)
            val freqs = readIntArray(dis, entryCount, buf)
            val wordOffsets = readIntArray(dis, entryCount + 1, buf)
            val wordBytesLen = dis.readInt()
            val wordBytes = ByteArray(wordBytesLen)
            dis.readFully(wordBytes)
            val sylOffsets = readIntArray(dis, entryCount + 1, buf)
            val sylIdsLen = dis.readInt()
            val sylIds = readShortArray(dis, sylIdsLen, buf)

            // Section 3: Jianpin T9 index
            val initKeyCount = dis.readInt()
            val initKeys = readLongArray(dis, initKeyCount, buf)
            val initOffsets = readIntArray(dis, initKeyCount + 1, buf)
            val initEntriesLen = dis.readInt()
            val initEntryIndices = readIntArray(dis, initEntriesLen, buf)

            // Section 4: Single-char T9 index
            val singleCount = dis.readInt()
            val singleT9Keys = readLongArray(dis, singleCount, buf)
            val singleEntryIndices = readIntArray(dis, singleCount, buf)

            // Section 5: Offline next-word prediction index
            val nextKeyCount = dis.readInt()
            val nextKeyOffsets = readIntArray(dis, nextKeyCount + 1, buf)
            val nextKeyBytesLen = dis.readInt()
            val nextKeyBytes = ByteArray(nextKeyBytesLen)
            dis.readFully(nextKeyBytes)
            val nextValGroupOffsets = readIntArray(dis, nextKeyCount + 1, buf)
            val nvCount = dis.readInt()
            val nextValStrOffsets = readIntArray(dis, nvCount + 1, buf)
            val nextValBytesLen = dis.readInt()
            val nextValBytes = ByteArray(nextValBytesLen)
            dis.readFully(nextValBytes)

            // Build lightweight helper tables from the ~414 syllables (~40 KB total)
            val sylByDigitsMut = HashMap<String, MutableList<String>>(300)
            val prefixFreqSum = HashMap<String, Long>(1024)
            for (i in 0 until sylCount) {
                val totalFreq = sylFreqSums[i]
                if (totalFreq <= 0L) continue
                val syl = sylStrings[i]
                val d = T9KeyMap.pinyinToDigits(syl)
                if (d.isNotEmpty()) {
                    sylByDigitsMut.getOrPut(d) { ArrayList(4) }.add(syl)
                }
                for (len in 1..syl.length) {
                    val p = syl.substring(0, len)
                    prefixFreqSum[p] = (prefixFreqSum[p] ?: 0L) + totalFreq
                }
            }
            val syllablesByDigits = HashMap<String, List<String>>(sylByDigitsMut.size * 2)
            for ((d, list) in sylByDigitsMut) {
                list.sortByDescending { sylFreqSums[sylIdByText[it] ?: 0] }
                syllablesByDigits[d] = list
            }

            val prefixByDigitsMut = HashMap<String, MutableList<String>>(600)
            val syllablePrefixKeys = HashSet<Long>(1024)
            for (p in prefixFreqSum.keys) {
                val d = T9KeyMap.pinyinToDigits(p)
                if (d.isNotEmpty()) {
                    prefixByDigitsMut.getOrPut(d) { ArrayList(4) }.add(p)
                    if (d.length <= MAX_T9_DIGITS) {
                        syllablePrefixKeys.add(encodeDigits(d))
                    }
                }
            }
            val syllablePrefixesByDigits = HashMap<String, List<String>>(prefixByDigitsMut.size * 2)
            for ((d, list) in prefixByDigitsMut) {
                list.sortByDescending { prefixFreqSum[it] ?: 0L }
                syllablePrefixesByDigits[d] = list
            }

            // Precompute top 32 common single characters (scanning 21k ints takes <0.5 ms)
            val topSingleCap = 32
            val topSingleIdx = IntArray(topSingleCap)
            val topSingleFreq = IntArray(topSingleCap)
            var topSingleCount = 0
            var minTopFreq = 0
            for (i in 0 until singleCount) {
                val eIdx = singleEntryIndices[i]
                val f = freqs[eIdx]
                if (topSingleCount == topSingleCap && f <= minTopFreq) continue
                // Insert into sorted small array (desc by freq)
                var pos = topSingleCount
                if (pos == topSingleCap) pos--
                while (pos > 0 && f > topSingleFreq[pos - 1]) {
                    topSingleFreq[pos] = topSingleFreq[pos - 1]
                    topSingleIdx[pos] = topSingleIdx[pos - 1]
                    pos--
                }
                topSingleFreq[pos] = f
                topSingleIdx[pos] = eIdx
                if (topSingleCount < topSingleCap) topSingleCount++
                minTopFreq = topSingleFreq[topSingleCount - 1]
            }
            val topCommonChars = ArrayList<String>(topSingleCount)
            val seenCommon = HashSet<String>(topSingleCount * 2)
            for (i in 0 until topSingleCount) {
                val eIdx = topSingleIdx[i]
                val w = String(wordBytes, wordOffsets[eIdx], wordOffsets[eIdx + 1] - wordOffsets[eIdx], Charsets.UTF_8)
                if (seenCommon.add(w)) topCommonChars.add(w)
            }

            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            runCatching {
                flogError { "yijian pinyin: loaded binary index ($entryCount entries, $sylCount syls) in ${elapsedMs}ms" }
            }

            return BinaryIndex(
                sylStrings = sylStrings,
                sylLengths = sylLengths,
                sylFreqSums = sylFreqSums,
                sylIdByText = sylIdByText,
                validSyllables = validSyllables,
                syllablesByDigits = syllablesByDigits,
                syllablePrefixesByDigits = syllablePrefixesByDigits,
                syllablePrefixKeys = syllablePrefixKeys,
                entryCount = entryCount,
                t9Keys = t9Keys,
                freqs = freqs,
                wordOffsets = wordOffsets,
                wordBytes = wordBytes,
                sylOffsets = sylOffsets,
                sylIds = sylIds,
                initKeys = initKeys,
                initOffsets = initOffsets,
                initEntryIndices = initEntryIndices,
                singleT9Keys = singleT9Keys,
                singleEntryIndices = singleEntryIndices,
                nextKeyCount = nextKeyCount,
                nextKeyOffsets = nextKeyOffsets,
                nextKeyBytes = nextKeyBytes,
                nextValGroupOffsets = nextValGroupOffsets,
                nextValStrOffsets = nextValStrOffsets,
                nextValBytes = nextValBytes,
                topCommonChars = topCommonChars,
            )
        }
    }

    private fun isStandaloneSyllable(syl: String, index: BinaryIndex): Boolean {
        if (syl.isEmpty()) return false
        if (syl.length == 1) {
            return syl == "a" || syl == "e" || syl == "o"
        }
        val id = index.sylIdByText[syl] ?: return false
        return index.sylFreqSums[id] > 0L
    }

    private fun getFuzzyCache(config: FuzzyPinyinConfig, index: BinaryIndex): FuzzyDigitCache? {
        if (!config.isActive) return null
        val cached = fuzzyCacheRef.get()
        if (cached != null && cached.config == config) return cached

        val valid = index.validSyllables
        val singleDigitAlts = HashMap<String, List<String>>(256)
        val singleKeyAlts = HashMap<Long, LongArray>(256)
        for ((digitKey, syls) in index.syllablesByDigits) {
            val altDigits = LinkedHashSet<String>()
            for (syl in syls) {
                if (!isStandaloneSyllable(syl, index)) continue
                for (expSyl in config.expandSyllable(syl, valid)) {
                    val expDigits = T9KeyMap.pinyinToDigits(expSyl)
                    if (expDigits.isNotEmpty() && expDigits != digitKey) {
                        altDigits.add(expDigits)
                    }
                }
            }
            if (altDigits.isNotEmpty()) {
                val list = altDigits.toList()
                singleDigitAlts[digitKey] = list
                if (digitKey.length <= MAX_T9_DIGITS) {
                    val longList = ArrayList<Long>(list.size)
                    for (ad in list) {
                        if (ad.length <= MAX_T9_DIGITS) longList.add(encodeDigits(ad))
                    }
                    if (longList.isNotEmpty()) {
                        singleKeyAlts[encodeDigits(digitKey)] = longList.toLongArray()
                    }
                }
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

        val built = FuzzyDigitCache(config, singleKeyAlts, singleDigitAlts, initAlts)
        fuzzyCacheRef.set(built)
        return built
    }

    // -------------------------------------------------------------------------
    // 26-key Full Pinyin API (zero extra RAM: searches the same binary index!)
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
        val t9Digits = T9KeyMap.pinyinToDigits(typed)
        if (t9Digits.isEmpty() || t9Digits.length > MAX_T9_DIGITS) return emptyList()

        val exactSingle = LinkedHashMap<String, Int>(32)
        val multi = LinkedHashMap<String, Int>(64)
        val prefixSingle = LinkedHashMap<String, Int>(32)

        fun addEntry(entryIdx: Int, exactSingleMatch: Boolean, weightScale: Double = 1.0) {
            val isSingle = index.wordCharCount(entryIdx) == 1
            val map = when {
                isSingle && exactSingleMatch -> exactSingle
                isSingle -> prefixSingle
                else -> multi
            }
            val word = index.decodeWord(entryIdx)
            val eff = (index.freqs[entryIdx] * weightScale).toInt().coerceAtLeast(1)
            map[word] = maxOf(map[word] ?: 0, eff)
        }

        val capTotal = limit * 4

        // 1. Exact full match
        val exactKey = encodeDigits(t9Digits)
        val exLo = lowerBoundLong(index.t9Keys, exactKey)
        val exHi = lowerBoundLong(index.t9Keys, exactKey + 1L)
        for (i in exLo until exHi) {
            if (exactSingle.size + multi.size + prefixSingle.size >= capTotal) break
            if (index.matchesCompactLatin(i, typed)) {
                addEntry(i, exactSingleMatch = true)
            }
        }

        // 2. Jianpin (initials) match
        if (typed.length in 2..6) {
            val initBucket = index.findInitBucketIndex(exactKey)
            if (initBucket >= 0) {
                val bStart = index.initOffsets[initBucket]
                val bEnd = index.initOffsets[initBucket + 1]
                for (p in bStart until bEnd) {
                    if (exactSingle.size + multi.size + prefixSingle.size >= capTotal) break
                    val eIdx = index.initEntryIndices[p]
                    if (index.matchesInitialsLatin(eIdx, typed)) {
                        addEntry(eIdx, exactSingleMatch = false)
                    }
                }
            }
        }

        // 3. Fuzzy 26-key expansion
        if (fuzzyConfig.isActive) {
            for (variant in expandLatinFuzzy(typed, fuzzyConfig, index)) {
                val vd = T9KeyMap.pinyinToDigits(variant)
                if (vd.isEmpty() || vd.length > MAX_T9_DIGITS) continue
                val vk = encodeDigits(vd)
                val vLo = lowerBoundLong(index.t9Keys, vk)
                val vHi = lowerBoundLong(index.t9Keys, vk + 1L)
                for (i in vLo until vHi) {
                    if (exactSingle.size + multi.size + prefixSingle.size >= capTotal) break
                    if (index.matchesCompactLatin(i, variant)) {
                        addEntry(i, exactSingleMatch = true, weightScale = 0.45)
                    }
                }
            }
        }

        // 4. Prefix matches (multi + single)
        if (t9Digits.length < MAX_T9_DIGITS) {
            val pfxHiKey = prefixUpperKey(exactKey, t9Digits.length)
            val pLo = exHi
            val pHi = lowerBoundLong(index.t9Keys, pfxHiKey)
            var scanned = 0
            for (i in pLo until pHi) {
                if (exactSingle.size + multi.size + prefixSingle.size >= capTotal) break
                if (scanned++ >= 4_000) break
                if (index.startsWithCompactLatin(i, typed)) {
                    addEntry(i, exactSingleMatch = false)
                }
            }
            if (typed.length <= 6) {
                val sLo = lowerBoundLong(index.singleT9Keys, exactKey)
                val sHi = lowerBoundLong(index.singleT9Keys, pfxHiKey)
                for (j in sLo until sHi) {
                    val eIdx = index.singleEntryIndices[j]
                    val syl = index.sylStrings[index.sylIds[index.sylOffsets[eIdx]].toInt() and 0xFFFF]
                    if (syl.startsWith(typed)) {
                        addEntry(eIdx, exactSingleMatch = (syl == typed))
                    }
                }
            }
        }

        val exactSorted = exactSingle.entries.sortedByDescending { it.value }.map { it.key }
        val multiSorted = multi.entries.sortedByDescending { it.value }.map { it.key }
        val prefixSorted = prefixSingle.entries.sortedByDescending { it.value }.map { it.key }
        return (exactSorted + multiSorted + prefixSorted).take(300)
    }

    private fun expandLatinFuzzy(
        compact: String,
        config: FuzzyPinyinConfig,
        index: BinaryIndex,
    ): List<String> {
        val valid = index.validSyllables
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
        return index.topCommonChars.take(limit)
    }

    // -------------------------------------------------------------------------
    // 9-key T9 Decoding Engine (Flat Binary Index + Viterbi Beam Search)
    // -------------------------------------------------------------------------

    private class ParsedT9Input(
        val digits: String,
        val forcedBreaks: BooleanArray,
        val hasForcedBreaks: Boolean,
        val trailingSep: Boolean,
        val effectivePinned: List<String>,
        val pinnedIsComplete: BooleanArray,
        val pinnedDigitSpans: List<IntRange>,
        val pinnedDigitLen: Int,
    )

    private fun parseT9Input(
        rawDigits: String,
        pinnedSyllables: List<String>,
        index: BinaryIndex,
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
        var hasForcedBreaks = false
        for (idx in breakIndices) {
            if (idx in 1 until n) {
                forcedBreaks[idx] = true
                hasForcedBreaks = true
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
        val pinnedIsComplete = BooleanArray(effectivePinned.size) { i ->
            isStandaloneSyllable(effectivePinned[i], index)
        }

        return ParsedT9Input(
            digits = digits,
            forcedBreaks = forcedBreaks,
            hasForcedBreaks = hasForcedBreaks,
            trailingSep = trailingSep,
            effectivePinned = effectivePinned,
            pinnedIsComplete = pinnedIsComplete,
            pinnedDigitSpans = spans,
            pinnedDigitLen = offset,
        )
    }

    /** Zero-allocation constraint check directly against an entry's syllable ID slice. */
    private fun matchesConstraints(
        entryIdx: Int,
        startPos: Int,
        parsed: ParsedT9Input,
        index: BinaryIndex,
        requireEndBoundaryAtInputEnd: Boolean = false,
    ): Boolean {
        if (!parsed.hasForcedBreaks &&
            parsed.effectivePinned.isEmpty() &&
            !(requireEndBoundaryAtInputEnd && parsed.trailingSep)
        ) {
            return true
        }
        val n = parsed.digits.length
        var pos = startPos
        var pinIdx = 0
        val pinCount = parsed.pinnedDigitSpans.size
        while (pinIdx < pinCount && parsed.pinnedDigitSpans[pinIdx].last < startPos) {
            pinIdx++
        }

        val sStart = index.sylOffsets[entryIdx]
        val sEnd = index.sylOffsets[entryIdx + 1]
        for (k in sStart until sEnd) {
            val sid = index.sylIds[k].toInt() and 0xFFFF
            val sylEnd = pos + index.sylLengths[sid]

            if (parsed.hasForcedBreaks) {
                val checkLimit = minOf(sylEnd, n)
                for (b in (pos + 1) until checkLimit) {
                    if (parsed.forcedBreaks[b]) return false
                }
            }
            if (requireEndBoundaryAtInputEnd && parsed.trailingSep && pos < n && sylEnd > n) {
                return false
            }

            while (pinIdx < pinCount) {
                val span = parsed.pinnedDigitSpans[pinIdx]
                if (span.first >= sylEnd) break
                val pin = parsed.effectivePinned[pinIdx]
                val syl = index.sylStrings[sid]
                if (parsed.pinnedIsComplete[pinIdx]) {
                    if (span.first != pos || span.last + 1 != sylEnd || syl != pin) return false
                } else {
                    if (span.first != pos || !syl.startsWith(pin)) return false
                }
                pinIdx++
            }
            pos = sylEnd
        }

        if (pinIdx < pinCount) {
            val span = parsed.pinnedDigitSpans[pinIdx]
            if (pos > span.first && pos <= span.last) return false
        }
        return true
    }

    /** Constraint check for user-learned phrases stored as apostrophe-separated strings. */
    private fun matchesConstraintsStr(
        syllablePinyin: String,
        startPos: Int,
        parsed: ParsedT9Input,
    ): Boolean {
        if (!parsed.hasForcedBreaks && parsed.effectivePinned.isEmpty()) return true
        val n = parsed.digits.length
        var pos = startPos
        var sylStart = 0
        var pinIdx = 0
        val pinCount = parsed.pinnedDigitSpans.size
        while (pinIdx < pinCount && parsed.pinnedDigitSpans[pinIdx].last < startPos) {
            pinIdx++
        }
        val len = syllablePinyin.length
        while (sylStart < len) {
            val nextSep = syllablePinyin.indexOf('\'', sylStart).let { if (it < 0) len else it }
            val syl = syllablePinyin.substring(sylStart, nextSep)
            val sylEnd = pos + syl.length
            if (parsed.hasForcedBreaks) {
                val checkLimit = minOf(sylEnd, n)
                for (b in (pos + 1) until checkLimit) {
                    if (parsed.forcedBreaks[b]) return false
                }
            }
            while (pinIdx < pinCount) {
                val span = parsed.pinnedDigitSpans[pinIdx]
                if (span.first >= sylEnd) break
                val pin = parsed.effectivePinned[pinIdx]
                if (parsed.pinnedIsComplete[pinIdx]) {
                    if (span.first != pos || span.last + 1 != sylEnd || syl != pin) return false
                } else {
                    if (span.first != pos || !syl.startsWith(pin)) return false
                }
                pinIdx++
            }
            pos = sylEnd
            sylStart = nextSep + 1
        }
        if (pinIdx < pinCount) {
            val span = parsed.pinnedDigitSpans[pinIdx]
            if (pos > span.first && pos <= span.last) return false
        }
        return true
    }

    /** Zero-allocation jianpin constraint check against syllable IDs. */
    private fun matchesJianpinConstraints(
        entryIdx: Int,
        startPos: Int,
        parsed: ParsedT9Input,
        index: BinaryIndex,
    ): Boolean {
        if (parsed.effectivePinned.isEmpty()) return true
        val sStart = index.sylOffsets[entryIdx]
        val sEnd = index.sylOffsets[entryIdx + 1]
        var pinIdx = 0
        val pinCount = parsed.pinnedDigitSpans.size
        var digitPos = startPos
        for (k in sStart until sEnd) {
            while (pinIdx < pinCount && parsed.pinnedDigitSpans[pinIdx].last < digitPos) {
                pinIdx++
            }
            if (pinIdx < pinCount) {
                val span = parsed.pinnedDigitSpans[pinIdx]
                val pin = parsed.effectivePinned[pinIdx]
                if (digitPos in span) {
                    val syl = index.sylStrings[index.sylIds[k].toInt() and 0xFFFF]
                    if (pin.length == 1) {
                        if (!syl.startsWith(pin)) return false
                    } else if (parsed.pinnedIsComplete[pinIdx]) {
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
        index: BinaryIndex,
        fuzzyCache: FuzzyDigitCache,
    ): List<Pair<String, Int>> {
        val digits = parsed.digits
        val n = digits.length
        if (n == 0 || n > MAX_T9_DIGITS || parsed.effectivePinned.isNotEmpty()) return emptyList()

        val segs = ArrayList<List<String>>(6)
        fun dfs(pos: Int, cur: MutableList<String>) {
            if (segs.size >= 6) return
            if (pos == n) {
                segs.add(cur.toList())
                return
            }
            if (cur.size >= 4) return
            var maxEnd = minOf(n, pos + 6)
            if (parsed.hasForcedBreaks) {
                for (b in (pos + 1) until maxEnd) {
                    if (parsed.forcedBreaks[b]) {
                        maxEnd = b
                        break
                    }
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
                        if (totalDiff <= 2 && pref.length + opt.length <= MAX_T9_DIGITS) {
                            next.add((pref + opt) to totalDiff)
                            if (next.size >= 24) break
                        }
                    }
                    if (next.size >= 24) break
                }
                combos = next
            }
            for ((variant, diff) in combos) {
                if (diff > 0 && variant != digits && variant.length <= MAX_T9_DIGITS) {
                    val prev = out[variant]
                    if (prev == null || diff < prev) out[variant] = diff
                }
            }
        }
        return out.entries.map { it.key to it.value }
    }

    private class BeamNode(
        val text: String,
        val pinyin: String,
        val score: Double,
        val segments: Int,
    )

    private fun wordTransitionScore(
        wordLen: Int,
        freq: Int,
        userBoost: Int,
        penalty: Double = 0.0,
        cohesionScale: Double = PHRASE_COHESION_BONUS,
    ): Double {
        val effFreq = freq.toLong() + userBoost.toLong()
        val effCohesion = if (wordLen > 1 && effFreq < 20L) cohesionScale * 0.4 else cohesionScale
        return ln(effFreq.toDouble() + 1.0) - LOG_TOTAL_TOKENS +
            (wordLen - 1) * effCohesion - penalty
    }

    /**
     * Offline bigram bonus combining user personal bigram memory and Section 5 next-word index
     * (zero extra RAM). Skips instantly when [prevText] does not end with a CJK character.
     */
    private fun bigramBonus(
        prevText: String,
        word: String,
        index: BinaryIndex,
        userFreq: UserWordFrequency?,
    ): Double {
        if (prevText.isEmpty() || word.isEmpty()) return 0.0
        val lastCh = prevText[prevText.length - 1]
        if (lastCh.code < 0x4E00) return 0.0
        var bonus = 0.0
        if (userFreq != null) {
            val userNext = userFreq.predictNext(prevText, limit = 8)
            for ((uWord, count) in userNext) {
                if (uWord == word) {
                    bonus = maxOf(bonus, 2.2 + ln((count + 1).toDouble()) * 0.4)
                    break
                }
            }
        }
        if (prevText.length >= 2) {
            val r2 = index.nextWordRank(prevText.takeLast(2), word)
            if (r2 in 0..7) {
                bonus = maxOf(bonus, 1.8 - r2 * 0.14)
            } else if (r2 >= 8) {
                bonus = maxOf(bonus, 0.7)
            }
        }
        val r1 = index.nextWordRank(prevText.takeLast(1), word)
        if (r1 in 0..7) {
            bonus = maxOf(bonus, 1.1 - r1 * 0.09)
        } else if (r1 >= 8) {
            bonus = maxOf(bonus, 0.4)
        }
        return bonus
    }

    /**
     * Viterbi beam search decoding arbitrary-length T9 digit sequences into full sentences,
     * using incremental Long keys, offline bigram context, and binary search.
     */
    private fun decodeSentenceBeam(
        parsed: ParsedT9Input,
        index: BinaryIndex,
        userFreq: UserWordFrequency?,
        fuzzyCache: FuzzyDigitCache?,
        contextBefore: String = "",
    ): List<Pair<T9Candidate, Double>> {
        val digits = parsed.digits
        val n = digits.length
        if (n == 0) return emptyList()

        val hasUserBoosts = userFreq != null && userFreq.hasWordBoosts
        val hasLearned = userFreq != null && userFreq.hasLearnedPhrases

        val dp = Array<ArrayList<BeamNode>>(n + 1) { ArrayList(BEAM_WIDTH) }
        dp[0].add(BeamNode(text = "", pinyin = "", score = 0.0, segments = 0))

        fun pushNode(pos: Int, node: BeamNode) {
            val bucket = dp[pos]
            for (idx in bucket.indices) {
                if (bucket[idx].text == node.text) {
                    if (node.score > bucket[idx].score) {
                        bucket[idx] = node
                        bucket.sortByDescending { it.score }
                    }
                    return
                }
            }
            if (bucket.size < BEAM_WIDTH) {
                bucket.add(node)
                bucket.sortByDescending { it.score }
            } else if (node.score > bucket[bucket.lastIndex].score) {
                bucket[bucket.lastIndex] = node
                bucket.sortByDescending { it.score }
            }
        }

        for (pos in 0 until n) {
            val beam = dp[pos]
            if (beam.isEmpty()) continue
            val maxEnd = minOf(n, pos + MAX_T9_DIGITS)
            var keyPrefix = 0L

            // 1. Exact dictionary + user-learned + fuzzy + jianpin transitions covering [pos, end)
            for (end in (pos + 1)..maxEnd) {
                val spanLen = end - pos
                keyPrefix = keyPrefix * 10L + (digits[end - 1] - '0')
                val exactKey = keyPrefix * POW10[MAX_T9_DIGITS - spanLen]

                // 1a. User-learned phrases at [pos, end)
                if (hasLearned) {
                    val learned = userFreq.learnedPhrasesFor(digits.substring(pos, end))
                    for (lp in learned) {
                        if (!matchesConstraintsStr(lp.syllablePinyin, pos, parsed)) continue
                        val boost = if (hasUserBoosts) userFreq.boostFor(lp.word) else 0
                        val gain = wordTransitionScore(lp.word.length, 80_000 + lp.count * 40_000, boost)
                        for (prev in beam) {
                            val prevCtx = if (prev.text.isEmpty()) contextBefore else prev.text
                            val bg = bigramBonus(prevCtx, lp.word, index, userFreq)
                            pushNode(
                                end,
                                BeamNode(
                                    text = prev.text + lp.word,
                                    pinyin = if (prev.pinyin.isEmpty()) lp.syllablePinyin else "${prev.pinyin}'${lp.syllablePinyin}",
                                    score = prev.score + gain + bg,
                                    segments = prev.segments + 1,
                                ),
                            )
                        }
                    }
                }

                // 1b. Static dictionary entries at [pos, end) via O(log N) binary search
                val lo = lowerBoundLong(index.t9Keys, exactKey)
                val hi = if (lo < index.entryCount && index.t9Keys[lo] == exactKey) {
                    lowerBoundLong(index.t9Keys, exactKey + 1L)
                } else {
                    lo
                }
                if (lo < hi) {
                    var added = 0
                    val cap = if (spanLen <= 6) 6 else 4
                    val scanLimit = if (hasUserBoosts) minOf(hi, lo + 32) else hi
                    for (i in lo until scanLimit) {
                        if (!matchesConstraints(i, pos, parsed, index)) continue
                        val word = index.decodeWord(i)
                        val boost = if (hasUserBoosts) userFreq.boostFor(word) else 0
                        if (added >= cap && boost == 0) {
                            if (!hasUserBoosts) break else continue
                        }
                        val py = index.decodePinyin(i)
                        val gain = wordTransitionScore(index.wordCharCount(i), index.freqs[i], boost)
                        for (prev in beam) {
                            val prevCtx = if (prev.text.isEmpty()) contextBefore else prev.text
                            val bg = bigramBonus(prevCtx, word, index, userFreq)
                            pushNode(
                                end,
                                BeamNode(
                                    text = prev.text + word,
                                    pinyin = if (prev.pinyin.isEmpty()) py else "${prev.pinyin}'$py",
                                    score = prev.score + gain + bg,
                                    segments = prev.segments + 1,
                                ),
                            )
                        }
                        added++
                        if (!hasUserBoosts && added >= cap) break
                    }
                }

                // 1c. Fuzzy single-syllable transitions inside sentences
                if (fuzzyCache != null && spanLen in 1..6 && parsed.effectivePinned.isEmpty()) {
                    val altKeys = fuzzyCache.singleKeyAlts[exactKey]
                    if (altKeys != null) {
                        for (altKey in altKeys) {
                            val sLo = lowerBoundLong(index.singleT9Keys, altKey)
                            if (sLo >= index.singleT9Keys.size || index.singleT9Keys[sLo] != altKey) continue
                            val sHi = minOf(lowerBoundLong(index.singleT9Keys, altKey + 1L), sLo + 3)
                            for (j in sLo until sHi) {
                                val eIdx = index.singleEntryIndices[j]
                                val word = index.decodeWord(eIdx)
                                val py = index.decodePinyin(eIdx)
                                val boost = if (hasUserBoosts) userFreq.boostFor(word) else 0
                                val gain = wordTransitionScore(1, index.freqs[eIdx], boost, penalty = FUZZY_SYLLABLE_PENALTY)
                                for (prev in beam) {
                                    val prevCtx = if (prev.text.isEmpty()) contextBefore else prev.text
                                    val bg = bigramBonus(prevCtx, word, index, userFreq)
                                    pushNode(
                                        end,
                                        BeamNode(
                                            text = prev.text + word,
                                            pinyin = if (prev.pinyin.isEmpty()) py else "${prev.pinyin}'$py",
                                            score = prev.score + gain + bg,
                                            segments = prev.segments + 1,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }

                // 1d. Jianpin transitions for short 2..3 digit spans inside a sentence
                if (spanLen in 2..3 && lo == hi) {
                    val bucketIdx = index.findInitBucketIndex(exactKey)
                    if (bucketIdx >= 0) {
                        val bStart = index.initOffsets[bucketIdx]
                        val bEnd = index.initOffsets[bucketIdx + 1]
                        var added = 0
                        for (p in bStart until bEnd) {
                            val eIdx = index.initEntryIndices[p]
                            if (!matchesJianpinConstraints(eIdx, pos, parsed, index)) continue
                            val word = index.decodeWord(eIdx)
                            val py = index.decodePinyin(eIdx)
                            val boost = if (hasUserBoosts) userFreq.boostFor(word) else 0
                            val gain = wordTransitionScore(
                                wordLen = index.wordCharCount(eIdx),
                                freq = index.freqs[eIdx],
                                userBoost = boost,
                                penalty = JIANPIN_PENALTY,
                                cohesionScale = 0.0,
                            )
                            for (prev in beam) {
                                val prevCtx = if (prev.text.isEmpty()) contextBefore else prev.text
                                val bg = bigramBonus(prevCtx, word, index, userFreq)
                                pushNode(
                                    end,
                                    BeamNode(
                                        text = prev.text + word,
                                        pinyin = if (prev.pinyin.isEmpty()) py else "${prev.pinyin}'$py",
                                        score = prev.score + gain + bg,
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

            // 2. Trailing incomplete syllable at the very end [pos, n)
            val tailLen = n - pos
            if (tailLen in 1..6 && !parsed.trailingSep) {
                val tailKey = encodeDigitsSlice(digits, pos, n)
                if (index.syllablePrefixKeys.contains(tailKey)) {
                    val hiKey = prefixUpperKey(tailKey, tailLen)
                    val sLo = lowerBoundLong(index.singleT9Keys, tailKey + 1L)
                    val sHi = lowerBoundLong(index.singleT9Keys, hiKey)
                    // Pick top 4 highest-frequency matching single chars across the prefix range
                    val topIdx = IntArray(4)
                    val topFreq = IntArray(4)
                    var topCount = 0
                    var minF = 0
                    for (j in sLo until sHi) {
                        val eIdx = index.singleEntryIndices[j]
                        val f = index.freqs[eIdx]
                        if (topCount == 4 && f <= minF) continue
                        if (!matchesConstraints(eIdx, pos, parsed, index)) continue
                        var insertPos = topCount
                        if (insertPos == 4) insertPos--
                        while (insertPos > 0 && f > topFreq[insertPos - 1]) {
                            topFreq[insertPos] = topFreq[insertPos - 1]
                            topIdx[insertPos] = topIdx[insertPos - 1]
                            insertPos--
                        }
                        topFreq[insertPos] = f
                        topIdx[insertPos] = eIdx
                        if (topCount < 4) topCount++
                        minF = topFreq[topCount - 1]
                    }
                    for (t in 0 until topCount) {
                        val eIdx = topIdx[t]
                        val word = index.decodeWord(eIdx)
                        val py = index.decodePinyin(eIdx)
                        val boost = if (hasUserBoosts) userFreq.boostFor(word) else 0
                        val gain = wordTransitionScore(1, index.freqs[eIdx], boost, penalty = PREFIX_PENALTY)
                        for (prev in beam) {
                            val prevCtx = if (prev.text.isEmpty()) contextBefore else prev.text
                            val bg = bigramBonus(prevCtx, word, index, userFreq)
                            pushNode(
                                n,
                                BeamNode(
                                    text = prev.text + word,
                                    pinyin = if (prev.pinyin.isEmpty()) py else "${prev.pinyin}'$py",
                                    score = prev.score + gain + bg,
                                    segments = prev.segments + 1,
                                ),
                            )
                        }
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
     * with optional [pinnedSyllables], [fuzzyConfig], and preceding editor [contextBefore].
     */
    fun queryT9(
        rawDigits: String,
        pinnedSyllables: List<String> = emptyList(),
        limit: Int = 80,
        userFreq: UserWordFrequency? = null,
        fuzzyConfig: FuzzyPinyinConfig = FuzzyPinyinConfig.Disabled,
        contextBefore: String = "",
    ): T9QueryResult {
        if (rawDigits.isEmpty()) return T9QueryResult.Empty
        val index = indexRef.get() ?: run {
            preload()
            return T9QueryResult.Empty
        }

        val parsed = parseT9Input(rawDigits, pinnedSyllables, index)
        val digits = parsed.digits
        val n = digits.length
        if (n == 0) return T9QueryResult.Empty

        val cleanContext = contextBefore.trimEnd().takeLast(8)
        val hasUserBoosts = userFreq != null && userFreq.hasWordBoosts
        val fuzzyCache = getFuzzyCache(fuzzyConfig, index)
        val scored = LinkedHashMap<String, Pair<T9Candidate, Double>>(limit * 2)

        fun offer(cand: T9Candidate, score: Double) {
            val prev = scored[cand.word]
            if (prev == null || score > prev.second) {
                scored[cand.word] = cand to score
            }
        }

        val syllableSupport = HashMap<String, Double>(32)
        fun recordSyllableSupportStr(pinyin: String, score: Double) {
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

        fun recordSyllableSupportEntry(entryIdx: Int, score: Double) {
            val unpinnedOffset = parsed.pinnedDigitLen
            if (unpinnedOffset >= n) return
            var dPos = 0
            val sStart = index.sylOffsets[entryIdx]
            val sEnd = index.sylOffsets[entryIdx + 1]
            for (k in sStart until sEnd) {
                val sid = index.sylIds[k].toInt() and 0xFFFF
                if (dPos == unpinnedOffset) {
                    val syl = index.sylStrings[sid]
                    val existing = syllableSupport[syl]
                    if (existing == null || score > existing) {
                        syllableSupport[syl] = score
                    }
                    return
                }
                dPos += index.sylLengths[sid]
                if (dPos > unpinnedOffset) return
            }
        }

        // 1. User-learned exact full phrases (highest priority if learned)
        if (userFreq != null && userFreq.hasLearnedPhrases) {
            for (lp in userFreq.learnedPhrasesFor(digits)) {
                if (!matchesConstraintsStr(lp.syllablePinyin, 0, parsed)) continue
                val s = 128.0 + ln((lp.count + 1).toDouble()) * 5.0
                offer(T9Candidate(lp.word, lp.syllablePinyin, n, isExactFull = true), s)
                recordSyllableSupportStr(lp.syllablePinyin, s)
            }
        }

        // 2. Exact full T9 matches from binary index (pre-sorted by freq DESC!)
        val fullKey = if (n <= MAX_T9_DIGITS) encodeDigits(digits) else -1L
        val exactLo = if (fullKey >= 0L) lowerBoundLong(index.t9Keys, fullKey) else 0
        val exactHi = if (fullKey >= 0L && exactLo < index.entryCount && index.t9Keys[exactLo] == fullKey) {
            lowerBoundLong(index.t9Keys, fullKey + 1L)
        } else {
            exactLo
        }
        var bestExactMultiFreq = 0
        if (exactLo < exactHi) {
            var matched = 0
            for (i in exactLo until exactHi) {
                if (!matchesConstraints(i, 0, parsed, index)) continue
                val word = index.decodeWord(i)
                val boost = if (hasUserBoosts) userFreq.boostFor(word) else 0
                if (matched >= 80 && boost == 0) {
                    if (!hasUserBoosts) break else continue
                }
                val rawFreq = index.freqs[i]
                val effFreq = rawFreq.toLong() + boost.toLong()
                val wordLen = index.wordCharCount(i)
                if (wordLen >= 2 && rawFreq > bestExactMultiFreq) {
                    bestExactMultiFreq = rawFreq
                }
                val bonus = when {
                    wordLen == 1 -> 95.0
                    effFreq < 20L -> 94.0
                    else -> 96.2
                }
                val ctxBonus = if (cleanContext.isNotEmpty()) {
                    bigramBonus(cleanContext, word, index, userFreq)
                } else {
                    0.0
                }
                val s = bonus + ln(effFreq.toDouble() + 1.0) + ctxBonus
                offer(T9Candidate(word, index.decodePinyin(i), n, isExactFull = true), s)
                recordSyllableSupportEntry(i, s)
                matched++
            }
        }

        // 2b. Fuzzy full T9 matches (when Fuzzy Pinyin is enabled)
        if (fuzzyCache != null) {
            val fuzzyVariants = generateFuzzyT9FullVariants(parsed, index, fuzzyCache)
            for ((variantDigits, diffCount) in fuzzyVariants) {
                val vk = encodeDigits(variantDigits)
                val vLo = lowerBoundLong(index.t9Keys, vk)
                if (vLo >= index.entryCount || index.t9Keys[vLo] != vk) continue
                val vHi = minOf(lowerBoundLong(index.t9Keys, vk + 1L), vLo + 12)
                val fuzzyPenalty = diffCount * FUZZY_SYLLABLE_PENALTY
                for (i in vLo until vHi) {
                    val word = index.decodeWord(i)
                    val boost = if (hasUserBoosts) userFreq.boostFor(word) else 0
                    val effFreq = index.freqs[i].toLong() + boost.toLong()
                    val bonus = if (index.wordCharCount(i) > 1) 96.0 else 94.5
                    val s = bonus + ln(effFreq.toDouble() + 1.0) - fuzzyPenalty
                    offer(T9Candidate(word, index.decodePinyin(i), n, isExactFull = true), s)
                }
            }
        }

        // 2c. Seamless mixed EN/ZH vocabulary directly in 9-key (e.g. "436464" -> Gemini, "2467" -> BIOS)
        if (parsed.effectivePinned.isEmpty() && !parsed.hasForcedBreaks) {
            for (enWord in T9MixedEnglishLexicon.exactMatches(digits)) {
                val boost = if (hasUserBoosts) userFreq.boostFor(enWord.display) else 0
                val s = 98.5 + (enWord.weight - 70) * 0.38 + ln(boost.toDouble() + 1.0)
                offer(T9Candidate(enWord.display, enWord.display.lowercase(), n, isExactFull = true), s)
            }
            if (n in 3..10 && !parsed.trailingSep) {
                for (enWord in T9MixedEnglishLexicon.prefixMatches(digits, limit = 3)) {
                    val extra = enWord.digits.length - n
                    val boost = if (hasUserBoosts) userFreq.boostFor(enWord.display) else 0
                    val base = if (n >= 4) 97.2 else 92.5
                    val s = base + (enWord.weight - 70) * 0.30 - extra * 0.7 + ln(boost.toDouble() + 1.0)
                    offer(T9Candidate(enWord.display, enWord.display.lowercase(), n), s)
                }
            }
        }

        // 2d. 1-key spatial neighbor typo correction (pure Long arithmetic, zero String allocs)
        //     Activates when no strong multi-char exact match was found (e.g. "64425" -> 你好).
        if (n in 4..12 && bestExactMultiFreq < 5_000 &&
            parsed.effectivePinned.isEmpty() && !parsed.hasForcedBreaks && fullKey >= 0L
        ) {
            for (pos in 0 until n) {
                val origDigit = digits[pos]
                val neighbors = T9KeyMap.adjacentDigits(origDigit)
                if (neighbors.isEmpty()) continue
                val placeValue = POW10[MAX_T9_DIGITS - 1 - pos]
                for (k in 0 until neighbors.length) {
                    val adj = neighbors[k]
                    val altKey = fullKey + (adj - origDigit) * placeValue
                    val aLo = lowerBoundLong(index.t9Keys, altKey)
                    if (aLo >= index.entryCount || index.t9Keys[aLo] != altKey) continue
                    val aHi = minOf(lowerBoundLong(index.t9Keys, altKey + 1L), aLo + 6)
                    for (i in aLo until aHi) {
                        val rawFreq = index.freqs[i]
                        if (rawFreq < 500 || index.wordCharCount(i) < 2) continue
                        val word = index.decodeWord(i)
                        val boost = if (hasUserBoosts) userFreq.boostFor(word) else 0
                        val s = 91.5 + ln(rawFreq.toDouble() + boost.toDouble() + 1.0)
                        offer(T9Candidate(word, index.decodePinyin(i), n, isExactFull = true), s)
                    }
                }
            }
        }

        // 3. Viterbi whole-sentence beam decoding (with offline bigram + surrounding context)
        val beamResults = decodeSentenceBeam(parsed, index, userFreq, fuzzyCache, cleanContext)
        for ((cand, beamScore) in beamResults) {
            val rankScore = 113.0 + beamScore
            offer(cand, rankScore)
            recordSyllableSupportStr(cand.pinyin, rankScore)
        }

        // 4. Jianpin (initials) exact match for 2..6 digits (+ fuzzy initial equivalents)
        if (n in 2..6 && !parsed.trailingSep) {
            val initBucket = index.findInitBucketIndex(fullKey)
            if (initBucket >= 0) {
                val bStart = index.initOffsets[initBucket]
                val bEnd = index.initOffsets[initBucket + 1]
                val base = if (n == 2) 93.4 else 91.5
                for (p in bStart until bEnd) {
                    val eIdx = index.initEntryIndices[p]
                    if (!matchesJianpinConstraints(eIdx, 0, parsed, index)) continue
                    val word = index.decodeWord(eIdx)
                    val boost = if (hasUserBoosts) userFreq.boostFor(word) else 0
                    val effFreq = index.freqs[eIdx].toLong() + boost.toLong()
                    val s = base + ln(effFreq.toDouble() + 1.0)
                    offer(T9Candidate(word, index.decodePinyin(eIdx), n, isExactFull = true), s)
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
                    val altBucket = index.findInitBucketIndex(encodeDigits(altInit))
                    if (altBucket < 0) continue
                    val bStart = index.initOffsets[altBucket]
                    val bEnd = minOf(index.initOffsets[altBucket + 1], bStart + 8)
                    for (p in bStart until bEnd) {
                        val eIdx = index.initEntryIndices[p]
                        val word = index.decodeWord(eIdx)
                        val boost = if (hasUserBoosts) userFreq.boostFor(word) else 0
                        val effFreq = index.freqs[eIdx].toLong() + boost.toLong()
                        val s = 90.0 + ln(effFreq.toDouble() + 1.0)
                        offer(T9Candidate(word, index.decodePinyin(eIdx), n, isExactFull = true), s)
                    }
                }
            }
        }

        // 5. Prefix full-T9 matches (e.g. "946644" -> "中国", "7464269" -> "平安夜")
        //    Scans primitive freqs[] directly and ONLY decodes UTF-8 strings for the top winners!
        if (n in 2..14) {
            val hiKey = prefixUpperKey(fullKey, n)
            val pLo = exactHi
            val pHi = lowerBoundLong(index.t9Keys, hiKey)
            val maxScan = if (n == 2) MAX_PREFIX_SCAN_SHORT else MAX_PREFIX_SCAN_LONG
            val scanEnd = minOf(pHi, pLo + maxScan)

            val topIdx = IntArray(MAX_PREFIX_WINNERS)
            val topScore = DoubleArray(MAX_PREFIX_WINNERS)
            var topCount = 0
            var minTopScore = -1e9
            var minFreqCut = 0

            for (i in pLo until scanEnd) {
                val rawFreq = index.freqs[i]
                if (!hasUserBoosts && topCount == MAX_PREFIX_WINNERS && rawFreq < minFreqCut) {
                    continue
                }
                if (!matchesConstraints(i, 0, parsed, index, requireEndBoundaryAtInputEnd = true)) continue
                val extraDigits = index.t9DigitLen(i) - n
                if (extraDigits <= 0) continue
                val wordLen = index.wordCharCount(i)
                val base = if (wordLen > 1) 92.5 else 80.0
                val effFreq = if (hasUserBoosts) {
                    rawFreq.toLong() + userFreq.boostFor(index.decodeWord(i)).toLong()
                } else {
                    rawFreq.toLong()
                }
                val s = base + ln(effFreq.toDouble() + 1.0) - extraDigits * 0.9
                if (topCount == MAX_PREFIX_WINNERS && s <= minTopScore) continue

                var ins = topCount
                if (ins == MAX_PREFIX_WINNERS) ins--
                while (ins > 0 && s > topScore[ins - 1]) {
                    topScore[ins] = topScore[ins - 1]
                    topIdx[ins] = topIdx[ins - 1]
                    ins--
                }
                topScore[ins] = s
                topIdx[ins] = i
                if (topCount < MAX_PREFIX_WINNERS) topCount++
                minTopScore = topScore[topCount - 1]
                if (!hasUserBoosts && topCount == MAX_PREFIX_WINNERS) {
                    // Safe lower bound on required freq (best-case base=92.5, extraDigits=1 -> -0.9)
                    val expArg = minTopScore - 91.6
                    minFreqCut = if (expArg > 0.0) exp(expArg).toInt() else 0
                }
            }
            for (t in 0 until topCount) {
                val eIdx = topIdx[t]
                val s = topScore[t]
                offer(T9Candidate(index.decodeWord(eIdx), index.decodePinyin(eIdx), n), s)
                recordSyllableSupportEntry(eIdx, s)
            }
        }

        // 6. Single-character prefix matches when input is short (1..5 digits), e.g. "9466" -> "中"
        if (n <= 5 && !parsed.trailingSep) {
            val hiKey = prefixUpperKey(fullKey, n)
            val sLo = lowerBoundLong(index.singleT9Keys, fullKey + 1L)
            val sHi = lowerBoundLong(index.singleT9Keys, hiKey)

            val topIdx = IntArray(MAX_SINGLE_PREFIX_WINNERS)
            val topScore = DoubleArray(MAX_SINGLE_PREFIX_WINNERS)
            var topCount = 0
            var minTopScore = -1e9

            for (j in sLo until sHi) {
                val eIdx = index.singleEntryIndices[j]
                if (!matchesConstraints(eIdx, 0, parsed, index)) continue
                val gap = index.t9DigitLen(eIdx) - n
                if (gap <= 0) continue
                val base = if (gap == 1) 93.0 else 82.0
                val effFreq = if (hasUserBoosts) {
                    index.freqs[eIdx].toLong() + userFreq.boostFor(index.decodeWord(eIdx)).toLong()
                } else {
                    index.freqs[eIdx].toLong()
                }
                val s = base + ln(effFreq.toDouble() + 1.0) - gap * 0.6
                if (topCount == MAX_SINGLE_PREFIX_WINNERS && s <= minTopScore) continue

                var ins = topCount
                if (ins == MAX_SINGLE_PREFIX_WINNERS) ins--
                while (ins > 0 && s > topScore[ins - 1]) {
                    topScore[ins] = topScore[ins - 1]
                    topIdx[ins] = topIdx[ins - 1]
                    ins--
                }
                topScore[ins] = s
                topIdx[ins] = eIdx
                if (topCount < MAX_SINGLE_PREFIX_WINNERS) topCount++
                minTopScore = topScore[topCount - 1]
            }
            for (t in 0 until topCount) {
                val eIdx = topIdx[t]
                val s = topScore[t]
                offer(T9Candidate(index.decodeWord(eIdx), index.decodePinyin(eIdx), n), s)
                recordSyllableSupportEntry(eIdx, s)
            }
        }

        // 7. Progressive / partial-prefix candidates (step-by-step selection)
        if (n >= 3) {
            val maxPrefix = minOf(n - 1, 16)
            for (prefixLen in maxPrefix downTo 1) {
                if (parsed.pinnedDigitLen in 1 until n && prefixLen < parsed.pinnedDigitLen) continue
                val pKey = encodeDigitsSlice(digits, 0, prefixLen)
                val pLo = lowerBoundLong(index.t9Keys, pKey)
                if (pLo >= index.entryCount || index.t9Keys[pLo] != pKey) continue
                val pHi = lowerBoundLong(index.t9Keys, pKey + 1L)
                var count = 0
                val cap = if (prefixLen <= 6) 10 else 3
                val coverageBonus = (prefixLen.toDouble() / n.toDouble()) * 14.0
                for (i in pLo until pHi) {
                    if (!matchesConstraints(i, 0, parsed, index)) continue
                    val word = index.decodeWord(i)
                    val boost = if (hasUserBoosts) userFreq.boostFor(word) else 0
                    val effFreq = index.freqs[i].toLong() + boost.toLong()
                    val multiBonus = if (index.wordCharCount(i) > 1) 4.0 else 0.0
                    val s = 50.0 + coverageBonus + multiBonus + ln(effFreq.toDouble() + 1.0)
                    offer(T9Candidate(word, index.decodePinyin(i), consumedDigits = prefixLen), s)
                    recordSyllableSupportEntry(i, s)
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

    private fun computeLeadingSyllables(
        parsed: ParsedT9Input,
        index: BinaryIndex,
        syllableSupport: Map<String, Double>,
    ): List<String> {
        val n = parsed.digits.length
        val lastPin = parsed.effectivePinned.lastOrNull()
        val expandingIncompletePin = lastPin != null && !parsed.pinnedIsComplete[parsed.effectivePinned.lastIndex]
        val start = if (expandingIncompletePin) {
            parsed.pinnedDigitSpans.last().first
        } else {
            parsed.pinnedDigitLen
        }
        if (start >= n) return emptyList()

        var maxEnd = minOf(n, start + 6)
        if (parsed.hasForcedBreaks) {
            for (b in (start + 1) until maxEnd) {
                if (parsed.forcedBreaks[b]) {
                    maxEnd = b
                    break
                }
            }
        }

        val rem = parsed.digits.substring(start, maxEnd)
        val completeRanked = LinkedHashMap<String, Double>()
        val prefixFallback = LinkedHashMap<String, Double>()

        for (len in rem.length downTo 1) {
            val sub = rem.substring(0, len)
            val tailAfter = start + len
            val tailValid = tailAfter == n ||
                index.syllablePrefixKeys.contains(encodeDigitsSlice(parsed.digits, tailAfter, tailAfter + 1))

            val complete = index.syllablesByDigits[sub]
            if (complete != null && tailValid) {
                for (syl in complete) {
                    if (!isStandaloneSyllable(syl, index)) continue
                    if (expandingIncompletePin && (!syl.startsWith(lastPin) || syl == lastPin)) continue
                    val support = syllableSupport[syl] ?: 0.0
                    val sylId = index.sylIdByText[syl]
                    val freqSum = if (sylId != null) index.sylFreqSums[sylId] else 1L
                    val baseFreq = ln(freqSum.toDouble() + 1.0)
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
                        if (expandingIncompletePin && (!p.startsWith(lastPin) || p.length <= lastPin.length)) continue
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
            val grp = index.findNextWordGroup(p2)
            if (grp >= 0) {
                val vStart = index.nextValGroupOffsets[grp]
                val vEnd = index.nextValGroupOffsets[grp + 1]
                for (k in vStart until vEnd) {
                    val word = index.decodeNextWord(k)
                    val score = 300.0 - (k - vStart) * 15.0
                    scored[word] = maxOf(scored[word] ?: 0.0, score)
                }
            }
        }
        val p1 = lastCommitted.takeLast(1)
        val grp1 = index.findNextWordGroup(p1)
        if (grp1 >= 0) {
            val vStart = index.nextValGroupOffsets[grp1]
            val vEnd = index.nextValGroupOffsets[grp1 + 1]
            for (k in vStart until vEnd) {
                val word = index.decodeNextWord(k)
                val score = 100.0 - (k - vStart) * 6.0
                scored[word] = maxOf(scored[word] ?: 0.0, score)
            }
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
}
