package dev.patrickgold.florisboard.app.settings.review

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
import dev.patrickgold.florisboard.app.LocalNavController
import dev.patrickgold.florisboard.app.Routes
import dev.patrickgold.florisboard.app.components.FlorisScreenNg
import dev.patrickgold.florisboard.app.design.YijianTheme
import dev.patrickgold.florisboard.yijian.learner.expressions.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.*
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExpressionBookScreen(embedded: Boolean = true) {
    val nav = LocalNavController.current
    val colors = YijianTheme.colors
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val pages: ExpressionPages = viewModel()
    val entries = pages.entries
    var syncing by remember { mutableStateOf(false) }
    var syncError by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var date by rememberSaveable { mutableStateOf("") }
    var calendar by rememberSaveable { mutableStateOf(false) }
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable(detail) { mutableStateOf(false) }
    var copied by remember(detail) { mutableStateOf(false) }

    LifecycleResumeEffect(Unit) {
        val job = scope.launch {
            pages.first(query,date,force = pages.loaded && pages.revision != ExpressionHistory.shared.revision)
            syncing = true
            try {
                val changed = ExpressionHistory.shared.sync()
                if(changed || pages.revision != ExpressionHistory.shared.revision) {
                    pages.first(query,date,force = true)
                }
                syncError = false
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) { syncError = true }
            finally { syncing = false }
        }
        onPauseOrDispose { job.cancel() }
    }
    LaunchedEffect(query,date) {
        if(query.isNotEmpty()) delay(200)
        val resetPosition = !pages.loaded || !pages.matchesFilter(query,date)
        pages.first(query,date)
        if(resetPosition) listState.scrollToItem(0)
    }
    LaunchedEffect(listState,pages) {
        snapshotFlow {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val total = listState.layoutInfo.totalItemsCount
            last >= total-6 && pages.hasMore && !pages.loading && !pages.error
        }.distinctUntilChanged().collect { nearEnd -> if(nearEnd) pages.more() }
    }
    val groups = remember(entries) { entries.groupBy(ExpressionHistory::day) }

    FlorisScreenNg(title = "我的表达", previewFieldVisible = false, compactAppBar = true,
        navigationIconVisible = !embedded, mainNavigationVisible = embedded, background = colors.paper,
        actions = {}
    ) { padding ->
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = query, onValueChange = { query = it },
                        modifier = Modifier.weight(1f), singleLine = true,
                        placeholder = { Text("搜中文或英文", maxLines = 1, fontSize = 14.sp) },
                        leadingIcon = { Icon(Icons.Outlined.Search,null) },
                        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                            Icon(Icons.Outlined.Close,"清除搜索")
                        } }, shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                    IconButton(onClick = { calendar = true }) { Icon(Icons.Outlined.CalendarMonth,"按日期查找") }
                }
                if (date.isNotEmpty()) TextButton(onClick = { date = "" }) {
                    Text("$date  ×", color = colors.ink)
                }
                Spacer(Modifier.height(20.dp))
            }
            if(pages.error) item {
                TextButton(onClick = { scope.launch { pages.retry() } }) { Text("读取失败，点此重试") }
            }
            if(syncError) item {
                TextButton(onClick = { scope.launch {
                    try {
                        ExpressionHistory.shared.sync()
                        pages.first(query,date,force = true)
                        syncError = false
                    } catch(e: CancellationException) { throw e }
                    catch(e: Exception) { syncError = true }
                } }) { Text("部分旧记录尚未同步，点此重试") }
            }
            if(!pages.loaded && !pages.error) item { CircularProgressIndicator(color = colors.inkMuted) }
            if(syncing && entries.isEmpty()) item {
                Text("正在整理旧记录…",color = colors.inkMuted,fontSize = 14.sp)
            }
            if (pages.loaded && entries.isEmpty() && !pages.loading && !syncing) item {
                Text(if (!pages.hasAny) "把想说的话，慢慢收进来。" else "没有找到这句表达",
                    fontSize = 23.sp, lineHeight = 32.sp, color = colors.ink)
                Spacer(Modifier.height(10.dp))
                Text(if (!pages.hasAny) "中文输入、语音输入或主动翻译后，地道英语口语与讲解会自动按时间留在这里。"
                    else "试试原来的写法、中文片段，或扩大日期范围。", color = colors.inkMuted)
                if (query.isNotEmpty() || date.isNotEmpty()) TextButton(onClick = { query = ""; date = "" }) { Text("清除筛选") }
            }
            groups.forEach { (day, rows) ->
                item(key = "day-$day") {
                    Text(dayLabel(day), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.inkMuted,
                        modifier = Modifier.padding(top = 12.dp,bottom = 4.dp))
                }
                rows.forEach { entry ->
                    item(key = ExpressionHistory.id(entry)) {
                        SwipeExpressionRow(entry, onOpen = { detail = ExpressionHistory.id(entry) },
                            onDeleted = {
                                pages.removed(entry)
                            })
                        HorizontalDivider(color = colors.rule, thickness = 0.5.dp)
                    }
                }
            }
            if(pages.loading && pages.loaded) item {
                Box(Modifier.fillMaxWidth().padding(16.dp),contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(22.dp),color = colors.inkMuted,strokeWidth = 2.dp)
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
    val selected = entries.firstOrNull { ExpressionHistory.id(it) == detail }
    if (selected != null) ModalBottomSheet(onDismissRequest = { detail = null }, containerColor = colors.paper) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (selected.usage.isNotBlank()) {
                Text(selected.usage, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.inkMuted)
            }
            Text(selected.better, fontSize = 26.sp, lineHeight = 36.sp, color = colors.ink)
            Text(selected.translation, fontSize = 16.sp, color = colors.inkMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(selected.better)); copied = true }) {
                    Icon(Icons.Outlined.ContentCopy,null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                    Text(if (copied) "已复制" else "复制")
                }
                Button(enabled = selected.translation.isNotBlank(), onClick = { detail = null; nav.navigate(Routes.Settings.SingleExpression(ExpressionHistory.id(selected))) }) {
                    Text("练这一句")
                }
            }
            if (selected.why.isNotBlank()) {
                Text("地道表达讲解", fontSize = 13.sp, color = colors.inkMuted)
                Text(selected.why, fontSize = 16.sp, lineHeight = 25.sp, color = colors.ink)
            }
            if (selected.original != selected.better && selected.original != selected.translation) {
                TextButton(onClick = { expanded = !expanded }) { Text("对照原句") }
            }
            if (expanded) Text(selected.original, fontSize = 16.sp, lineHeight = 25.sp, color = colors.inkMuted)
        }
    }
    if (calendar) BookCalendar(date, onDismiss = { calendar = false }, onSelect = { date = it; calendar = false })
}

