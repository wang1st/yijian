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

package dev.patrickgold.florisboard.yijian.core.translate

/**
 * Tracks the user's live input-box content for passive Chinese-to-spoken-English learning.
 *
 * Unlike a synthetic keystroke buffer (which loses numbers, English words, symbol-board
 * punctuation, clipboard pastes, and mid-sentence cursor edits), this tracker mirrors the
 * authoritative live text from the editor's [android.view.inputmethod.InputConnection] and
 * only flushes when the user actually finishes/sends the message — never chopping a sentence
 * on a typing pause and never mutating the user's wording.
 */
internal class ChineseInputSessionTracker(
    private val maxUtteranceChars: Int = 600,
    private val manualDeleteSuppressMs: Long = 800L,
) {
    private val lock = Any()

    private var initialText: String = ""
    private var latestSnapshot: String = ""
    private var latestCursorParagraph: String = ""
    private var hasChineseTyped: Boolean = false
    private var dirtySinceLastFlush: Boolean = false
    private var recordingAllowedForSession: Boolean = false
    private var lastDeleteMs: Long = 0L

    val hasPendingSession: Boolean
        get() = synchronized(lock) { hasChineseTyped && dirtySinceLastFlush && latestSnapshot.isNotBlank() }

    /**
     * Called when a new editor view starts (`onStartInputView`).
     * - [sameField] == true: keyboard re-opened on the exact same field; preserve in-progress text.
     * - [samePackage] == true: same app swapped compact -> expanded input box (e.g. Gemini);
     *   preserve any active session state and refresh from the expanded box if non-empty.
     * - Otherwise: resets for the new editor field with [initialSnapshot] as baseline.
     */
    fun onEditorStarted(
        initialSnapshot: EditorTextSnapshot?,
        sameField: Boolean,
        samePackage: Boolean,
        recordingAllowed: Boolean,
    ) {
        synchronized(lock) {
            if (sameField) {
                recordingAllowedForSession = recordingAllowed
                if (initialSnapshot != null && initialSnapshot.fullText.isNotEmpty()) {
                    latestSnapshot = initialSnapshot.fullText
                    if (initialSnapshot.cursorParagraph.isNotEmpty()) {
                        latestCursorParagraph = initialSnapshot.cursorParagraph
                    }
                }
                return
            }
            if (samePackage && dirtySinceLastFlush && hasChineseTyped) {
                recordingAllowedForSession = recordingAllowed
                if (initialSnapshot != null && initialSnapshot.fullText.isNotEmpty()) {
                    latestSnapshot = initialSnapshot.fullText
                    if (initialSnapshot.cursorParagraph.isNotEmpty()) {
                        latestCursorParagraph = initialSnapshot.cursorParagraph
                    }
                }
                return
            }
            val base = initialSnapshot?.fullText.orEmpty()
            initialText = base
            latestSnapshot = base
            latestCursorParagraph = initialSnapshot?.cursorParagraph.orEmpty()
            hasChineseTyped = false
            dirtySinceLastFlush = false
            recordingAllowedForSession = recordingAllowed
            lastDeleteMs = 0L
        }
    }

    /**
     * Called right after text is committed into the editor (Pinyin candidate, T9 digit/punctuation,
     * QWERTY English/number/symbol, space, clipboard paste, or undo restore).
     */
    fun onTextCommitted(
        committedText: String,
        liveSnapshot: EditorTextSnapshot?,
        fromPinyin: Boolean,
        recordingAllowed: Boolean,
    ) {
        if (committedText.isEmpty()) return
        synchronized(lock) {
            if (!recordingAllowed) {
                resetLocked()
                return
            }
            recordingAllowedForSession = true
            if (fromPinyin || containsCjk(committedText)) {
                hasChineseTyped = true
            }
            dirtySinceLastFlush = true
            if (liveSnapshot != null) {
                val live = liveSnapshot.fullText
                // Async editors (e.g. WebView/Chrome) may not reflect commitText synchronously yet;
                // if the snapshot didn't change at all, tentatively append until onUpdateSelection syncs.
                if (live == latestSnapshot && committedText.isNotEmpty()) {
                    latestSnapshot += committedText
                    if (latestCursorParagraph.isNotEmpty()) {
                        latestCursorParagraph += committedText
                    }
                } else {
                    latestSnapshot = live
                    latestCursorParagraph = liveSnapshot.cursorParagraph
                }
            } else {
                latestSnapshot += committedText
                if (latestCursorParagraph.isNotEmpty()) {
                    latestCursorParagraph += committedText
                }
            }
            if (containsCjk(latestSnapshot) && dirtySinceLastFlush && fromPinyin) {
                hasChineseTyped = true
            }
        }
    }

    /**
     * Called when the user presses Backspace, Forward Delete, or Swipe-Delete.
     */
    fun onDelete(
        nowMs: Long,
        liveSnapshot: EditorTextSnapshot?,
        deletedCount: Int = 1,
    ) {
        synchronized(lock) {
            lastDeleteMs = nowMs
            if (liveSnapshot != null && liveSnapshot.fullText != latestSnapshot) {
                latestSnapshot = liveSnapshot.fullText
                latestCursorParagraph = liveSnapshot.cursorParagraph
            } else if (latestSnapshot.isNotEmpty() && deletedCount > 0) {
                val keep = (latestSnapshot.length - deletedCount).coerceAtLeast(0)
                latestSnapshot = latestSnapshot.substring(0, keep)
                if (latestCursorParagraph.isNotEmpty()) {
                    val keepPara = (latestCursorParagraph.length - deletedCount).coerceAtLeast(0)
                    latestCursorParagraph = latestCursorParagraph.substring(0, keepPara)
                }
            }
            if (latestSnapshot.isBlank()) {
                initialText = ""
                hasChineseTyped = false
                dirtySinceLastFlush = false
                latestCursorParagraph = ""
            }
        }
    }

    /**
     * Syncs with the editor's live text whenever selection/content updates (while not composing).
     * If the host app suddenly cleared the entire input box (e.g. tapping WeChat's or Gemini's
     * Send button) without a recent user delete keystroke, returns the exact complete utterance
     * that was just sent.
     */
    fun onEditorUpdated(
        liveSnapshot: EditorTextSnapshot?,
        nowMs: Long,
    ): String? {
        synchronized(lock) {
            if (liveSnapshot == null) return null
            val live = liveSnapshot.fullText
            if (live.isEmpty()) {
                val recentlyDeleted = (nowMs - lastDeleteMs) in 0..manualDeleteSuppressMs
                if (recordingAllowedForSession && hasChineseTyped && dirtySinceLastFlush &&
                    latestSnapshot.isNotBlank() && !recentlyDeleted
                ) {
                    val flushed = extractUtteranceLocked(liveOverride = null)
                    resetLocked(newInitialText = "")
                    return flushed
                }
                resetLocked(newInitialText = "")
                return null
            }
            latestSnapshot = live
            latestCursorParagraph = liveSnapshot.cursorParagraph
            return null
        }
    }

    /** Refreshes the cached snapshot from the live editor without flushing (e.g. keyboard hidden). */
    fun refreshSnapshot(liveSnapshot: EditorTextSnapshot?) {
        if (liveSnapshot == null) return
        synchronized(lock) {
            if (liveSnapshot.fullText.isNotEmpty()) {
                latestSnapshot = liveSnapshot.fullText
                latestCursorParagraph = liveSnapshot.cursorParagraph
            }
        }
    }

    /**
     * Consumes and returns the complete user-typed Chinese utterance for recording.
     * Resets the pending session so the same utterance is never emitted twice.
     */
    fun consumeFlushCandidate(
        liveSnapshot: EditorTextSnapshot?,
        keepBaselineFromLive: Boolean = false,
    ): String? {
        synchronized(lock) {
            if (!recordingAllowedForSession || !hasChineseTyped || !dirtySinceLastFlush) {
                resetLocked(newInitialText = if (keepBaselineFromLive) liveSnapshot?.fullText.orEmpty() else "")
                return null
            }
            val flushed = extractUtteranceLocked(liveOverride = liveSnapshot)
            resetLocked(newInitialText = if (keepBaselineFromLive) liveSnapshot?.fullText.orEmpty() else "")
            return flushed
        }
    }

    /** Clears pending state (e.g. user explicitly tapped Translate or switched to incognito/password). */
    fun clear() {
        synchronized(lock) {
            resetLocked()
        }
    }

    private fun extractUtteranceLocked(liveOverride: EditorTextSnapshot?): String? {
        val fullText = liveOverride?.fullText?.takeIf { it.isNotBlank() } ?: latestSnapshot
        val paragraph = liveOverride?.cursorParagraph?.takeIf { it.isNotBlank() } ?: latestCursorParagraph
        if (fullText.isBlank()) return null

        val extracted = when {
            initialText.isBlank() -> {
                if (fullText.length <= maxUtteranceChars) {
                    fullText
                } else {
                    paragraph.takeIf { it.isNotBlank() && it.length <= maxUtteranceChars }
                        ?: fullText.takeLast(maxUtteranceChars)
                }
            }
            fullText.startsWith(initialText) -> {
                fullText.removePrefix(initialText)
            }
            fullText.endsWith(initialText) -> {
                fullText.removeSuffix(initialText)
            }
            paragraph.isNotBlank() -> {
                paragraph
            }
            else -> {
                fullText
            }
        }.trim()

        if (extracted.isEmpty()) return null
        return if (extracted.length <= maxUtteranceChars) {
            extracted
        } else {
            paragraph.trim().takeIf { it.isNotEmpty() && it.length <= maxUtteranceChars }
                ?: extracted.takeLast(maxUtteranceChars).trim()
        }
    }

    private fun resetLocked(newInitialText: String = "") {
        initialText = newInitialText
        latestSnapshot = newInitialText
        latestCursorParagraph = ""
        hasChineseTyped = false
        dirtySinceLastFlush = false
        lastDeleteMs = 0L
    }

    companion object {
        fun containsCjk(text: String): Boolean = text.any { isCjk(it) }

        fun countCjk(text: String): Int = text.count { isCjk(it) }

        private fun isCjk(ch: Char): Boolean {
            val code = ch.code
            return code in 0x3400..0x9FFF || code in 0xF900..0xFAFF
        }
    }
}
