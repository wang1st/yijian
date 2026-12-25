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

package dev.patrickgold.florisboard.app.settings.pinyin

import androidx.compose.material3.ListItemDefaults
import androidx.compose.runtime.Composable
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.app.components.FlorisScreenNg
import dev.patrickgold.florisboard.app.components.ScrollableScreenColumn
import dev.patrickgold.florisboard.app.components.SegmentedListColumn
import dev.patrickgold.jetpref.datastore.ui.SwitchPreference

@Composable
fun PinyinScreen() {
    val prefs by FlorisPreferenceStore

    FlorisScreenNg(
        title = "中文拼音与智能输入",
        previewFieldVisible = true,
    ) { contentPadding ->
        ScrollableScreenColumn(contentPadding) {
            SegmentedListColumn(title = "输入习惯与智能增强") {
                val count = 5
                SwitchPreference(
                    prefs.pinyin.chineseLayoutT9,
                    shapes = ListItemDefaults.segmentedShapes(0, count),
                    title = "中文默认使用九宫格",
                    summary = "开启为九宫格拼音，关闭为 26 键全键盘拼音（也可长按「中」键随时切换）",
                )
                SwitchPreference(
                    prefs.pinyin.voiceDirectCommit,
                    shapes = ListItemDefaults.segmentedShapes(1, count),
                    title = "语音默认顺滑直出上屏",
                    summary = "长按空格说话松手后自动去口癖加标点并直接输入；左滑松手可切换为英文翻译学习",
                )
                SwitchPreference(
                    prefs.pinyin.autoRecordChineseLearning,
                    shapes = ListItemDefaults.segmentedShapes(2, count),
                    title = "中文与语音自动记入学习记录",
                    summary = "后台静默整理你输入的中文和语音，生成地道英语口语表达与讲解，存入「我的表达」与学习报告",
                )
                SwitchPreference(
                    prefs.pinyin.inlineComposingEnabled,
                    shapes = ListItemDefaults.segmentedShapes(3, count),
                    title = "输入框内联实时预览",
                    summary = "打字时把首选词实时带下划线预览到输入框中（部分 App 兼容性不同，默认关闭）",
                )
                SwitchPreference(
                    prefs.pinyin.cloudRerankEnabled,
                    shapes = ListItemDefaults.segmentedShapes(4, count),
                    title = "云端语境智能重排",
                    summary = "长句输入时异步结合上下文给出更精准的云端候选词，不阻塞本地毫秒级首选",
                )
            }

            SegmentedListColumn(title = "模糊拼音总开关") {
                SwitchPreference(
                    prefs.pinyin.fuzzyEnabled,
                    shapes = ListItemDefaults.segmentedShapes(0, 1),
                    title = "启用模糊拼音",
                    summary = "开启后可自动兼容平翘舌、前后鼻音及常用声母模糊拼写（支持九宫格与全键盘）",
                )
            }

            SegmentedListColumn(title = "声母模糊") {
                val count = 6
                SwitchPreference(
                    prefs.pinyin.fuzzyZZh,
                    enabledIf = { prefs.pinyin.fuzzyEnabled isEqualTo true },
                    shapes = ListItemDefaults.segmentedShapes(0, count),
                    title = "z = zh",
                    summary = "例如：zong ↔ zhong（中国）、zi ↔ zhi",
                )
                SwitchPreference(
                    prefs.pinyin.fuzzyCCh,
                    enabledIf = { prefs.pinyin.fuzzyEnabled isEqualTo true },
                    shapes = ListItemDefaults.segmentedShapes(1, count),
                    title = "c = ch",
                    summary = "例如：ci ↔ chi、ceng ↔ cheng",
                )
                SwitchPreference(
                    prefs.pinyin.fuzzySSh,
                    enabledIf = { prefs.pinyin.fuzzyEnabled isEqualTo true },
                    shapes = ListItemDefaults.segmentedShapes(2, count),
                    title = "s = sh",
                    summary = "例如：si ↔ shi（是）、san ↔ shan",
                )
                SwitchPreference(
                    prefs.pinyin.fuzzyNL,
                    enabledIf = { prefs.pinyin.fuzzyEnabled isEqualTo true },
                    shapes = ListItemDefaults.segmentedShapes(3, count),
                    title = "n = l",
                    summary = "例如：ni ↔ li（你好）、nan ↔ lan",
                )
                SwitchPreference(
                    prefs.pinyin.fuzzyFH,
                    enabledIf = { prefs.pinyin.fuzzyEnabled isEqualTo true },
                    shapes = ListItemDefaults.segmentedShapes(4, count),
                    title = "f = h",
                    summary = "例如：fan ↔ han、fu ↔ hu",
                )
                SwitchPreference(
                    prefs.pinyin.fuzzyLR,
                    enabledIf = { prefs.pinyin.fuzzyEnabled isEqualTo true },
                    shapes = ListItemDefaults.segmentedShapes(5, count),
                    title = "l = r",
                    summary = "例如：lu ↔ ru、lan ↔ ran",
                )
            }

            SegmentedListColumn(title = "韵母模糊") {
                val count = 5
                SwitchPreference(
                    prefs.pinyin.fuzzyAnAng,
                    enabledIf = { prefs.pinyin.fuzzyEnabled isEqualTo true },
                    shapes = ListItemDefaults.segmentedShapes(0, count),
                    title = "an = ang",
                    summary = "例如：san ↔ sang、fan ↔ fang",
                )
                SwitchPreference(
                    prefs.pinyin.fuzzyEnEng,
                    enabledIf = { prefs.pinyin.fuzzyEnabled isEqualTo true },
                    shapes = ListItemDefaults.segmentedShapes(1, count),
                    title = "en = eng",
                    summary = "例如：shen ↔ sheng、hen ↔ heng",
                )
                SwitchPreference(
                    prefs.pinyin.fuzzyInIng,
                    enabledIf = { prefs.pinyin.fuzzyEnabled isEqualTo true },
                    shapes = ListItemDefaults.segmentedShapes(2, count),
                    title = "in = ing",
                    summary = "例如：jin ↔ jing（今天）、min ↔ ming",
                )
                SwitchPreference(
                    prefs.pinyin.fuzzyIanIang,
                    enabledIf = { prefs.pinyin.fuzzyEnabled isEqualTo true },
                    shapes = ListItemDefaults.segmentedShapes(3, count),
                    title = "ian = iang",
                    summary = "例如：jian ↔ jiang、xian ↔ xiang",
                )
                SwitchPreference(
                    prefs.pinyin.fuzzyUanUang,
                    enabledIf = { prefs.pinyin.fuzzyEnabled isEqualTo true },
                    shapes = ListItemDefaults.segmentedShapes(4, count),
                    title = "uan = uang",
                    summary = "例如：guan ↔ guang、chuan ↔ chuang",
                )
            }
        }
    }
}
