package dev.patrickgold.florisboard.app.settings.review

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import dev.patrickgold.florisboard.app.LocalNavController
import dev.patrickgold.florisboard.app.components.FlorisScreenNg
import dev.patrickgold.florisboard.app.design.Space
import dev.patrickgold.florisboard.app.design.YijianTheme
import kotlinx.coroutines.launch
import dev.patrickgold.florisboard.yijian.learner.expressions.Expression
import dev.patrickgold.florisboard.yijian.learner.expressions.ExpressionStore

/**
 * The one exercise: read a meaning in Chinese, rebuild it in idiomatic English.
 *
 * Nothing else is asked. Whether the learner remembered it is decided by the tiles rather than
 * by self-report, and a phrase too fragmentary to rebuild (a bare "have some") is shown rather
 * than drilled — pretending it was a sentence would teach the wrong shape.
 */
@Composable
fun ExpressionPracticeScreen() {
    val navController = LocalNavController.current
    val colors = YijianTheme.colors
    val type = YijianTheme.type

    var queue by remember { mutableStateOf<List<Expression>>(emptyList()) }
    var index by remember { mutableIntStateOf(0) }
    var checked by remember { mutableStateOf(false) }
    var rightCount by remember { mutableIntStateOf(0) }
    var tiles by remember { mutableStateOf<TileState?>(null) }
    var done by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        val due = runCatching { ExpressionStore.reviewQueue(limit = 10) }.getOrDefault(emptyList())
        queue = if (due.isNotEmpty()) due
        else runCatching { ExpressionStore.all().shuffled().take(10) }.getOrDefault(emptyList())
        done = queue.isEmpty()
    }

    val current = queue.getOrNull(index)

    FlorisScreenNg(
        title = "练地道说法",
        previewFieldVisible = false,
        compactAppBar = true,
        background = colors.paper,
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .padding(horizontal = Space.gutter),
        ) {
            when {
                done -> Summary(total = queue.size, right = rightCount) { navController.popBackStack() }

                current == null -> Spacer(Modifier.height(Space.xl))

                else -> {
                    val target = current.better.trim()
                    val rebuildable = target.isRebuildable()

                    Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        Spacer(Modifier.height(Space.lg))
                        Text("${index + 1} / ${queue.size}", style = type.small, color = colors.inkMuted)
                        Spacer(Modifier.height(Space.lg))

                        // The meaning, not the sentence: recall is reproducing, not recognising.
                        Text(current.translation.ifBlank { current.original }, style = type.title, color = colors.ink)
                        Spacer(Modifier.height(Space.sm))
                        Text(
                            text = "你当时写的：${current.original}",
                            style = type.small,
                            color = colors.inkMuted,
                        )

                        Spacer(Modifier.height(Space.xl))

                        if (rebuildable) {
                            Text("点词拼句，再点已选词可撤回", style = type.small, color = colors.inkMuted)
                            Spacer(Modifier.height(Space.sm))
                            val state = tiles ?: TileState(target).also { tiles = it }
                            WordBankAnswer(state = state)
                        } else {
                            // A fragment ("have some", "Isn't ... nice too?") cannot be rebuilt
                            // into a sentence; show the answer and let them move on.
                            Text("地道说法", style = type.small, color = colors.inkMuted)
                            Spacer(Modifier.height(Space.xs))
                            Text(target, style = type.title, color = colors.ink)
                        }

                        if (checked) {
                            Spacer(Modifier.height(Space.lg))
                            val ok = if (rebuildable) tiles?.isComplete == true else true
                            Text(
                                text = if (ok) "对了" else "正确的是：$target",
                                style = type.body,
                                color = if (ok) colors.ink else colors.ink,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (current.why.isNotBlank()) {
                                Spacer(modifier = Modifier.height(Space.xs))
                                Text(current.why, style = type.small, color = colors.inkMuted)
                            }
                        }
                        Spacer(Modifier.height(Space.xl))
                    }

                    if (!checked) {
                        LessonButton(
                            text = if (rebuildable) "检查" else "记住了",
                            enabled = !rebuildable || tiles?.placed?.isNotEmpty() == true,
                            onClick = {
                                if (rebuildable) checked = true
                                else {
                                    // Nothing to grade: show it, then move on.
                                    tiles = null
                                    if (index + 1 >= queue.size) done = true else index++
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        val ok = if (rebuildable) tiles?.isComplete == true else true
                        LessonButton(
                            text = "继续",
                            enabled = true,
                            onClick = {
                                scope.launch { runCatching { ExpressionStore.recordPractice(current, ok) } }
                                if (ok) rightCount++
                                if (index + 1 >= queue.size) done = true else index++
                                checked = false
                                tiles = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            tone = if (ok) ActionTone.Correct else ActionTone.Neutral,
                        )
                    }
                    Spacer(Modifier.height(Space.lg))
                }
            }
        }
    }
}

@Composable
private fun Summary(total: Int, right: Int, onDone: () -> Unit) {
    val colors = YijianTheme.colors
    val type = YijianTheme.type
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = Space.gutter),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("练完了", style = type.display, color = colors.ink)
        Spacer(Modifier.height(Space.sm))
        Text("$total 条里拼对 $right 条", style = type.body, color = colors.inkMuted)
        Spacer(Modifier.height(Space.xl))
        LessonButton("完成", enabled = true, onClick = onDone, modifier = Modifier.fillMaxWidth(), tone = ActionTone.Correct)
    }
}
