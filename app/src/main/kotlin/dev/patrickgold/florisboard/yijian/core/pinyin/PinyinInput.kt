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
import dev.patrickgold.florisboard.ime.keyboard3.ImeController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.k3lp.lib.text.asK3String
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** Active sub-panel inside the 9-key T9 keyboard. */
enum class T9SubMode {
    PINYIN,
    NUMERIC,
    SYMBOLS,
    CANDIDATES_EXPANDED,
}

/** Symbol categories for the 9-key symbol panel. */
enum class T9SymbolCategory(val label: String) {
    COMMON("常用"),
    ENGLISH("英文"),
    MATH("数学"),
    EMOJI("表情"),
}

/**
 * Chinese Pinyin & 9-key (T9) input state machine.
 *
 * Manages:
 * - T9 digit buffer (`2`–`9`) + explicit `'` syllable separators (`1 分词`)
 * - Left-column pinyin syllable pinning (`pinnedSyllables` + `leadingSyllables`)
 * - Progressive step-by-step word selection (`consumedDigits`) + compound phrase self-learning
 * - Offline contextual next-word predictions (联想词) after committing
 * - Sub-panel switching (9-key Pinyin, 123 Numeric, categorized Symbols, expanded Candidate grid)
 * - Backwards-compatible 26-key full pinyin letter input (`onLetter`)
 */
