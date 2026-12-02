package dev.patrickgold.florisboard.app.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.currentBackStackEntryAsState
import dev.patrickgold.florisboard.app.LocalNavController
import dev.patrickgold.florisboard.app.Routes
import dev.patrickgold.florisboard.app.design.YijianTheme

enum class MainTab(val label: String) {
    HOME("表达簿"), REVIEW("练习"), SETTINGS("设置")
}

@Composable
fun MainNavigationBar() {
    val nav = LocalNavController.current
    val entry by nav.currentBackStackEntryAsState()
    val destination = entry?.destination
    val selected = when {
        destination?.hierarchy?.any { it.hasRoute(Routes.Settings.Review::class) } == true -> MainTab.REVIEW
        destination?.hierarchy?.any { it.hasRoute(Routes.Settings.Home::class) } == true -> MainTab.SETTINGS
        else -> MainTab.HOME
    }
    MainNavigationContent(selected) { tab ->
        val route: Any = when(tab) {
            MainTab.HOME -> Routes.Main.Home
            MainTab.REVIEW -> Routes.Settings.Review
            MainTab.SETTINGS -> Routes.Settings.Home
        }
        nav.navigate(route) {
            popUpTo(nav.graph.startDestinationId) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
}

@Composable
internal fun MainNavigationContent(selected: MainTab, onSelect: (MainTab) -> Unit) {
    val colors = YijianTheme.colors
    val haptic = LocalHapticFeedback.current
    Box(Modifier.fillMaxWidth().background(colors.paper).navigationBarsPadding().padding(horizontal = 16.dp,vertical = 10.dp)) {
        Surface(shape = RoundedCornerShape(26.dp), color = colors.sheet,
            border = BorderStroke(1.dp,colors.rule.copy(alpha = 0.7f)), shadowElevation = 7.dp) {
            Row(Modifier.fillMaxWidth().padding(6.dp),horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                MainTab.entries.forEach { tab ->
                    val active = tab == selected
                    val interaction = remember { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    val scale by animateFloatAsState(if(pressed) 0.92f else 1f,
                        animationSpec = spring(dampingRatio = 0.65f, stiffness = 650f),label = "navigationPress")
                    val fill by animateColorAsState(if(active) colors.accent.copy(alpha = 0.13f) else colors.sheet,
                        label = "navigationFill")
                    Column(Modifier.weight(1f).scale(scale).clip(RoundedCornerShape(21.dp))
                        .background(fill).selectable(selected = active,role = Role.Tab,
                            interactionSource = interaction,indication = androidx.compose.foundation.LocalIndication.current,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if(!active) onSelect(tab)
                            }).heightIn(min = 66.dp).padding(vertical = 9.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Icon(navigationIcon(tab),contentDescription = null,
                            tint = if(active) colors.accent else colors.inkMuted,modifier = Modifier.size(25.dp))
                        Text(tab.label,fontSize = 12.sp,fontWeight = if(active) FontWeight.SemiBold else FontWeight.Medium,
                            color = if(active) colors.accent else colors.inkMuted)
                    }
                }
            }
        }
    }
}
