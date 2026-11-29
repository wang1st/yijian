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

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import dev.patrickgold.florisboard.app.design.Shape
import dev.patrickgold.florisboard.app.design.YijianTheme
import dev.patrickgold.florisboard.app.design.Space
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.patrickgold.florisboard.app.components.FlorisScreenNg
import dev.patrickgold.florisboard.yijian.learner.practice.Grade
import dev.patrickgold.florisboard.yijian.learner.practice.ReviewAi
import dev.patrickgold.florisboard.yijian.learner.practice.ReviewCard
import dev.patrickgold.florisboard.yijian.learner.practice.ReviewStore
import kotlinx.coroutines.launch

/**
 * Practice screen.
 *
 * Rendering only: every decision about the flow lives in [PracticeSession]. The screen reads
 * [SessionState] and forwards taps, which is what keeps the "answered but nothing happens"
 * class of bug out of the UI layer.
 */
@Composable
fun ReviewPracticeScreen() {
    val scope = rememberCoroutineScope()

    val session = remember {
        PracticeSession(object : SessionHost {
            override suspend fun loadQueue() = ReviewStore.dueQueue()

            override suspend fun prepareExercise(card: ReviewCard, others: List<ReviewCard>): ReviewAi.AiExercise? {
                val primary = card.entry.corrections.firstOrNull()
                return ReviewAi.makeExercise(
                    english = card.entry.corrected.ifBlank { card.entry.original },
                    chinese = card.entry.translation,
                    box = card.box,
                    isNew = card.isNew,
                    knownMistakes = card.entry.corrections.map { "${it.wrong} → ${it.right}" },
                    mistakeTag = primary?.tag.orEmpty(),
                    wrongText = primary?.wrong.orEmpty(),
                    rightText = primary?.right.orEmpty(),
                )
            }

            override suspend fun gradeAi(target: String, answer: String, chinese: String) =
                ReviewAi.gradeAnswer(target, answer, chinese)

            override suspend fun recordGrade(cardId: String, grade: Grade) =
                ReviewStore.grade(cardId, grade)
        })
    }
    LaunchedEffect(Unit) { session.start() }

    val st = session.state

    val navController = dev.patrickgold.florisboard.app.LocalNavController.current
    val finished = st.phase == SessionPhase.DONE

    FlorisScreenNg(
        title = "今日练习",
        previewFieldVisible = false,
        // The celebration fills the screen edge to edge.
        navigationIconVisible = !finished,
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (finished) PaddingValues(0.dp) else contentPadding)
                .padding(horizontal = if (finished) 0.dp else 16.dp),
        ) {
            when (st.phase) {
                SessionPhase.LOADING -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator(color = YijianTheme.colors.inkMuted) }

                SessionPhase.EMPTY -> SessionEmptyState()

                SessionPhase.DONE -> SessionCelebration(
                    total = st.total,
                    good = st.goodCount,
                    onFinish = {
                        // Back to the review tab rather than deeper into the stack.
                        navController.popBackStack()
                    },
                )

                else -> {
                    val card = st.card ?: return@Column
                    SessionBody(
                        session = session,
                        state = st,
                        card = card,
                        onCheck = { answer -> scope.launch { session.check(answer) } },
                        onGrade = { g -> scope.launch { session.grade(g) } },
                    )
                }
            }
        }
    }
}

/** The whole question area: progress, mistake banner, prompt, answer input, feedback, actions. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.SessionBody(
    session: PracticeSession,
    state: SessionState,
    card: ReviewCard,
    onCheck: (String) -> Unit,
    onGrade: (Grade) -> Unit,
) {
    val colors = YijianTheme.colors
    val type = YijianTheme.type

    // Progress as a hairline with a filled portion: present, not celebrated.
    ProgressLine(
        progress = (state.index + if (state.phase == SessionPhase.GRADED) 1 else 0) / state.total.toFloat(),
    )
    Spacer(modifier = Modifier.height(Space.md))
    Text(
        text = "${state.index + 1} / ${state.total}",
        style = type.label,
        color = colors.inkMuted,
    )
    Spacer(modifier = Modifier.height(Space.xl))

    // Choice questions render options instead of an assembly area; computed once up here so
    // both the scroll content and the bottom action can branch on it.
    val choices = state.aiExercise?.choices?.map { PickedChoice(it.first, it.second) }
        ?: state.exercise?.choices?.map { PickedChoice(it.text, it.correct) }
        ?: emptyList()

    val tiles = if (choices.isEmpty()) rememberTileState(card.id, state.target) else null

    Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        // The error this card exists to drill, named before the question.
        val mistakes = card.entry.corrections
        if (mistakes.isNotEmpty()) {
            MistakeLine(
                wrong = mistakes.first().wrong,
                right = mistakes.first().right,
                why = mistakes.first().why,
                extra = mistakes.size - 1,
            )
            Spacer(modifier = Modifier.height(Space.xl))
        }

        PromptBlock(state = state)
        Spacer(modifier = Modifier.height(Space.xl))

        if (choices.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                choices.forEachIndexed { i, choice ->
                    val surface = when {
                        state.phase != SessionPhase.GRADED -> SurfaceState.Neutral
                        choice.correct -> SurfaceState.Correct
                        state.picked?.text == choice.text -> SurfaceState.Wrong
                        else -> SurfaceState.Recessed
                    }
                    ChoiceSurface(
                        index = i + 1,
                        text = choice.text,
                        state = surface,
                        onClick = if (state.phase == SessionPhase.QUESTION) {
                            { session.pick(choice) }
                        } else null,
                    )
                }
            }
        } else if (tiles != null) {
            WordBankAnswer(tiles, editable = state.phase == SessionPhase.QUESTION,
                onPlaced = session::markAnswerStarted, showHint = true)
        }

        Spacer(modifier = Modifier.height(Space.xl))
        ExerciseDetail(
            card = card,
            expanded = state.detailOpen,
            onToggle = { session.toggleDetail() },
            usage = state.aiExercise?.usage.orEmpty(),
            moreExamples = state.aiExercise?.moreExamples.orEmpty(),
        )
    }

    Spacer(modifier = Modifier.height(Space.xl))

    // One action per state: CHECK (disabled until an answer exists) then CONTINUE.
    // Grading is automatic — the self-assessment row is gone, the diff decides.
    if (state.phase == SessionPhase.QUESTION && choices.isEmpty()) {
        PageAction(
            text = "检查",
            enabled = tiles?.placed?.isNotEmpty() == true,
            onClick = { tiles?.let { onCheck(it.answer()) } },
        )
    } else if (state.canAdvance) {
        PageAction(
            text = "继续",
            enabled = true,
            onClick = { onGrade(session.autoGrade()) },
        )
    }
    Spacer(modifier = Modifier.height(Space.xl))
}

/** A hairline that fills. No pill, no stop indicator, no shine. */
@Composable
private fun ProgressLine(progress: Float) {
    val colors = YijianTheme.colors
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(colors.rule),
    ) {
        Box(
            modifier = Modifier
                .width(maxWidth * progress.coerceIn(0f, 1f))
                .fillMaxHeight()
                .background(colors.ink),
        )
    }
}

