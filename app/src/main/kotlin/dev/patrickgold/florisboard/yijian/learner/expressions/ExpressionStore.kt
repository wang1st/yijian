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

package dev.patrickgold.florisboard.yijian.learner.expressions

import dev.patrickgold.florisboard.FlorisApplication
import dev.patrickgold.florisboard.yijian.learner.report.EnglishTeacher
import dev.patrickgold.florisboard.yijian.core.io.atomicRewriteFile
import dev.patrickgold.florisboard.lib.devtools.flogError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * One thing a native speaker would say, harvested from the learner's own translations.
 *
 * The goal is to sound like a native speaker, not merely to stop being wrong. Grammar
 * correction gets you out of the red; phrasing is what moves you forward. Every time the
 * model offers a more natural way to say what the learner already expressed correctly, that
 * sentence is a free, real, usable expression — and it belongs to the learner, because they
 * asked for that meaning.
 *
 * This is the difference between a phrase book and a corpus: a phrase book is chosen by
 * someone else, this is chosen by what the learner actually wanted to say.
 */
data class Expression(
    /** What the learner wrote. */
    val original: String,
    /** The more idiomatic version, when the model supplied one; may equal original. */
    val better: String,
    /** The Chinese they were expressing. */
    val translation: String,
    /** The model's sentence about why the better version is better. */
    val why: String,
    /** Short usage note if one can be distilled: register, collocation, situation. */
    val usage: String,
    val timestamp: Long,
) {
    /** True when the model actually offered a different phrasing. */
    val isUpgrade: Boolean
        get() = better.isNotBlank() && better.trim() != original.trim()
}

/**
 * 我的表达 — the learner's own corpus of idiomatic English.
 *
 * Read-mostly: it is filled from the practice log at import time and appended to as new
 * translations arrive. Reviewing an expression is "produce this meaning the way a native
 * speaker would", which is a different question from the mistake drill's "what was wrong".
 */
object ExpressionStore {
    private val mutex = Mutex()
    private val DAY = 24L * 60 * 60 * 1000

    private val file: File by lazy {
        File(FlorisApplication.getHack().filesDir, "yijian_expressions.json")
    }
    /** Which expressions have been practised, keyed by normalized text. */
    private val practiceFile: File by lazy {
        File(FlorisApplication.getHack().filesDir, "yijian_expression_practice.json")
    }

    private fun key(e: Expression): String = e.better.trim().lowercase()

    // ---- import ---------------------------------------------------------------------

    /**
     * Harvests expressions from the practice log.
     *
     * Two sources produce one: a note on a clean sentence ("the sentence is fine, a native
     * speaker would say…"), and any entry where the corrected form differs from what was
     * written. Both carry a real meaning the learner had.
     */
    suspend fun importFromPracticeLog(force: Boolean = false): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            val existing = read().toMutableList()
            if (force) {
                // Re-read everything; keep practice state.
                existing.clear()
            }
            val seen = existing.map { key(it) }.toMutableSet()

            val entries = EnglishTeacher.readEntriesStatic()
            var added = 0
            for (e in entries) {
                val original = e.original.ifBlank { e.corrected }
                val better = e.corrected
                val upgrade = better.trim() != original.trim()
                val hasNote = e.note.isNotBlank()
                // Only entries where there is something to say beyond "correct".
                if (!upgrade && !hasNote) continue
                if (original.isBlank() || e.translation.isBlank()) continue

                val candidate = Expression(
                    original = original,
                    better = if (better.isBlank()) original else better,
                    translation = e.translation,
                    why = e.note,
                    usage = "",
                    timestamp = e.timestamp,
                )
                if (seen.add(key(candidate))) {
                    existing.add(candidate)
                    added++
                }
            }