class PinyinInput internal constructor(
    val engine: PinyinEngine,
    val userFreq: UserWordFrequency,
    private val asyncQueries: Boolean = false,
) {
    constructor(context: Context) : this(
        engine = PinyinEngine(context),
        userFreq = UserWordFrequency(File(context.filesDir, "yijian_user_pinyin_freq.tsv")),
        asyncQueries = true,
    )

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val queryGen = AtomicLong(0L)
    @Volatile
    private var queryJob: Job? = null

    /** True once the binary pinyin dictionary has finished loading into RAM. */
    val engineReady: StateFlow<Boolean> get() = engine.ready

    /** True when the keyboard is in Chinese (pinyin/T9) mode. */
    val active = MutableStateFlow(false)

    /** True when using the 9-key T9 input mode (false for 26-key Latin pinyin). */
    val t9Mode = MutableStateFlow(true)

    /** Display composing string, e.g. `"ni'hao"` (T9) or `"nihao"` (26-key). */
    val composing = MutableStateFlow("")

    /** Raw T9 digit buffer including optional `'` separators, e.g. `"64426"` or `"94'26"`. */
    val rawDigits = MutableStateFlow("")

    /** Syllables explicitly pinned by the user from the left T9 syllable column. */
    val pinnedSyllables = MutableStateFlow<List<String>>(emptyList())

    /** Ranked valid leading syllables for the unpinned prefix (shown in left T9 column). */
    val leadingSyllables = MutableStateFlow<List<String>>(emptyList())

    /** Best raw Latin representation of the current T9 buffer (e.g. `"nihao"`). */
    val bestRawLatin = MutableStateFlow("")

    /** Rich T9 candidates with consumed digit counts for progressive selection. */
    val t9Candidates = MutableStateFlow<List<T9Candidate>>(emptyList())

    /** String candidate list (kept for compatibility with existing callers). */
    val candidates = MutableStateFlow<List<String>>(emptyList())

    /** Contextual next-word predictions (联想词) displayed after committing a Chinese word. */
    val predictions = MutableStateFlow<List<T9Candidate>>(emptyList())

    /** Current T9 sub-panel (main 9-key, 123 numeric, symbols, or expanded candidate grid). */
    val subMode = MutableStateFlow(T9SubMode.PINYIN)

    /** Selected symbol category inside [T9SubMode.SYMBOLS]. */
    val symbolCategory = MutableStateFlow(T9SymbolCategory.COMMON)

    /** When true, picking a symbol keeps the symbol panel open instead of returning to T9. */
    val symbolLock = MutableStateFlow(false)

    /** Filter inside [T9SubMode.CANDIDATES_EXPANDED]: when true, show single characters only. */
    val singleCharFilter = MutableStateFlow(false)

    /** Active fuzzy pinyin (模糊拼音) settings, live-synced from preferences. */
    val fuzzyConfig = MutableStateFlow(FuzzyPinyinConfig.Disabled)

    private val _lastCommittedWord = MutableStateFlow("")
    val lastCommittedWord: StateFlow<String> = _lastCommittedWord.asStateFlow()

    /** Parts picked progressively during a multi-word composition, used for compound learning. */
    private val sessionParts = ArrayList<Pair<String, String>>(4)

    val isComposing: Boolean
        get() = rawDigits.value.isNotEmpty() || composing.value.isNotEmpty()

    fun updateFuzzyConfig(config: FuzzyPinyinConfig) {
        if (fuzzyConfig.value == config) return
        fuzzyConfig.value = config
        if (active.value && isComposing) {
            refresh()
        }
    }

    init {
        // Re-run query automatically once dictionary finishes background preload.
        scope.launch {
            engine.ready.collect { ready ->
                if (ready && active.value && isComposing) {
                    refresh()
                }
            }
        }
    }

    fun toggle() {
        val next = !active.value
        active.value = next
        if (!next) {
            clearAllState()
        } else {
            subMode.value = T9SubMode.PINYIN
            engine.preload()
        }
    }

    fun setActive(enabled: Boolean) {
        if (active.value == enabled) return
        toggle()
    }

    fun setSubMode(mode: T9SubMode) {
        subMode.value = mode
        if (mode != T9SubMode.CANDIDATES_EXPANDED) {
            singleCharFilter.value = false
        }
    }

    fun toggleExpandedCandidates() {
        if (subMode.value == T9SubMode.CANDIDATES_EXPANDED) {
            subMode.value = T9SubMode.PINYIN
            singleCharFilter.value = false
        } else if (t9Candidates.value.isNotEmpty() || predictions.value.isNotEmpty()) {
            subMode.value = T9SubMode.CANDIDATES_EXPANDED
        }
    }

    fun setSymbolCategory(category: T9SymbolCategory) {
        symbolCategory.value = category
    }

    fun toggleSymbolLock() {
        symbolLock.value = !symbolLock.value
    }

    fun toggleSingleCharFilter() {
        singleCharFilter.value = !singleCharFilter.value
    }

    /**
     * Appends a T9 digit (`'2'..'9'`) to the composing buffer.
     * Returns true when consumed.
     */
    fun onT9Digit(digit: Char): Boolean {
        if (!active.value || !T9KeyMap.isT9Digit(digit)) return false
        if (pureDigitCount(rawDigits.value) >= 60) return true
        t9Mode.value = true
        predictions.value = emptyList()
        if (subMode.value == T9SubMode.CANDIDATES_EXPANDED) {
            subMode.value = T9SubMode.PINYIN
            singleCharFilter.value = false
        }
        rawDigits.value += digit
        refreshT9()
        return true
    }

    /**
     * Handles the T9 `1 / 分词` key.
     * When composing, inserts an explicit syllable separator `'` (unless already at end).
     * Returns true if consumed by composing, false if idle (caller may emit punctuation/open symbols).
     */
    fun onT9Separator(): Boolean {
        if (!active.value) return false
        val cur = rawDigits.value
        if (cur.isEmpty()) return false
        if (cur.last() != T9KeyMap.SEPARATOR) {
            rawDigits.value = cur + T9KeyMap.SEPARATOR
            refreshT9()
        }
        return true
    }

    /**
     * Pins a syllable from the left T9 syllable column (e.g. `"mi"`, `"zhong"`).
     * If the previous pin was an incomplete prefix (e.g. `"m"`, `"zh"`) and [syllable] extends it,
     * replaces that prefix pin cleanly.
     */
    fun onPinSyllable(syllable: String) {
        if (!active.value || rawDigits.value.isEmpty()) return
        val syl = syllable.lowercase().trim()
        if (syl.isEmpty()) return

        val curPins = pinnedSyllables.value.toMutableList()
        val lastPin = curPins.lastOrNull()
        if (lastPin != null && !engine.isCompleteSyllable(lastPin) && syl.startsWith(lastPin)) {
            curPins[curPins.lastIndex] = syl
        } else {
            curPins.add(syl)
        }
        pinnedSyllables.value = curPins
        refreshT9()
    }

    /** Unpins the syllable at [index] and all subsequent pinned syllables. */
    fun onUnpinFrom(index: Int) {
        val curPins = pinnedSyllables.value
        if (index !in curPins.indices) return
        pinnedSyllables.value = curPins.take(index)
        refreshT9()
    }

    /**
     * Handles a Latin letter while in 26-key pinyin mode.
     * Returns true when consumed.
     */
    fun onLetter(ch: Char): Boolean {
        if (!active.value) return false
        if (!ch.isLetter() || ch.code > 0x7F) return false
        t9Mode.value = false
        predictions.value = emptyList()
        composing.value += ch.lowercaseChar()
        refresh26Key()
        return true
    }

    /**
     * Backspace inside pinyin/T9 mode. Returns true when consumed by the composing buffer.
     * When buffer is empty, clears stale predictions and returns false so the editor deletes.
     */
    fun onBackspace(): Boolean {
        if (!active.value) return false
        if (t9Mode.value && rawDigits.value.isNotEmpty()) {
            val cur = rawDigits.value
            val curPins = pinnedSyllables.value
            val pureLen = pureDigitCount(cur)
            val pinnedLen = curPins.sumOf { it.length }

            // If user just pinned a syllable covering all remaining digits, first unpin it
            // so backspace feels reversible like Sogou/Doubao.
            if (curPins.isNotEmpty() && pinnedLen >= pureLen && cur.last() != T9KeyMap.SEPARATOR) {
                pinnedSyllables.value = curPins.dropLast(1)
                refreshT9()
                return true
            }

            val next = cur.substring(0, cur.length - 1)
            rawDigits.value = next
            val nextPureLen = pureDigitCount(next)
            // Trim any pins that now exceed the remaining digit length
            if (curPins.isNotEmpty()) {
                var acc = 0
                val kept = ArrayList<String>(curPins.size)
                for (p in curPins) {
                    if (acc + p.length <= nextPureLen) {
                        kept.add(p)
                        acc += p.length
                    } else {
                        break
                    }
                }
                pinnedSyllables.value = kept
            }
            if (next.isEmpty()) {
                clearComposingOnly()
            } else {
                refreshT9()
            }
            return true
        }

        if (!t9Mode.value && composing.value.isNotEmpty()) {
            val cur = composing.value
            composing.value = cur.substring(0, cur.length - 1)
            if (composing.value.isEmpty()) {
                clearComposingOnly()
            } else {
                refresh26Key()
            }
            return true
        }

        // Empty composing buffer: clear stale predictions and let editor handle delete.
        predictions.value = emptyList()
        _lastCommittedWord.value = ""
        return false
    }

    /** Clears the current composing buffer (`重输` key) without committing anything. */
    fun clear() {
        clearComposingOnly()
        predictions.value = emptyList()
    }

    /** Called when switching text fields or editors so stale composing/predictions never leak. */
    fun onEditorChanged() {
        clearComposingOnly()
        predictions.value = emptyList()
        _lastCommittedWord.value = ""
        if (subMode.value == T9SubMode.CANDIDATES_EXPANDED) {
            subMode.value = T9SubMode.PINYIN
        }
    }

    /** Clears contextual next-word predictions (e.g. after punctuation is committed). */
    fun clearPredictions() {
        predictions.value = emptyList()
        _lastCommittedWord.value = ""
    }

    private fun clearComposingOnly() {
        queryGen.incrementAndGet()
        queryJob?.cancel()
        queryJob = null
        rawDigits.value = ""
        composing.value = ""
        bestRawLatin.value = ""
        pinnedSyllables.value = emptyList()
        leadingSyllables.value = emptyList()
        t9Candidates.value = emptyList()
        candidates.value = emptyList()
        sessionParts.clear()
        if (subMode.value == T9SubMode.CANDIDATES_EXPANDED) {
            subMode.value = T9SubMode.PINYIN
            singleCharFilter.value = false
        }
    }

    private fun clearAllState() {
        clearComposingOnly()
        predictions.value = emptyList()
        _lastCommittedWord.value = ""
        subMode.value = T9SubMode.PINYIN
        singleCharFilter.value = false
    }

    private fun refresh() {
        if (t9Mode.value) refreshT9() else refresh26Key()
    }

    private fun applyT9Result(raw: String, result: T9QueryResult) {
        t9Candidates.value = result.candidates
        candidates.value = result.candidates.map { it.word }
        leadingSyllables.value = result.leadingSyllables
        composing.value = result.displayPinyin.ifEmpty { raw }
        bestRawLatin.value = result.bestRawLatin.ifEmpty { raw }
    }

    private fun refreshT9() {
        val raw = rawDigits.value
        if (raw.isEmpty()) {
            clearComposingOnly()
            return
        }
        val pins = pinnedSyllables.value
        val fuzzy = fuzzyConfig.value
        val gen = queryGen.incrementAndGet()
        queryJob?.cancel()

        if (!asyncQueries) {
            val result = engine.queryT9(
                rawDigits = raw,
                pinnedSyllables = pins,
                limit = 120,
                userFreq = userFreq,
                fuzzyConfig = fuzzy,
            )
            applyT9Result(raw, result)
            return
        }

        // Immediately reflect the new keystroke in the composing bar while decoding off-thread.
        if (composing.value.isEmpty()) {
            composing.value = raw
        }
        queryJob = scope.launch {
            val result = engine.queryT9(
                rawDigits = raw,
                pinnedSyllables = pins,
                limit = 120,
                userFreq = userFreq,
                fuzzyConfig = fuzzy,
            )
            if (queryGen.get() == gen && rawDigits.value == raw) {
                applyT9Result(raw, result)
            }
        }
    }

    private fun refresh26Key() {
        val q = composing.value
        val fuzzy = fuzzyConfig.value
        val gen = queryGen.incrementAndGet()
        queryJob?.cancel()

        if (!asyncQueries) {
            val list = if (q.isEmpty()) engine.commonCharacters() else engine.query(q, fuzzyConfig = fuzzy)
            candidates.value = list
            t9Candidates.value = list.map { T9Candidate(word = it, pinyin = q, consumedDigits = q.length) }
            bestRawLatin.value = q
            return
        }

        bestRawLatin.value = q
        queryJob = scope.launch {
            val list = if (q.isEmpty()) engine.commonCharacters() else engine.query(q, fuzzyConfig = fuzzy)
            if (queryGen.get() == gen && composing.value == q) {
                candidates.value = list
                t9Candidates.value = list.map { T9Candidate(word = it, pinyin = q, consumedDigits = q.length) }
            }
        }
    }

    /**
     * Commits [candidate] and updates state, supporting both progressive partial selection
     * (when `candidate.consumedDigits < totalDigits`) and full commit + next-word prediction.
     *
     * Returns the text to emit to the editor.
     */
    internal fun applyCandidateSelection(
        candidate: T9Candidate,
        incognito: Boolean = false,
    ): String {
        val word = candidate.word
        val prevCommitted = _lastCommittedWord.value

        if (candidate.isPrediction || !t9Mode.value || rawDigits.value.isEmpty()) {
            if (!incognito) {
                userFreq.recordSelection(word = word, syllablePinyin = candidate.pinyin, prevWord = prevCommitted)
            }
            clearComposingOnly()
            _lastCommittedWord.value = word
            predictions.value = engine.predictNext(word, limit = 16, userFreq = userFreq)
            return word
        }

        val curRaw = rawDigits.value
        val totalDigits = pureDigitCount(curRaw)
        val consumed = candidate.consumedDigits.coerceIn(0, totalDigits)

        if (consumed in 1 until totalDigits) {
            // Progressive partial selection: commit this word and keep remaining digits composing!
            sessionParts.add(word to candidate.pinyin)
            if (!incognito) {
                userFreq.recordSelection(word = word, syllablePinyin = candidate.pinyin, prevWord = prevCommitted)
            }
            _lastCommittedWord.value = word

            // Drop the first `consumed` pure digits and any leading separator from rawDigits
            rawDigits.value = dropLeadingDigits(curRaw, consumed)

            // Drop pinned syllables that fell inside the consumed digit span
            val remainingPins = ArrayList<String>()
            var acc = 0
            for (pin in pinnedSyllables.value) {
                acc += pin.length
                if (acc > consumed) {
                    remainingPins.add(pin)
                }
            }
            pinnedSyllables.value = remainingPins
            if (subMode.value == T9SubMode.CANDIDATES_EXPANDED) {
                subMode.value = T9SubMode.PINYIN
                singleCharFilter.value = false
            }
            refreshT9()
            return word
        }

        // Full consumption of the composing buffer
        if (!incognito) {
            userFreq.recordSelection(word = word, syllablePinyin = candidate.pinyin, prevWord = prevCommitted)
            if (sessionParts.isNotEmpty()) {
                val combinedWord = buildString {
                    for ((w, _) in sessionParts) append(w)
                    append(word)
                }
                val combinedPinyin = buildString {
                    for ((_, p) in sessionParts) {
                        if (p.isNotEmpty()) {
                            if (isNotEmpty()) append('\'')
                            append(p)
                        }
                    }
                    if (candidate.pinyin.isNotEmpty()) {
                        if (isNotEmpty()) append('\'')
                        append(candidate.pinyin)
                    }
                }
                userFreq.recordSelection(
                    word = combinedWord,
                    syllablePinyin = combinedPinyin,
                    learnPhrase = true,
                )
            } else if (candidate.isSentence && word.length in 2..8) {
                userFreq.recordSelection(
                    word = word,
                    syllablePinyin = candidate.pinyin,
                    learnPhrase = true,
                )
            }
        }

        val contextForPredict = if (sessionParts.isNotEmpty()) {
            (sessionParts.last().first + word).takeLast(4)
        } else {
            word
        }
        clearComposingOnly()
        _lastCommittedWord.value = word
        predictions.value = engine.predictNext(contextForPredict, limit = 16, userFreq = userFreq)
        return word
    }

    /**
     * Commits [candidate] into the editor via [scope].
     * Not suspend: runs inside an existing UpdateImeStateScope.
     */
    fun commitCandidate(
        candidate: T9Candidate,
        scope: ImeController.UpdateImeStateScope,
        incognito: Boolean = false,
    ) {
        val text = applyCandidateSelection(candidate, incognito)
        scope.emitTextDirect(text.asK3String())
    }

    /** Backwards-compatible commit by plain word string. */
    fun commit(word: String, scope: ImeController.UpdateImeStateScope, incognito: Boolean = false) {
        val matched = t9Candidates.value.firstOrNull { it.word == word }
            ?: predictions.value.firstOrNull { it.word == word }
            ?: T9Candidate(word = word, pinyin = "", consumedDigits = pureDigitCount(rawDigits.value))
        commitCandidate(matched, scope, incognito)
    }

    /**
     * Spacebar handler while in Chinese mode: commits top candidate when composing.
     * Returns true if consumed, false if buffer is empty (caller emits normal space).
     */
    fun onSpace(scope: ImeController.UpdateImeStateScope, incognito: Boolean = false): Boolean {
        if (!active.value || !isComposing) return false
        // If user taps Space within a millisecond of the last digit while async decode is in flight,
        // resolve synchronously (~1 ms) so Space always commits the latest #1 Chinese candidate.
        if (t9Mode.value && queryJob?.isActive == true && engine.isReady) {
            val raw = rawDigits.value
            if (raw.isNotEmpty()) {
                queryGen.incrementAndGet()
                queryJob?.cancel()
                queryJob = null
                val result = engine.queryT9(
                    rawDigits = raw,
                    pinnedSyllables = pinnedSyllables.value,
                    limit = 120,
                    userFreq = userFreq,
                    fuzzyConfig = fuzzyConfig.value,
                )
                applyT9Result(raw, result)
            }
        }
        val top = t9Candidates.value.firstOrNull()
        if (top != null) {
            commitCandidate(top, scope, incognito)
        } else {
            val raw = rawInput()
            clear()
            if (raw.isNotEmpty()) scope.emitTextDirect(raw.asK3String())
        }
        return true
    }

    /**
     * Enter handler while in Chinese mode: when composing, commits the raw Latin/pinyin text
     * (Sogou/Doubao convention) instead of firing the editor's send action prematurely.
     */
    fun onEnter(scope: ImeController.UpdateImeStateScope): Boolean {
        if (!active.value || !isComposing) return false
        val raw = rawInput()
        clear()
        if (raw.isNotEmpty()) {
            scope.emitTextDirect(raw.asK3String())
        }
        return true
    }

    /** Commits the pure digits typed so far (e.g. `"64426"`). */
    fun commitRawDigits(scope: ImeController.UpdateImeStateScope) {
        val digits = rawDigits.value.filter { T9KeyMap.isT9Digit(it) }
        clear()
        if (digits.isNotEmpty()) {
            scope.emitTextDirect(digits.asK3String())
        }
    }

    /** Best Latin/pinyin text for raw commit (e.g. `"nihao"`). */
    fun rawInput(): String {
        if (t9Mode.value) {
            return bestRawLatin.value.ifEmpty { rawDigits.value.filter { T9KeyMap.isT9Digit(it) } }
        }
        return composing.value
    }

    /** Pure digits currently in the T9 buffer (e.g. `"64426"`). */
    fun pureDigits(): String = rawDigits.value.filter { T9KeyMap.isT9Digit(it) }

    private fun pureDigitCount(s: String): Int {
        var count = 0
        for (ch in s) {
            if (T9KeyMap.isT9Digit(ch)) count++
        }
        return count
    }

    private fun dropLeadingDigits(raw: String, count: Int): String {
        var dropped = 0
        var idx = 0
        while (idx < raw.length && dropped < count) {
            if (T9KeyMap.isT9Digit(raw[idx])) {
                dropped++
            }
            idx++
        }
        while (idx < raw.length && raw[idx] == T9KeyMap.SEPARATOR) {
            idx++
        }
        return raw.substring(idx)
    }
}
