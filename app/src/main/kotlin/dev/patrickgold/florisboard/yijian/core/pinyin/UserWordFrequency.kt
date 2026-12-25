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

import dev.patrickgold.florisboard.yijian.core.io.atomicRewriteFile
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lightweight persistent user lexicon and frequency store for T9/pinyin input.
 *
 * Records:
 * 1. Word selection frequency (`word -> count`) so words the user chooses rise in ranking.
 * 2. User-composed phrases (`t9Digits -> [(word, syllablePinyin, count)]`) for self-learning
 *    words/sentences not present in the static dictionary.
 * 3. Next-word bigrams (`prevWord -> {nextWord -> count}`) to improve contextual predictions.
 *
 * Thread-safe for concurrent IME reads and background persistence.
 */
class UserWordFrequency(private val storageFile: File? = null) {

    data class LearnedPhrase(
        val word: String,
        val syllablePinyin: String,
        val count: Int,
        val lastUsed: Long,
    )

    private val wordCounts = ConcurrentHashMap<String, Int>()
    private val wordRecency = ConcurrentHashMap<String, Long>()
    private val learnedByT9 = ConcurrentHashMap<String, MutableList<LearnedPhrase>>()
    private val bigrams = ConcurrentHashMap<String, ConcurrentHashMap<String, Int>>()

    private val dirty = AtomicBoolean(false)
    private val saving = AtomicBoolean(false)
    private val opClock = AtomicInteger(0)

    init {
        load()
    }

    val hasWordBoosts: Boolean get() = wordCounts.isNotEmpty()

    val hasLearnedPhrases: Boolean get() = learnedByT9.isNotEmpty()

    /** Returns an additive frequency boost for [word] based on user selection history. */
    fun boostFor(word: String): Int {
        val count = wordCounts[word] ?: return 0
        // Responsive personal learning on rime-ice weight scale: 2-3 picks promote preferred words.
        return minOf(count, 200) * 150_000
    }

    /** Records that the user selected [word] (with optional [syllablePinyin] and [prevWord]). */
    fun recordSelection(
        word: String,
        syllablePinyin: String = "",
        prevWord: String = "",
        learnPhrase: Boolean = false,
    ) {
        if (word.isEmpty()) return
        val now = System.currentTimeMillis()
        wordCounts.merge(word, 1) { old, inc -> (old + inc).coerceAtMost(10_000) }
        wordRecency[word] = now

        if (learnPhrase && word.length in 2..12 && syllablePinyin.isNotEmpty()) {
            val digits = T9KeyMap.pinyinToDigits(syllablePinyin)
            if (digits.isNotEmpty()) {
                synchronized(learnedByT9) {
                    val list = learnedByT9.getOrPut(digits) { ArrayList(2) }
                    val idx = list.indexOfFirst { it.word == word }
                    if (idx >= 0) {
                        val old = list[idx]
                        list[idx] = old.copy(count = (old.count + 1).coerceAtMost(10_000), lastUsed = now)
                    } else {
                        list.add(LearnedPhrase(word, syllablePinyin, 1, now))
                    }
                    list.sortByDescending { it.count }
                    if (list.size > 8) list.removeAt(list.lastIndex)
                }
            }
        }

        if (prevWord.isNotEmpty() && prevWord.length <= 4 && word.length <= 4) {
            val prevKey = if (prevWord.length > 2) prevWord.takeLast(2) else prevWord
            val nextMap = bigrams.getOrPut(prevKey) { ConcurrentHashMap() }
            nextMap.merge(word, 1) { old, inc -> (old + inc).coerceAtMost(10_000) }
            // Also index last single char if prevKey was 2 chars for broader recall.
            if (prevKey.length == 2) {
                val singleMap = bigrams.getOrPut(prevKey.takeLast(1)) { ConcurrentHashMap() }
                singleMap.merge(word, 1) { old, inc -> (old + inc).coerceAtMost(10_000) }
            }
        }

        pruneIfNeeded()
        scheduleSave()
    }