            if (added > 0 || force) write(existing)
            added
        }
    }

    // ---- read -----------------------------------------------------------------------

    fun read(): List<Expression> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { o ->
                    Expression(
                        original = o.optString("original"),
                        better = o.optString("better"),
                        translation = o.optString("translation"),
                        why = o.optString("why"),
                        usage = o.optString("usage"),
                        timestamp = o.optLong("ts"),
                    )
                }
            }
        }.onFailure { flogError { "yijian expressions: read failed: ${it.message}" } }
            .getOrDefault(emptyList())
    }

    /** Newest first. */
    suspend fun all(): List<Expression> = withContext(Dispatchers.IO) {
        ExpressionHistory.shared.sync()
        ExpressionHistory.shared.all()
    }

    /** The best material for practise: upgrades the learner has not drilled yet. */
    suspend fun reviewQueue(limit: Int = 10): List<Expression> = withContext(Dispatchers.IO) {
        require(limit >= 0)
        if(limit == 0) return@withContext emptyList()
        ExpressionHistory.shared.sync()
        mutex.withLock {
            val practised = readPractice()
            val selected = mutableListOf<Expression>()
            val seen = mutableSetOf<String>()
            var cursor: ExpressionHistory.Cursor? = null
            do {
                val page = ExpressionHistory.shared.page(after = cursor,size = 80)
                for(expression in page.entries) {
                    val due = practised.optJSONObject(expression.better.lowercase())?.optLong("due") ?: 0L
                    if(due <= System.currentTimeMillis() && seen.add(key(expression))) selected.add(expression)
                }
                selected.sortWith(compareBy<Expression> {
                    practised.optJSONObject(it.better.lowercase())?.optInt("count") ?: practised.optInt(it.better.lowercase())
                }.thenByDescending { it.timestamp })
                while(selected.size > limit) selected.removeAt(selected.lastIndex)
                cursor = page.next
            } while(page.hasMore)
            selected.toList()
        }
    }

    // ---- write ----------------------------------------------------------------------

    fun write(expressions: List<Expression>) {
        runCatching {
            val arr = JSONArray()
            expressions.sortedByDescending { it.timestamp }.forEach { e ->
                arr.put(JSONObject().apply {
                    put("original", e.original)
                    put("better", e.better)
                    put("translation", e.translation)
                    put("why", e.why)
                    put("usage", e.usage)
                    put("ts", e.timestamp)
                })
            }
            atomicRewriteFile(file, arr.toString())
        }.onFailure { flogError { "yijian expressions: write failed: ${it.message}" } }
    }

    internal suspend fun removeOccurrence(e: Expression) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val remaining = read().filterNot { ExpressionHistory.id(it) == ExpressionHistory.id(e) }
            val arr = JSONArray()
            remaining.forEach { row -> arr.put(JSONObject().put("original",row.original).put("better",row.better)
                .put("translation",row.translation).put("why",row.why).put("usage",row.usage).put("ts",row.timestamp)) }
            atomicRewriteFile(file,arr.toString())
            if (ExpressionHistory.shared.all().none { key(it) == key(e) }) {
                val history = readPractice()
                history.remove(e.better.lowercase())
                atomicRewriteFile(practiceFile,history.toString())
            }
        }
    }

    suspend fun recordPractice(expression: Expression, recalled: Boolean, attemptId: String? = null) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val history = readPractice()
            val key = expression.better.lowercase()
            val previous = history.optJSONObject(key)
            if (attemptId != null && previous?.optString("attempt") == attemptId) return@withLock
            val count = previous?.optInt("count") ?: history.optInt(key)
            val streak = if (recalled) (previous?.optInt("streak") ?: 0) + 1 else 0
            val interval = listOf(1, 3, 7, 16, 35)[streak.coerceAtMost(4)]
            history.put(key, JSONObject().put("count", count + 1).put("streak", streak)
                .put("attempt", attemptId ?: "").put("due", System.currentTimeMillis() + interval * 86_400_000L))
            atomicRewriteFile(practiceFile, history.toString())
        }
    }

    private fun readPractice(): JSONObject = if (practiceFile.exists()) JSONObject(practiceFile.readText()) else JSONObject()
}
