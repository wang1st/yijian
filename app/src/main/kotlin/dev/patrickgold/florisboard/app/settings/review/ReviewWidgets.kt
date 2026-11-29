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

package dev.patrickgold.florisboard.app.settings.review

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.yijian.core.speak.AudioPlayer
import dev.patrickgold.florisboard.yijian.core.speak.SpeechClient
import dev.patrickgold.florisboard.yijian.learner.practice.ReviewCard
import dev.patrickgold.florisboard.lib.devtools.flogError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val prefs by FlorisPreferenceStore

// ---- choice-based exercise UI -------------------------------------------------------

/** Visual state of a multiple-choice option. */
enum class ChoiceState { IDLE, CORRECT, WRONG }

/** Speaks [text] through the existing TTS pipeline. Fire-and-forget. */
internal fun speakSentence(text: String) {
    if (text.isBlank()) return
    // Synthesis blocks, playback does not: fetch on IO, then play on Main.
    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        runCatching {
            val client = SpeechClient(prefs.translation.baseUrl.get(), prefs.translation.apiKey.get())
            val wav = client.synthesize(text)
            withContext(Dispatchers.Main) { AudioPlayer.play(wav) }
        }.onFailure { flogError { "yijian exercise tts: ${it.message}" } }
    }
}

/** Human-readable name for an exercise type from either generator. */
internal fun typeHint(type: String): String = when (type) {
    "CLOZE" -> "选出正确的词填进空格"
    "LISTEN" -> "听一句英文，选出你听到的内容"
    "FIX_ERROR" -> "这句话有一处错，选出正确版本"
    "MEANING" -> "这句话是什么意思"
    else -> "把这句话翻回英文"
}

// ---- exercise detail (source + history) ---------------------------------------------

/**
 * Everything behind the current question, behind a single "详情" toggle:
 *
 * - where the sentence came from (the user's own message, and when)
 * - what they wrote versus what it should be
 * - every correction, tagged by kind, with the rule
 * - how many times this card has been seen and missed
 *
 * The point is that answering wrong is not a dead end: the learner can immediately see what
 * they were trying to say and why it was wrong.
 */
@Composable
internal fun ExerciseDetail(
    card: ReviewCard,
    expanded: Boolean,
    onToggle: () -> Unit,
    /** Model-written generalisation of the pattern, for cards with no recorded mistake. */
    usage: String = "",
    moreExamples: List<String> = emptyList(),
) {
    val entry = card.entry
    val dateText = remember(entry.timestamp) {
        java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA)
            .format(java.util.Date(entry.timestamp))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(duoCardBg()),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (expanded) "题目详情 ▴" else "题目详情 ▾",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = DuoBlue,
                modifier = Modifier.weight(1f),
            )
            // Only worth showing once the card has actually been practised.
            if (card.reps > 0) {
                Text(
                    text = "练过 ${card.reps} 次" + if (card.lapses > 0) " · 忘过 ${card.lapses} 次" else "",
                    fontSize = 10.sp,
                    color = duoTextMuted(),
                )
            }
        }
        if (expanded) {
            Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
                DetailSection("来源") {
                    Text(
                        text = "$dateText · 你当时在咕咕输入法里输入",
                        fontSize = 11.sp,
                        color = duoTextMuted(),
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = "“${entry.original.ifBlank { entry.corrected }}”",
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    )
                }
                if (entry.original.isNotBlank() && entry.original != entry.corrected) {
                    DetailSection("地道说法") {
                        Text(entry.corrected, fontSize = 14.sp, lineHeight = 20.sp, color = DuoGreen)
                    }
                }
                if (entry.translation.isNotBlank()) {
                    DetailSection("中文") {
                        Text(entry.translation, fontSize = 14.sp, lineHeight = 20.sp)
                    }
                }
                if (entry.corrections.isNotEmpty()) {
                    DetailSection("你当时的错误") {
                        entry.corrections.forEach { c ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TagChip(c.tag)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "${c.wrong} → ${c.right}",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            if (c.why.isNotBlank()) {
                                Text(
                                    text = c.why,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    color = duoTextMuted(),
                                    modifier = Modifier.padding(start = 2.dp, top = 2.dp, bottom = 4.dp),
                                )
                            }
                        }
                    }
                }
                if (entry.note.isNotBlank()) {
                    DetailSection("老师点评") {
                        Text(entry.note, fontSize = 13.sp, lineHeight = 19.sp)
                    }
                }
                // No mistake recorded: the lesson is the pattern, so show how far it reaches.
                if (usage.isNotBlank() || moreExamples.isNotEmpty()) {
                    DetailSection("举一反三") {
                        if (usage.isNotBlank()) {
                            Text(usage, fontSize = 13.sp, lineHeight = 19.sp)
                        }
                        moreExamples.forEach { example ->
                            Row(modifier = Modifier.padding(top = 4.dp)) {
                                Text("·", fontSize = 13.sp, color = DuoGreen)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(example, fontSize = 13.sp, lineHeight = 19.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailSection(title: String, content: @Composable () -> Unit) {
    Spacer(modifier = Modifier.height(10.dp))
    Text(
        text = title,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        color = duoTextMuted(),
    )
    Spacer(modifier = Modifier.height(3.dp))
    content()
}

/** Coloured label for the mistake kind, so the weak point is readable at a glance. */
@Composable
private fun TagChip(tag: String) {
    val color = when (tag) {
        "拼写" -> DuoRed
        "语法" -> DuoBlue
        "用词" -> DuoGold
        else -> DuoGreen
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(color.copy(alpha = 0.18f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = tag.ifBlank { "表达" },
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = color,
        )
    }
}