/** The question, set at display size. This is the loudest thing on the screen, by design. */
@Composable
private fun PromptBlock(state: SessionState) {
    val colors = YijianTheme.colors
    val type = YijianTheme.type
    val isListen = state.typeName == "LISTEN"
    val spoken = state.aiExercise?.speak ?: state.card?.entry?.corrected.orEmpty()

    Text(
        text = typeHint(state.typeName),
        style = type.label,
        color = colors.inkMuted,
    )
    Spacer(modifier = Modifier.height(Space.md))

    if (isListen) {
        LaunchedEffect(spoken) { speakSentence(spoken) }
        SpeakerButton(onClick = { speakSentence(spoken) })
    } else {
        Text(
            text = state.aiExercise?.prompt
                ?: state.exercise?.prompt
                ?: state.card?.entry?.translation.orEmpty(),
            style = type.display,
            color = colors.ink,
        )
    }
}

/** An answer option: a numbered line with a hairline, not a filled card. */
@Composable
private fun ChoiceSurface(
    index: Int,
    text: String,
    state: SurfaceState,
    onClick: (() -> Unit)?,
) {
    val colors = YijianTheme.colors
    val type = YijianTheme.type
    val accent = when (state) {
        SurfaceState.Correct -> colors.positive
        SurfaceState.Wrong -> colors.negative
        else -> colors.ink
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .background(
                if (state == SurfaceState.Recessed) colors.paper else colors.sheet,
                Shape.sheet,
            )
            .then(
                if (state == SurfaceState.Correct || state == SurfaceState.Wrong) {
                    Modifier.border(
                        1.dp,
                        accent,
                        Shape.sheet,
                    )
                } else {
                    Modifier
                }
            )
            .clickable(enabled = onClick != null) { onClick?.invoke() }
            .padding(horizontal = Space.lg, vertical = Space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "$index",
            style = type.figure,
            color = if (state == SurfaceState.Recessed) colors.inkMuted else accent,
        )
        Spacer(modifier = Modifier.width(Space.md))
        Text(
            text = text,
            style = type.body,
            color = if (state == SurfaceState.Recessed) colors.inkMuted else colors.ink,
        )
    }
}

/** The mistake this card drills: a hairline and two lines of type, no coloured banner. */
@Composable
private fun MistakeLine(wrong: String, right: String, why: String, extra: Int) {
    val colors = YijianTheme.colors
    val type = YijianTheme.type
    Row(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(if (why.isBlank()) 24.dp else 44.dp)
                .background(colors.warning),
        )
        Spacer(modifier = Modifier.width(Space.md))
        Column {
            Text(
                text = "易错点" + if (extra > 0) "  +$extra" else "",
                style = type.label,
                color = colors.inkMuted,
            )
            Spacer(modifier = Modifier.height(Space.xs))
            Text(text = "$wrong → $right", style = type.body, color = colors.ink)
            if (why.isNotBlank()) {
                Spacer(modifier = Modifier.height(Space.xs))
                Text(text = why, style = type.small, color = colors.inkMuted)
            }
        }
    }
}

/** The page action: accent when enabled, ruled outline when not. */
@Composable
private fun PageAction(text: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = YijianTheme.colors
    val type = YijianTheme.type
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .background(
                if (enabled) colors.accent else colors.paper,
                Shape.action,
            )
            .then(
                if (enabled) Modifier else Modifier.border(
                    1.dp,
                    colors.rule,
                    Shape.action,
                )
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = type.body,
            fontWeight = FontWeight.Medium,
            color = if (enabled) colors.onAccent else colors.inkMuted,
        )
    }
}


@Composable
private fun SessionEmptyState() {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("🎉", fontSize = 56.sp)
        Spacer(modifier = Modifier.height(12.dp))
        Text("今日没有待复习的卡片", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(6.dp))
        Text("平时用咕咕输入法翻译的句子会自动变成卡片。", style = YijianTheme.type.small, color = YijianTheme.colors.inkMuted)
    }
}

