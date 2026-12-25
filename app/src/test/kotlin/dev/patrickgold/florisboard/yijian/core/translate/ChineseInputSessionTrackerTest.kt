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

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class ChineseInputSessionTrackerTest : FunSpec({

    fun snap(text: String, para: String = text) = EditorTextSnapshot(text, para)

    test("captures exact mixed Chinese, digits, English, and punctuation when host app clears box on Send") {
        val tracker = ChineseInputSessionTracker()
        tracker.onEditorStarted(snap(""), sameField = false, samePackage = false, recordingAllowed = true)

        tracker.onTextCommitted("我明天", snap("我明天"), fromPinyin = true, recordingAllowed = true)
        tracker.onTextCommitted("8", snap("我明天8"), fromPinyin = false, recordingAllowed = true)
        tracker.onTextCommitted("点用", snap("我明天8点用"), fromPinyin = true, recordingAllowed = true)
        tracker.onTextCommitted("Gemini", snap("我明天8点用Gemini"), fromPinyin = false, recordingAllowed = true)
        tracker.onTextCommitted("写代码。", snap("我明天8点用Gemini写代码。"), fromPinyin = true, recordingAllowed = true)

        // Host app clears the input box when user taps Send (no recent delete key).
        val flushed = tracker.onEditorUpdated(snap(""), nowMs = 5_000L)
        flushed shouldBe "我明天8点用Gemini写代码。"
        // Subsequent duplicate clear produces nothing.
        tracker.onEditorUpdated(snap(""), nowMs = 5_100L) shouldBe null
    }

    test("captures mid-sentence cursor edits verbatim instead of scrambling") {
        val tracker = ChineseInputSessionTracker()
        tracker.onEditorStarted(snap(""), sameField = false, samePackage = false, recordingAllowed = true)

        tracker.onTextCommitted("我今天去买苹果", snap("我今天去买苹果"), fromPinyin = true, recordingAllowed = true)
        // User moves cursor to the middle, deletes 今天, inserts 明天.
        tracker.onDelete(nowMs = 1_000L, liveSnapshot = snap("我今去买苹果"))
        tracker.onDelete(nowMs = 1_100L, liveSnapshot = snap("我去买苹果"))
        tracker.onTextCommitted("明天", snap("我明天去买苹果"), fromPinyin = true, recordingAllowed = true)

        val flushed = tracker.consumeFlushCandidate(snap("我明天去买苹果"))
        flushed shouldBe "我明天去买苹果"
    }

    test("moving cursor to start of non-empty box does NOT flush prematurely") {
        val tracker = ChineseInputSessionTracker()
        tracker.onEditorStarted(snap(""), sameField = false, samePackage = false, recordingAllowed = true)
        tracker.onTextCommitted("去公园吧", snap("去公园吧"), fromPinyin = true, recordingAllowed = true)

        // Cursor moved to 0, but text after cursor is still present -> fullText is non-empty!
        tracker.onEditorUpdated(snap("去公园吧"), nowMs = 2_000L) shouldBe null
        tracker.onTextCommitted("我们", snap("我们去公园吧"), fromPinyin = true, recordingAllowed = true)

        tracker.onEditorUpdated(snap(""), nowMs = 4_000L) shouldBe "我们去公园吧"
    }

    test("manual backspace clearing the entire box does NOT record deleted draft") {
        val tracker = ChineseInputSessionTracker()
        tracker.onEditorStarted(snap(""), sameField = false, samePackage = false, recordingAllowed = true)
        tracker.onTextCommitted("打错了", snap("打错了"), fromPinyin = true, recordingAllowed = true)

        tracker.onDelete(nowMs = 1_000L, liveSnapshot = snap("打错"))
        tracker.onDelete(nowMs = 1_100L, liveSnapshot = snap("打"))
        tracker.onDelete(nowMs = 1_200L, liveSnapshot = snap("打")) // KEYCODE_DEL async lag
        // 30ms later host finishes deleting the last character -> empty box right after delete.
        tracker.onEditorUpdated(snap(""), nowMs = 1_230L) shouldBe null
        tracker.consumeFlushCandidate(null) shouldBe null
    }

    test("handles async WebView commit lag and syncs on selection update") {
        val tracker = ChineseInputSessionTracker()
        tracker.onEditorStarted(snap(""), sameField = false, samePackage = false, recordingAllowed = true)

        // Commit 1: WebView hasn't reflected commitText yet (live still == "")
        tracker.onTextCommitted("今天天气", snap(""), fromPinyin = true, recordingAllowed = true)
        // Selection callback arrives with real DOM text
        tracker.onEditorUpdated(snap("今天天气"), nowMs = 1_000L) shouldBe null
        // Commit 2: WebView lags again (live still == "今天天气")
        tracker.onTextCommitted("真不错", snap("今天天气"), fromPinyin = true, recordingAllowed = true)
        // User immediately hits Send even before selection callback arrives
        val flushed = tracker.onEditorUpdated(snap(""), nowMs = 2_500L)
        flushed shouldBe "今天天气真不错"
    }

    test("pre-existing note text is stripped and untouched notes are never recorded") {
        val tracker = ChineseInputSessionTracker()
        tracker.onEditorStarted(snap("旧笔记内容\n"), sameField = false, samePackage = false, recordingAllowed = true)

        // Closing keyboard without typing Chinese records nothing.
        tracker.consumeFlushCandidate(snap("旧笔记内容\n")) shouldBe null

        // Re-open same note and append a new sentence.
        tracker.onEditorStarted(snap("旧笔记内容\n"), sameField = false, samePackage = false, recordingAllowed = true)
        tracker.onTextCommitted("今天要买牛奶", snap("旧笔记内容\n今天要买牛奶", "今天要买牛奶"), fromPinyin = true, recordingAllowed = true)

        tracker.consumeFlushCandidate(snap("旧笔记内容\n今天要买牛奶", "今天要买牛奶")) shouldBe "今天要买牛奶"
    }

    test("temporary keyboard hide and reopen on same field keeps one complete sentence") {
        val tracker = ChineseInputSessionTracker()
        tracker.onEditorStarted(snap(""), sameField = false, samePackage = false, recordingAllowed = true)
        tracker.onTextCommitted("我明天想去", snap("我明天想去"), fromPinyin = true, recordingAllowed = true)

        // Keyboard collapsed (finishingInput = false): only refresh snapshot, do not flush.
        tracker.refreshSnapshot(snap("我明天想去"))
        // User taps back into the same field and finishes the sentence.
        tracker.onEditorStarted(snap("我明天想去"), sameField = true, samePackage = true, recordingAllowed = true)
        tracker.onTextCommitted("海边散步", snap("我明天想去海边散步"), fromPinyin = true, recordingAllowed = true)

        tracker.onEditorUpdated(snap(""), nowMs = 5_000L) shouldBe "我明天想去海边散步"
    }

    test("same-package Gemini compact-to-expanded transition preserves active Chinese session") {
        val tracker = ChineseInputSessionTracker()
        tracker.onEditorStarted(snap(""), sameField = false, samePackage = false, recordingAllowed = true)
        tracker.onTextCommitted("帮我写", snap("帮我写"), fromPinyin = true, recordingAllowed = true)

        // Gemini swaps from compact pill to expanded box (samePackage = true, sameField = false).
        tracker.onEditorStarted(snap("帮我写"), sameField = false, samePackage = true, recordingAllowed = true)
        tracker.onTextCommitted("一段Python代码", snap("帮我写一段Python代码"), fromPinyin = true, recordingAllowed = true)

        tracker.onEditorUpdated(snap(""), nowMs = 3_000L) shouldBe "帮我写一段Python代码"
    }

    test("pure English typing without Chinese does not trigger passive Chinese recording") {
        val tracker = ChineseInputSessionTracker()
        tracker.onEditorStarted(snap(""), sameField = false, samePackage = false, recordingAllowed = true)
        tracker.onTextCommitted("hello world", snap("hello world"), fromPinyin = false, recordingAllowed = true)

        tracker.onEditorUpdated(snap(""), nowMs = 3_000L) shouldBe null
        tracker.consumeFlushCandidate(snap("hello world")) shouldBe null
    }

    test("extractCursorParagraph returns exact paragraph containing caret") {
        val multi = "第一段内容\n第二段我在编辑这句话\n第三段内容"
        val caret = multi.indexOf("编辑")
        extractCursorParagraph(multi, caret, caret) shouldBe "第二段我在编辑这句话"
    }
})
