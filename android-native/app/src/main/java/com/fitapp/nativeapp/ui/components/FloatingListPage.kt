package com.fitapp.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

@Composable
internal fun FloatingListPage(
    app: FitApp,
    title: String,
    selecting: Boolean,
    label: String,
    icon: ImageVector,
    onAction: () -> Unit,
    showHeader: Boolean = true,
    onBack: () -> Unit = app::back,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by remember(selecting) { mutableStateOf(true) }
    Box(Modifier.fillMaxSize()) {
        Page(app, title, actions = actions, onBack = onBack, showHeader = showHeader, restoreList = true,
            contentBottom = if (selecting) 36.dp else 88.dp) {
            val scroll = currentListScroll()
            if (!selecting && scroll != null) {
                val threshold = with(LocalDensity.current) { 16.dp.roundToPx() }
                LaunchedEffect(scroll, threshold) {
                    // 以最近的转向点为起点，慢滚也会收放，短距离回弹不会反复切换。
                    var anchor = 0
                    snapshotFlow { scroll.value }.collect { offset ->
                        if (expanded) {
                            anchor = minOf(anchor, offset)
                            if (offset - anchor >= threshold) {
                                expanded = false
                                anchor = offset
                            }
                        } else {
                            anchor = maxOf(anchor, offset)
                            if (offset == 0 || anchor - offset >= threshold) {
                                expanded = true
                                anchor = offset
                            }
                        }
                    }
                }
            }
            content()
        }
        if (!selecting) FitFloatingAction(
            label = label, icon = icon,
            onClick = onAction, expanded = expanded,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = PageGutter, bottom = 20.dp)
        )
    }
}
