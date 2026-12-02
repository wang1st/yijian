package dev.patrickgold.florisboard.app.settings.review

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.patrickgold.florisboard.app.LocalNavController
import dev.patrickgold.florisboard.app.Routes
import dev.patrickgold.florisboard.app.components.FlorisScreenNg
import dev.patrickgold.florisboard.app.design.YijianTheme
import dev.patrickgold.florisboard.yijian.learner.expressions.*
import dev.patrickgold.florisboard.yijian.learner.practice.ReviewAi
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

@Composable
fun ExpressionPracticeScreen(embedded: Boolean = false, expressionId: String? = null) {
    val nav = LocalNavController.current
    val colors = YijianTheme.colors
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val preferences = remember { LocalPracticePreferences(context) }
    val sessionKey = expressionId ?: "daily"
    var ids by remember { mutableStateOf<List<String>>(emptyList()) }
    var queue by remember { mutableStateOf<List<Expression>>(emptyList()) }
    var index by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var outcome by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var round by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf<TileState?>(null) }
    var attempt by remember { mutableStateOf("") }

    fun checkpoint() {
        preferences.write(sessionKey, JSONObject().put("ids",JSONArray(ids)).put("index",index)
            .put("seed",state?.seed ?: 0).put("placed",JSONArray(state?.placed.orEmpty()))
            .put("day",java.time.LocalDate.now().toString()).put("feedback",feedback).put("outcome",outcome).put("attempt",attempt))
    }
    LifecycleResumeEffect(sessionKey,round) {
        val job = scope.launch {
        try {
            ExpressionHistory.shared.sync()
            val previous = preferences.read(sessionKey)
            val completed = previous != null && previous.optInt("index") >= (previous.optJSONArray("ids")?.length() ?: 0)
            val saved = if(completed && (expressionId != null || previous?.optString("day") != java.time.LocalDate.now().toString())) null else previous
            val oldIds = saved?.getJSONArray("ids")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            val restored = withContext(Dispatchers.IO) { oldIds.mapNotNull(ExpressionHistory.shared::find) }
            queue = if (oldIds.isNotEmpty() && restored.size == oldIds.size) {
                restored
            } else if(expressionId != null) withContext(Dispatchers.IO) { listOfNotNull(ExpressionHistory.shared.find(expressionId)) }
            else ExpressionStore.reviewQueue(50).filter { it.better.isRebuildable() &&
                it.translation.isNotBlank() && it.better.split(Regex("""\s+""")).size <= 18 }.take(3)
            ids = queue.map(ExpressionHistory::id)
            index = if (oldIds == ids) saved?.optInt("index")?.coerceIn(0,queue.size) ?: 0 else 0
            feedback = if(oldIds == ids) saved?.optString("feedback").orEmpty() else ""
            outcome = if(oldIds == ids) saved?.optString("outcome").orEmpty() else ""
            attempt = if(oldIds == ids) saved?.optString("attempt").orEmpty() else UUID.randomUUID().toString()
            val current = queue.getOrNull(index)
            state = current?.let {
                if(oldIds == ids) TileState(it.better,saved!!.getInt("seed"),
                    saved.optJSONArray("placed")?.let { a -> IntArray(a.length()) { a.getInt(it) } } ?: intArrayOf())
                else TileState(it.better)
            }
            loaded = true
        } catch(e: Exception) { notice = "暂时无法读取练习，点此重试。" }
        }
        onPauseOrDispose { job.cancel() }
    }
    val current = queue.getOrNull(index)
    FlorisScreenNg(title = "练习", previewFieldVisible = false, compactAppBar = true,
        navigationIconVisible = !embedded, mainNavigationVisible = embedded, background = colors.paper) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 24.dp)) {
            when {
                notice.isNotEmpty() && !loaded -> TextButton(onClick = { round++ }) { Text(notice) }
                !loaded -> CircularProgressIndicator()
                current == null -> {
                    Spacer(Modifier.height(40.dp))
                    Text(if(queue.isEmpty()) "给自己留一点轻松。" else "这轮练好了。", fontSize = 28.sp, color = colors.ink)
                    Spacer(Modifier.height(12.dp))
                    Text(if(queue.isEmpty()) "暂时没有到期的短句，去表达簿选一句也可以。" else "练了 ${queue.size} 句",
                        fontSize = 16.sp, color = colors.inkMuted)
                    Spacer(Modifier.height(24.dp))
                    TextButton(onClick = { nav.navigate(Routes.Main.Home) }) { Text("回表达簿") }
                    if(queue.isNotEmpty() && expressionId == null) TextButton(onClick = {
                        preferences.clear(sessionKey); loaded = false; round++
                    }) { Text("再练三句") }
                }
                else -> {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        Spacer(Modifier.height(4.dp))
                        Text("${index+1} / ${queue.size}", fontSize = 13.sp, color = colors.inkMuted)
                        Text(current.translation, fontSize = 25.sp, lineHeight = 35.sp, color = colors.ink)
                        val tiles = state
                        if(tiles != null && current.better.isRebuildable()) WordBankAnswer(tiles,
                            editable = !busy && feedback.isEmpty(), onChanged = { checkpoint() })
                        if(feedback.isNotEmpty()) {
                            Text(feedback,fontSize = 16.sp,lineHeight = 25.sp,color = colors.ink)
                            Text(current.better,fontSize = 22.sp,lineHeight = 31.sp,color = colors.ink)
                            if(current.why.isNotBlank()) Text(current.why,color = colors.inkMuted)
                        }
                        if(notice.isNotBlank()) Text(notice,color = colors.inkMuted)
                    }
                    if(feedback.isEmpty()) {
                        Button(enabled = !busy && state?.placed?.isNotEmpty() == true, onClick = {
                            busy = true
                            scope.launch {
                                try {
                                    if(state?.isComplete == true) {
                                        outcome = "pass"; feedback = "拼出来了。"
                                    } else {
                                        val ai = ReviewAi.gradeAnswer(current.better,state?.answer().orEmpty(),current.translation)
                                        outcome = if(ai.accepted) "pass" else "pending"
                                        feedback = if(ai.accepted) "这个说法也可以。" else "看看一种自然的说法。"
                                    }
                                    checkpoint()
                                } catch(e: Exception) { notice = "暂时无法判断，可以看示例后继续。" }
                                finally { busy = false }
                            }
                        }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(if(busy) "正在检查…" else "检查") }
                        TextButton(enabled = !busy, onClick = {
                            outcome = "hint"; feedback = "先熟悉这句，下次再试。"; checkpoint()
                        }) { Text("想不起来，看示例") }
                    } else Button(enabled = !busy,onClick = {
                        busy = true
                        scope.launch {
                            try {
                                if(outcome != "pending") ExpressionStore.recordPractice(current,outcome == "pass","$sessionKey/$attempt/$index")
                                index++
                                feedback = ""; outcome = ""; notice = ""
                                state = queue.getOrNull(index)?.let { TileState(it.better) }
                                checkpoint()
                            } catch(e: Exception) { notice = "保存进度失败，点继续重试。" }
                            finally { busy = false }
                        }
                    },modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("继续") }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

private class LocalPracticePreferences(context: android.content.Context) {
    private val store = context.getSharedPreferences("expression_rounds",android.content.Context.MODE_PRIVATE)
    fun read(key: String): JSONObject? = store.getString(key,null)?.let { runCatching { JSONObject(it) }.getOrNull() }
    fun write(key: String, value: JSONObject) { store.edit().putString(key,value.toString()).apply() }
    fun clear(key: String) { store.edit().remove(key).apply() }
}