private fun dayLabel(day: String): String = when(day) {
    "" -> "日期未知"
    LocalDate.now().toString() -> "今天"
    LocalDate.now().minusDays(1).toString() -> "昨天"
    else -> LocalDate.parse(day).format(DateTimeFormatter.ofPattern("yyyy 年 M 月 d 日"))
}

@Composable
private fun BookCalendar(selected: String, onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    val colors = YijianTheme.colors
    var monthText by rememberSaveable { mutableStateOf((selected.takeIf { it.isNotEmpty() }
        ?.let { YearMonth.from(LocalDate.parse(it)) } ?: YearMonth.now()).toString()) }
    val month = YearMonth.parse(monthText)
    var days by remember(month) { mutableStateOf<Set<String>>(emptySet()) }
    var failed by remember(month) { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(month,retry) {
        try {
            days = withContext(Dispatchers.IO) { ExpressionHistory.shared.daysInMonth(month) }
            failed = false
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) { failed = true }
    }
    AlertDialog(onDismissRequest = onDismiss, containerColor = colors.paper, confirmButton = {
        TextButton(onClick = onDismiss) { Text("关闭") }
    }, text = {
        Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton(onClick = { monthText = month.minusMonths(1).toString() }) { Icon(Icons.Outlined.ChevronLeft,"上个月") }
                Text("${month.year} 年 ${month.monthValue} 月", color = colors.ink)
                IconButton(onClick = { monthText = month.plusMonths(1).toString() }) { Icon(Icons.Outlined.ChevronRight,"下个月") }
            }
            if(failed) TextButton(onClick = { retry++ }) { Text("读取日期失败，点此重试") }
            Row { listOf("一","二","三","四","五","六","日").forEach { Text(it,Modifier.weight(1f), color = colors.inkMuted) } }
            val offset = month.atDay(1).dayOfWeek.value - 1
            repeat((offset + month.lengthOfMonth() + 6) / 7) { week ->
                Row(Modifier.fillMaxWidth()) {
                    repeat(7) { column ->
                        val number = week*7 + column-offset+1
                        val day = if(number in 1..month.lengthOfMonth()) month.atDay(number).toString() else ""
                        val available = day in days
                        Box(Modifier.weight(1f).heightIn(min = 48.dp)
                            .clickable(enabled = available) { onSelect(day) }, contentAlignment = Alignment.Center) {
                            if(day.isNotEmpty()) Text("$number${if(available) "·" else ""}",
                                fontWeight = if(available) FontWeight.SemiBold else FontWeight.Normal,
                                color = if(available) colors.ink else colors.inkMuted.copy(alpha = 0.45f))
                        }
                    }
                }
            }
        }
    })
}
