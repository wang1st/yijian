package dev.patrickgold.florisboard.app.settings.review

import androidx.compose.foundation.clickable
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
import androidx.compose.ui.Modifier
import dev.patrickgold.florisboard.app.LocalNavController
import dev.patrickgold.florisboard.app.Routes
import dev.patrickgold.florisboard.app.components.FlorisScreenNg
import dev.patrickgold.florisboard.app.design.Space
import dev.patrickgold.florisboard.app.design.YijianTheme
import dev.patrickgold.florisboard.yijian.learner.expressions.Expression
import dev.patrickgold.florisboard.yijian.learner.expressions.ExpressionStore

/**
 * Review has one job: take the learner's own sentences and make them say them better.
 *
 * Everything that used to live here — mistake categories, scenario practice, mastery counters —
 * answered "what is wrong with you", which is not the question. The only useful thing to show is
 * how many of your own sentences you have not yet learned to say naturally.
 */
@Composable
fun ReviewHomeScreen() {
    val navController = LocalNavController.current
    val colors = YijianTheme.colors
    val type = YijianTheme.type

    var due by remember { mutableStateOf<List<Expression>>(emptyList()) }
    var total by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val all = runCatching { ExpressionStore.all() }.getOrDefault(emptyList())
        val queue = runCatching { ExpressionStore.reviewQueue(limit = 50) }.getOrDefault(emptyList())
        total = all.size
        due = queue
        loaded = true
    }

    FlorisScreenNg(
        title = "复习",
        previewFieldVisible = false,
        navigationIconVisible = false,
        mainNavigationVisible = true,
        compactAppBar = true,
        background = colors.paper,
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Space.gutter),
        ) {
            Spacer(modifier = Modifier.height(Space.xxl))

            Text(
                text = if (!loaded) "…" else "${due.size}",
                style = type.display,
                color = colors.ink,
            )
            Text(
                text = if (total == 0) "还没有积累地道说法" else "条地道说法今天该练 · 共积累 $total 条",
                style = type.small,
                color = colors.inkMuted,
            )

            Spacer(modifier = Modifier.height(Space.lg))

            if (total == 0) {
                Text(
                    text = "用咕咕输入法正常翻译，说对但不够地道的句子会自动收进来。",
                    style = type.body,
                    color = colors.inkMuted,
                )
            } else {
                Text(
                    text = "看中文，把地道的英文拼出来。",
                    style = type.body,
                    color = colors.inkMuted,
                )
            }

            Spacer(modifier = Modifier.height(Space.xl))

            if (due.isNotEmpty()) {
                LessonButton(
                    text = "开始练今天的 ${due.size} 条",
                    enabled = true,
                    onClick = { navController.navigate(Routes.Settings.ExpressionPractice) },
                    modifier = Modifier.fillMaxWidth(),
                    tone = ActionTone.Correct,
                )
            } else if (total > 0) {
                Text("今天练完了，明天再来。", style = type.body, color = colors.inkMuted)
                Spacer(modifier = Modifier.height(Space.md))
                Text(
                    text = "再练一遍",
                    style = type.body,
                    color = colors.ink,
                    modifier = Modifier.clickable { navController.navigate(Routes.Settings.ExpressionPractice) },
                )
            }

            Spacer(modifier = Modifier.height(Space.xxl))
            Rule()
            Spacer(modifier = Modifier.height(Space.lg))
            Text(
                text = "看全部 $total 条",
                style = type.body,
                color = colors.ink,
                modifier = Modifier.clickable { navController.navigate(Routes.Settings.ReviewHistory) },
            )
            Spacer(modifier = Modifier.height(Space.xxl))
        }
    }
}
