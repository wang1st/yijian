package dev.patrickgold.florisboard.app.settings.review

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.patrickgold.florisboard.app.design.YijianTheme
import dev.patrickgold.florisboard.yijian.learner.expressions.Expression
import dev.patrickgold.florisboard.yijian.learner.expressions.ExpressionHistory
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

@Composable
internal fun SwipeExpressionRow(entry: Expression, onOpen: () -> Unit, onDeleted: () -> Unit) {
    val colors = YijianTheme.colors
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var offset by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableIntStateOf(1) }
    var deleting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var settling by remember { mutableStateOf<Job?>(null) }

    fun reset() { settling?.cancel(); settling = scope.launch { animate(offset,0f) { value,_ -> offset = value } } }
    fun erase() {
        if(deleting) return
        deleting = true
        scope.launch {
            try {
                ExpressionHistory.shared.erase(entry)
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onDeleted()
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) { android.util.Log.e("ExpressionErase","Failed to erase occurrence",e); error = true; deleting = false; reset() }
        }
    }
    Box(Modifier.fillMaxWidth().onSizeChanged { width = it.width.coerceAtLeast(1) }
.pointerInput(entry,deleting) {
                if(!deleting) detectHorizontalDragGestures(
                    onDragStart = { settling?.cancel(); error = false },
                    onDragCancel = { reset() },
                    onDragEnd = { if(offset >= width*0.55f) erase() else reset() },
                    onHorizontalDrag = { change, delta ->
                        change.consume()
                        offset = (offset+delta).coerceIn(0f,width.toFloat())
                    })
            }
    ) {
        if(offset > 0) Row(Modifier.matchParentSize().background(colors.negative.copy(alpha = 0.12f)).padding(start = 18.dp),
            verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.DeleteOutline,null,tint = colors.negative)
            Text(if(offset > width*0.55f) "松开删除" else "右滑删除",color = colors.negative,fontSize = 14.sp)
        }
        Column(Modifier.fillMaxWidth().offset { IntOffset(offset.roundToInt(),0) }.background(colors.paper)
            .semantics { customActions = listOf(CustomAccessibilityAction("删除这条表达") { erase(); true }) }
.clickable(enabled = !deleting,onClick = onOpen).padding(vertical = 20.dp)) {
            Text(entry.better,fontSize = 22.sp,lineHeight = 31.sp,color = colors.ink)
            if(entry.translation.isNotBlank()) {
                Spacer(Modifier.height(7.dp))
                Text(entry.translation,fontSize = 15.sp,lineHeight = 23.sp,color = colors.inkMuted)
            }
            if (entry.timestamp > 0 || entry.usage.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                val meta = buildString {
                    if (entry.timestamp > 0) {
                        append(
                            Instant.ofEpochMilli(entry.timestamp).atZone(ZoneId.systemDefault())
                                .format(DateTimeFormatter.ofPattern("HH:mm")),
                        )
                    }
                    if (entry.usage.isNotBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append(entry.usage)
                    }
                }
                Text(meta, fontSize = 12.sp, color = colors.inkMuted)
            }
            if(error) Text("删除未完成，请再试一次。",color = colors.negative,fontSize = 13.sp)
        }
    }
}