    /** Removes [word] from personal frequency counts and learned phrases (long-press delete). */
    fun forgetWord(word: String) {
        if (word.isEmpty()) return
        wordCounts.remove(word)
        wordRecency.remove(word)
        synchronized(learnedByT9) {
            val iter = learnedByT9.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                entry.value.removeAll { it.word == word }
                if (entry.value.isEmpty()) iter.remove()
            }
        }
        bigrams.remove(word)
        for (map in bigrams.values) {
            map.remove(word)
        }
        scheduleSave()
    }

    /** Strongly promotes [word] in personal ranking (long-press pin-to-top). */
    fun pinWordToTop(word: String, syllablePinyin: String = "") {
        if (word.isEmpty()) return
        val now = System.currentTimeMillis()
        wordCounts.merge(word, 25) { old, inc -> (old + inc).coerceAtMost(10_000) }
        wordRecency[word] = now
        if (word.length in 2..12 && syllablePinyin.isNotEmpty()) {
            recordSelection(word = word, syllablePinyin = syllablePinyin, learnPhrase = true)
            return
        }
        scheduleSave()
    }

    /** Returns learned user phrases whose compact T9 digits equal [digits]. */
    fun learnedPhrasesFor(digits: String): List<LearnedPhrase> {
        synchronized(learnedByT9) {
            return learnedByT9[digits]?.toList().orEmpty()
        }
    }

    /** Returns user-learned next words following [prevWord], ordered by selection count. */
    fun predictNext(prevWord: String, limit: Int = 8): List<Pair<String, Int>> {
        if (prevWord.isEmpty()) return emptyList()
        val merged = LinkedHashMap<String, Int>()
        val keys = buildList {
            if (prevWord.length >= 2) add(prevWord.takeLast(2))
            add(prevWord.takeLast(1))
        }
        for ((idx, key) in keys.withIndex()) {
            val map = bigrams[key] ?: continue
            val weight = if (idx == 0 && key.length == 2) 3 else 1
            for ((next, count) in map) {
                merged[next] = maxOf(merged[next] ?: 0, count * weight)
            }
        }
        return merged.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key to it.value }
    }

    private fun pruneIfNeeded() {
        if (opClock.incrementAndGet() % 64 != 0) return
        if (wordCounts.size > MAX_WORDS) {
            val toDrop = wordCounts.keys
                .sortedBy { wordRecency[it] ?: 0L }
                .take(wordCounts.size - (MAX_WORDS * 3 / 4))
            for (w in toDrop) {
                wordCounts.remove(w)
                wordRecency.remove(w)
            }
        }
        if (bigrams.size > MAX_BIGRAM_KEYS) {
            val keys = bigrams.keys.toList()
            for (k in keys.take(keys.size - (MAX_BIGRAM_KEYS * 3 / 4))) {
                bigrams.remove(k)
            }
        }
    }

    private fun scheduleSave() {
        val file = storageFile ?: return
        dirty.set(true)
        if (!saving.compareAndSet(false, true)) return
        Thread({
            try {
                while (dirty.getAndSet(false)) {
                    persist(file)
                }
            } catch (_: Exception) {
                // Non-fatal: user frequency is best-effort.
            } finally {
                saving.set(false)
            }
        }, "yijian-user-freq-save").start()
    }

    /** Synchronously writes state to [storageFile] (useful for tests). */
    fun flushSync() {
        val file = storageFile ?: return
        persist(file)
    }

    private fun persist(file: File) {
        val sb = StringBuilder(4096)
        for ((word, count) in wordCounts) {
            if (word.contains('\t') || word.contains('\n')) continue
            val ts = wordRecency[word] ?: 0L
            sb.append("W\t").append(word).append('\t').append(count).append('\t').append(ts).append('\n')
        }
        synchronized(learnedByT9) {
            for ((digits, list) in learnedByT9) {
                for (p in list) {
                    if (p.word.contains('\t') || p.word.contains('\n')) continue
                    sb.append("P\t").append(digits).append('\t').append(p.word)
                        .append('\t').append(p.syllablePinyin)
                        .append('\t').append(p.count)
                        .append('\t').append(p.lastUsed).append('\n')
                }
            }
        }
        for ((prev, nextMap) in bigrams) {
            if (prev.contains('\t') || prev.contains('\n')) continue
            val top = nextMap.entries.sortedByDescending { it.value }.take(12)
            for ((next, count) in top) {
                if (next.contains('\t') || next.contains('\n')) continue
                sb.append("B\t").append(prev).append('\t').append(next).append('\t').append(count).append('\n')
            }
        }
        file.parentFile?.mkdirs()
        atomicRewriteFile(file, sb.toString())
    }

    private fun load() {
        val file = storageFile ?: return
        if (!file.exists()) return
        runCatching {
            file.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isEmpty()) continue
                    val parts = line.split('\t')
                    when (parts[0]) {
                        "W" -> if (parts.size >= 4) {
                            val count = parts[2].toIntOrNull() ?: continue
                            val ts = parts[3].toLongOrNull() ?: 0L
                            wordCounts[parts[1]] = count
                            wordRecency[parts[1]] = ts
                        }
                        "P" -> if (parts.size >= 6) {
                            val count = parts[4].toIntOrNull() ?: continue
                            val ts = parts[5].toLongOrNull() ?: 0L
                            learnedByT9.getOrPut(parts[1]) { ArrayList(2) }
                                .add(LearnedPhrase(parts[2], parts[3], count, ts))
                        }
                        "B" -> if (parts.size >= 4) {
                            val count = parts[3].toIntOrNull() ?: continue
                            bigrams.getOrPut(parts[1]) { ConcurrentHashMap() }[parts[2]] = count
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val MAX_WORDS = 4_000
        private const val MAX_BIGRAM_KEYS = 2_000
    }
}
