package com.fitapp.nativeapp

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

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
                    val action = FloatingActionScroll(threshold)
                    snapshotFlow { scroll.value }.collect { expanded = action.at(it) }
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

/** 以最近的转向点累计距离。慢滚也会收放，短距离回弹不改变目标。 */
internal class FloatingActionScroll(private val threshold: Int) {
    private var anchor = 0
    private var expanded = true

    fun at(offset: Int): Boolean {
        anchor = if (expanded) minOf(anchor, offset) else maxOf(anchor, offset)
        val distance = if (expanded) offset - anchor else anchor - offset
        if (offset == 0 || distance >= threshold) {
            expanded = offset == 0 || !expanded
            anchor = offset
        }
        return expanded
    }
}

@Composable
internal fun FitFloatingAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    expanded: Boolean = false
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val target = if (expanded) 1f else 0f
    val progress = if (LocalMotionEnabled.current) {
        animateFloatAsState(target, tween(if (expanded) FitMotion.State else FitMotion.Release, easing = TabEase),
            label = "悬浮按钮收放")
    } else rememberUpdatedState(target)
    val hasWidth by remember(progress) { derivedStateOf { progress.value > 0f } }

    Row(
        modifier.clickable(source, indication = null, role = Role.Button, onClick = onClick)
            .pressFeedback(source, shrink = true)
            .heightIn(min = 52.dp)
            .shadow(9.dp, CircleShape, clip = false, ambientColor = Deep, spotColor = Deep)
            .background(Ember, CircleShape)
            .clip(CircleShape)
            .then(if (focused) Modifier.border(2.dp, Ink, CircleShape) else Modifier)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, if (expanded) null else label, Modifier.size(24.dp), tint = Surface)
        if (expanded || hasWidth) {
            // 文字按原宽测量，反向滚动时从当前宽度接续，避免挤成两行或露出残字。
            Label(label, Modifier.then(if (expanded) Modifier else Modifier.clearAndSetSemantics {})
                .graphicsLayer {
                    clip = true
                    alpha = progress.value * progress.value
                }
                .layout { measurable, constraints ->
                    val full = measurable.measure(constraints)
                    val amount = progress.value
                    val width = (full.width * amount).roundToInt()
                    val folded = minOf(52.dp.roundToPx(), full.height)
                    val height = folded + ((full.height - folded) * amount).roundToInt()
                    layout(width, height) { full.placeRelative(0, (height - full.height) / 2) }
                }
                .padding(start = 7.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
                color = Surface, bold = true)
        }
    }
}
