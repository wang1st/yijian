package dev.patrickgold.florisboard.app.main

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
import dev.patrickgold.florisboard.app.settings.review.ActionTone
import dev.patrickgold.florisboard.app.settings.review.LessonButton
import dev.patrickgold.florisboard.app.settings.review.Rule
import dev.patrickgold.florisboard.yijian.learner.expressions.ExpressionStore

/**
 * The home screen answers one question: how many of your own sentences are waiting to be said
 * better. Everything else — categories, scenarios, streaks — was noise around that.
 */
@Composable
fun MainHomeScreen() {
    val navController = LocalNavController.current
    val colors = YijianTheme.colors
    val type = YijianTheme.type

    var due by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        total = runCatching { ExpressionStore.all().size }.getOrDefault(0)
        due = runCatching { ExpressionStore.reviewQueue(limit = 50).size }.getOrDefault(0)
        loaded = true
    }

    FlorisScreenNg(
        title = "咕咕",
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

            if (!loaded) {
                Text("…", style = type.display, color = colors.ink)
            } else if (total == 0) {
                Text("还没有可以练的", style = type.title, color = colors.ink)
                Spacer(modifier = Modifier.height(Space.sm))
                Text(
                    "正常用咕咕输入法翻译就行。说对但不够地道的句子会自动收进来，之后在这里练。",
                    style = type.body,
                    color = colors.inkMuted,
                )
            } else {
                Text("$due", style = type.display, color = colors.ink)
                Text(
                    if (due == 0) "今天都练完了 · 共积累 $total 条地道说法"
                    else "条地道说法今天该练 · 共积累 $total 条",
                    style = type.small,
                    color = colors.inkMuted,
                )
                Spacer(modifier = Modifier.height(Space.xl))
                Text(
                    "看中文，把地道的英文拼出来。",
                    style = type.body,
                    color = colors.inkMuted,
                )
                Spacer(modifier = Modifier.height(Space.xl))
                LessonButton(
                    text = if (due == 0) "再练一遍" else "开始练 $due 条",
                    enabled = true,
                    onClick = { navController.navigate(Routes.Settings.ExpressionPractice) },
                    modifier = Modifier.fillMaxWidth(),
                    tone = ActionTone.Correct,
                )
            }

            Spacer(modifier = Modifier.height(Space.xxl))
            Rule()
            Spacer(modifier = Modifier.height(Space.lg))
            Text(
                text = "翻译设置",
                style = type.body,
                color = colors.ink,
                modifier = Modifier.clickable { navController.navigate(Routes.Settings.Translation) },
            )
            Spacer(modifier = Modifier.height(Space.xxl))
        }
    }
}
