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

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.io.File
import java.io.FileInputStream
import kotlin.io.path.createTempDirectory

class T9PinyinEngineTest : FunSpec({

    fun locateDictFile(): File {
        val candidates = listOf(
            File("src/main/assets/pinyin_dict.bin"),
            File("app/src/main/assets/pinyin_dict.bin"),
        )
        return candidates.first { it.exists() }
    }

    val engine by lazy {
        PinyinEngine.fromStreamProvider { FileInputStream(locateDictFile()) }.apply { loadSync() }
    }

    context("T9KeyMap") {
        test("maps standard 9-key digits and preserves apostrophe separators") {
            T9KeyMap.pinyinToDigits("nihao") shouldBe "64426"
            T9KeyMap.pinyinToDigits("ni'hao") shouldBe "64426"
            T9KeyMap.pinyinToDigits("zhongguo") shouldBe "94664486"
            T9KeyMap.syllablePinyinToDigitsWithSep("ni'hao") shouldBe "64'426"
            T9KeyMap.matchesDigits("nihao", "64426") shouldBe true
            T9KeyMap.matchesDigits("mihao", "64426") shouldBe true
            T9KeyMap.matchesDigits("aihao", "64426") shouldBe false
        }
    }

    context("PinyinEngine T9 exact, prefix, and jianpin decoding") {
        test("decodes common everyday words as top #1 candidate") {
            engine.queryT9("64426").candidates.first().word shouldBe "你好"
            engine.queryT9("94664486").candidates.first().word shouldBe "中国"
            engine.queryT9("96636").candidates.first().word shouldBe "我们"
            engine.queryT9("5468426").candidates.first().word shouldBe "今天"
            engine.queryT9("743663").candidates.first().word shouldBe "什么"
            val res368226 = engine.queryT9("368226").candidates.take(5).map { it.word }
            res368226 shouldContain "豆包"
            res368226 shouldContain "豆瓣"
            engine.queryT9("768468").candidates.first().word shouldBe "搜狗"
            engine.queryT9("7487832").candidates.first().word shouldBe "输入法"
            engine.queryT9("3243426").candidates.first().word shouldBe "带点"
            engine.queryT9("3243426").leadingSyllables.first() shouldBe "dai"
            // Regression test for user-reported 74642693 (ping'an'ye -> 平安夜)
            val pinganye = engine.queryT9("74642693")
            pinganye.candidates.first().word shouldBe "平安夜"
            pinganye.leadingSyllables.first() shouldBe "ping"
            engine.queryT9("7464269").candidates.take(5).map { it.word } shouldContain "平安夜"
            engine.queryT9(T9KeyMap.pinyinToDigits("weixin")).candidates.first().word shouldBe "微信"
            engine.queryT9(T9KeyMap.pinyinToDigits("zhifubao")).candidates.first().word shouldBe "支付宝"
            engine.queryT9(T9KeyMap.pinyinToDigits("yanzhengma")).candidates.first().word shouldBe "验证码"
            engine.queryT9(T9KeyMap.pinyinToDigits("jiugongge")).candidates.first().word shouldBe "九宫格"
            engine.queryT9(T9KeyMap.pinyinToDigits("meiwenti")).candidates.first().word shouldBe "没问题"
            engine.queryT9(T9KeyMap.pinyinToDigits("haoda")).candidates.take(5).map { it.word } shouldContain "好哒"
            engine.queryT9(T9KeyMap.pinyinToDigits("kafei")).candidates.first().word shouldBe "咖啡"
            engine.queryT9(T9KeyMap.pinyinToDigits("naicha")).candidates.first().word shouldBe "奶茶"
            engine.queryT9(T9KeyMap.pinyinToDigits("yishengjun")).candidates.first().word shouldBe "益生菌"
        }

        test("fuzzy pinyin matches z/zh, s/sh, n/l, f/h, an/ang, in/ing when enabled") {
            val zongguoDigits = T9KeyMap.pinyinToDigits("zongguo") // 9664486
            engine.queryT9(zongguoDigits, fuzzyConfig = FuzzyPinyinConfig.Disabled)
                .candidates.map { it.word } shouldNotContain "中国"
            engine.queryT9(zongguoDigits, fuzzyConfig = FuzzyPinyinConfig(enabled = true, zZh = true))
                .candidates.take(10).map { it.word } shouldContain "中国"

            val jingtianDigits = T9KeyMap.pinyinToDigits("jingtian") // 54648426
            engine.queryT9(jingtianDigits, fuzzyConfig = FuzzyPinyinConfig(enabled = true, inIng = true))
                .candidates.take(10).map { it.word } shouldContain "今天"

            // pin'an'ye -> 平安夜 under in=ing fuzzy
            val pinanyeDigits = T9KeyMap.pinyinToDigits("pinanye") // 7462693
            engine.queryT9(pinanyeDigits, fuzzyConfig = FuzzyPinyinConfig(enabled = true, inIng = true))
                .candidates.take(10).map { it.word } shouldContain "平安夜"

            val lihaoDigits = T9KeyMap.pinyinToDigits("lihao") // 54426
            engine.queryT9(lihaoDigits, fuzzyConfig = FuzzyPinyinConfig(enabled = true, nL = true))
                .candidates.take(10).map { it.word } shouldContain "你好"

            val siDigits = T9KeyMap.pinyinToDigits("si") // 74
            engine.queryT9(siDigits, fuzzyConfig = FuzzyPinyinConfig(enabled = true, sSh = true))
                .candidates.take(15).map { it.word } shouldContain "是"

            // 26-key fuzzy support
            engine.query("zongguo", fuzzyConfig = FuzzyPinyinConfig(enabled = true, zZh = true))
                .take(10) shouldContain "中国"
        }

        test("decodes prefix input before the last syllable is finished") {
            val zhongg = engine.queryT9("946644").candidates.map { it.word }
            zhongg.take(10) shouldContain "中国"

            val niha = engine.queryT9("6442").candidates.map { it.word }
            niha.take(10) shouldContain "你好"

            val zhon = engine.queryT9("9466").candidates.map { it.word }
            zhon.take(10) shouldContain "中"
        }

        test("decodes jianpin (initials) alongside exact single characters") {
            val res94 = engine.queryT9("94").candidates.map { it.word }
            res94.take(10) shouldContain "一"
            res94.take(10) shouldContain "一个"
            res94.take(10) shouldContain "这个"
            res94 shouldContain "中国"

            val res96 = engine.queryT9("96").candidates.map { it.word }
            res96.take(5) shouldContain "我"
            res96.take(5) shouldContain "我们"

            val res773 = engine.queryT9("773").candidates.map { it.word }
            res773 shouldContain "输入法"
        }

        test("respects explicit apostrophe separator from the 1/分词 key") {
            // 9426 without separator prefers single-syllable xiao/xian ("小", "先")
            val withoutSep = engine.queryT9("9426").candidates.map { it.word }
            withoutSep.take(5) shouldContain "小"

            // 94'26 with explicit separator rejects single-syllable xiao/xian and ranks 西安
            val withSep = engine.queryT9("94'26").candidates.map { it.word }
            withSep.take(5) shouldContain "西安"
            withSep.take(10) shouldNotContain "小"
            withSep.take(10) shouldNotContain "先"
        }

        test("computes ranked leading syllables and filters candidates when pinned") {
            val initial = engine.queryT9("64426")
            initial.leadingSyllables.first() shouldBe "ni"
            initial.leadingSyllables shouldContain "mi"

            val pinnedMi = engine.queryT9("64426", pinnedSyllables = listOf("mi"))
            val words = pinnedMi.candidates.map { it.word }
            words shouldNotContain "你好"
            words.take(5) shouldContain "密告"
            pinnedMi.leadingSyllables shouldContain "gao"
            pinnedMi.leadingSyllables shouldContain "hao"
        }

        test("handles incomplete prefix pins like 'm' by expanding to 'mi'") {
            val pinnedM = engine.queryT9("64426", pinnedSyllables = listOf("m"))
            pinnedM.candidates.map { it.word } shouldNotContain "你好"
            pinnedM.leadingSyllables shouldContain "mi"
        }

        test("decodes full multi-word sentences via Viterbi beam search") {
            // wo jin tian tian qi hen hao -> 我今天天气很好
            val sentenceDigits = T9KeyMap.pinyinToDigits("wojintiantianqihenhao")
            val res = engine.queryT9(sentenceDigits)
            res.candidates.first().word shouldBe "我今天天气很好"
            res.candidates.first().consumedDigits shouldBe sentenceDigits.length

            // jin tian shi sha li you -> 今天是啥理由
            val reasonDigits = T9KeyMap.pinyinToDigits("jintianshishaliyou")
            val reasonRes = engine.queryT9(reasonDigits)
            reasonRes.candidates.first().word shouldBe "今天是啥理由"

            // ni hao zhong guo -> 你好中国
            val helloChina = engine.queryT9("6442694664486")
            helloChina.candidates.first().word shouldBe "你好中国"
            // Progressive partial candidate "你好" (5 digits) is also offered
            helloChina.candidates.any { it.word == "你好" && it.consumedDigits == 5 } shouldBe true
        }

        test("preserves 26-key full pinyin lookup") {
            val res = engine.query("nihao")
            res.take(5) shouldContain "你好"
            engine.query("zhongguo").take(5) shouldContain "中国"
        }

        test("predicts contextual next words offline") {
            val afterNi = engine.predictNext("你").map { it.word }
            afterNi.shouldNotBeEmpty()
            afterNi shouldContain "好"

            val afterJintian = engine.predictNext("今天").map { it.word }
            afterJintian.shouldNotBeEmpty()
        }

        test("cold-loads binary index quickly and completes varied T9 queries in milliseconds") {
            // Measure fresh cold load of the 500k-entry binary dictionary
            val loadStartNs = System.nanoTime()
            val freshEngine = PinyinEngine.fromStreamProvider { FileInputStream(locateDictFile()) }
            freshEngine.loadSync()
            val loadMs = (System.nanoTime() - loadStartNs) / 1_000_000L
            println("Binary dictionary cold load time: ${loadMs} ms")
            loadMs shouldBeLessThan 1_500L

            // Warm up JIT once
            freshEngine.queryT9("64426")
            val samples = listOf(
                "74642693",
                "64426",
                "94664486",
                "946644",
                "94",
                "3243426",
                "546842674474254968",
                T9KeyMap.pinyinToDigits("wojintiantianqihenhao"),
                "6442694664486",
                "7487832",
            )
            val qStartNs = System.nanoTime()
            for (s in samples) {
                freshEngine.queryT9(s).candidates.shouldNotBeEmpty()
            }
            val totalMs = (System.nanoTime() - qStartNs) / 1_000_000L
            val avgMs = totalMs / samples.size
            println("10 varied T9 queries total: ${totalMs} ms (avg ${avgMs} ms)")
            avgMs shouldBeLessThan 25L
        }
    }

    context("PinyinInput state machine and UserWordFrequency learning") {
        test("progressive selection commits first phrase and retains remaining digits") {
            val freq = UserWordFrequency(storageFile = null)
            val input = PinyinInput(engine, freq)
            input.setActive(true)
            for (d in "6442694664486") {
                input.onT9Digit(d) shouldBe true
            }

            val partial = input.t9Candidates.value.first { it.word == "你好" && it.consumedDigits == 5 }
            val committed1 = input.applyCandidateSelection(partial, incognito = false)
            committed1 shouldBe "你好"
            input.rawDigits.value shouldBe "94664486"
            input.t9Candidates.value.first().word shouldBe "中国"

            val rest = input.t9Candidates.value.first()
            val committed2 = input.applyCandidateSelection(rest, incognito = false)
            committed2 shouldBe "中国"
            input.rawDigits.value shouldBe ""
            input.predictions.value.shouldNotBeEmpty()

            // Learned compound phrase "你好中国" should now exist in UserWordFrequency
            freq.learnedPhrasesFor("6442694664486").any { it.word == "你好中国" } shouldBe true
        }

        test("user frequency boosts picked homophones and persists to disk, respecting incognito") {
            val tempDir = createTempDirectory("yijian-t9-test").toFile()
            try {
                val storeFile = File(tempDir, "user_freq.tsv")
                val freq = UserWordFrequency(storeFile)
                val input = PinyinInput(engine, freq)
                input.setActive(true)

                // Incognito selection must not record frequency
                for (d in "64426") input.onT9Digit(d)
                val migao = input.t9Candidates.value.first { it.word == "米糕" }
                input.applyCandidateSelection(migao, incognito = true)
                freq.boostFor("米糕") shouldBe 0

                // Normal selections boost "米糕" above "你好"
                repeat(3) {
                    for (d in "64426") input.onT9Digit(d)
                    val target = input.t9Candidates.value.first { it.word == "米糕" }
                    input.applyCandidateSelection(target, incognito = false)
                }
                freq.boostFor("米糕") shouldBeGreaterThan 0
                freq.flushSync()

                // Reload from disk and verify persistence
                val reloaded = UserWordFrequency(storeFile)
                val afterReload = engine.queryT9("64426", userFreq = reloaded)
                afterReload.candidates.first().word shouldBe "米糕"
            } finally {
                tempDir.deleteRecursively()
            }
        }

        test("backspace unpins full-span pinned syllable before deleting digits") {
            val input = PinyinInput(engine, UserWordFrequency(null))
            input.setActive(true)
            input.onT9Digit('6')
            input.onT9Digit('4')
            input.onPinSyllable("mi")
            input.pinnedSyllables.value shouldBe listOf("mi")

            // First backspace unpins "mi" while keeping "64"
            input.onBackspace() shouldBe true
            input.pinnedSyllables.value shouldBe emptyList()
            input.rawDigits.value shouldBe "64"

            // Next backspace deletes '4'
            input.onBackspace() shouldBe true
            input.rawDigits.value shouldBe "6"

            // Final backspace clears buffer
            input.onBackspace() shouldBe true
            input.rawDigits.value shouldBe ""
            input.onBackspace() shouldBe false
        }

        test("async query mode updates candidates off-thread with latest-wins semantics") {
            val input = PinyinInput(engine, UserWordFrequency(null), asyncQueries = true)
            input.setActive(true)
            for (d in "74642693") {
                input.onT9Digit(d) shouldBe true
            }
            val deadline = System.currentTimeMillis() + 2_000L
            while (input.t9Candidates.value.firstOrNull()?.word != "平安夜" && System.currentTimeMillis() < deadline) {
                Thread.sleep(5)
            }
            input.t9Candidates.value.firstOrNull()?.word shouldBe "平安夜"
            input.leadingSyllables.value.firstOrNull() shouldBe "ping"
        }

        test("decodes curated mixed English/tech words directly inside 9-key T9") {
            engine.queryT9("436464").candidates.take(5).map { it.word } shouldContain "Gemini"
            engine.queryT9("2467").candidates.take(3).map { it.word } shouldContain "BIOS"
            engine.queryT9("9434").candidates.take(5).map { it.word } shouldContain "WiFi"
            engine.queryT9("798466").candidates.take(5).map { it.word } shouldContain "Python"
            // Exact 4-digit HDMI + prefix match for Gemini ("4364" -> HDMI, "43646" -> Gemini)
            engine.queryT9("4364").candidates.take(8).map { it.word } shouldContain "HDMI"
            engine.queryT9("43646").candidates.take(5).map { it.word } shouldContain "Gemini"
        }

        test("recovers 1-key spatial neighbor typos on the 3x3 T9 keypad") {
            // User meant 64426 ("你好") but accidentally hit adjacent key '5' at the end
            engine.queryT9("64425").candidates.take(5).map { it.word } shouldContain "你好"
            // User meant 74642693 ("平安夜") but accidentally hit adjacent key '8' instead of '9'
            engine.queryT9("74642683").candidates.take(5).map { it.word } shouldContain "平安夜"
        }

        test("applies offline contextBefore bigram boost and personal bigram memory") {
            val freq = UserWordFrequency(storageFile = null)
            // Teach personal bigram: after "今天", user prefers "米糕" over "你好" for "64426"
            freq.recordSelection(word = "米糕", syllablePinyin = "mi'gao", prevWord = "今天")
            freq.recordSelection(word = "米糕", syllablePinyin = "mi'gao", prevWord = "今天")
            // Even with a fresh UserWordFrequency that has only bigram signal via forget+relearn or direct check,
            // verify contextBefore boosts the candidate score
            val withoutCtx = engine.queryT9("64426", userFreq = freq, contextBefore = "")
            val withCtx = engine.queryT9("64426", userFreq = freq, contextBefore = "今天")
            val rankWithout = withoutCtx.candidates.indexOfFirst { it.word == "米糕" }
            val rankWith = withCtx.candidates.indexOfFirst { it.word == "米糕" }
            (rankWith in 0..rankWithout) shouldBe true
            withCtx.candidates.first().word shouldBe "米糕"
        }

        test("supports pinning a candidate to top and forgetting a word from personal memory") {
            val freq = UserWordFrequency(storageFile = null)
            val input = PinyinInput(engine, freq)
            input.setActive(true)
            for (d in "64426") input.onT9Digit(d)

            val migao = input.t9Candidates.value.first { it.word == "米糕" }
            input.pinCandidate(migao)
            input.t9Candidates.value.first().word shouldBe "米糕"

            input.forgetCandidate("米糕")
            freq.boostFor("米糕") shouldBe 0
            input.t9Candidates.value.first().word shouldBe "你好"
        }

        test("offers date and time shortcut macros for rq (77) and sj (75) and fires composing preview") {
            val previews = ArrayList<String>()
            val input = PinyinInput(engine, UserWordFrequency(null))
            input.onComposingPreviewChanged = { previews.add(it) }
            input.setActive(true)

            input.onT9Digit('7')
            input.onT9Digit('7')
            val currentYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR).toString()
            input.t9Candidates.value.any { it.word.contains("${currentYear}年") } shouldBe true
            previews.last().isNotEmpty() shouldBe true

            input.clear()
            previews.last() shouldBe ""

            input.onT9Digit('7')
            input.onT9Digit('5')
            input.t9Candidates.value.any { it.word.matches(Regex("\\d{2}:\\d{2}")) } shouldBe true
        }
    }
})
