package com.fitapp.nativeapp

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize

// 在绘制时读进度，长列表的多选切换不逐帧重排文字。
@Composable
internal fun Modifier.selectionTint(active: Boolean, color: Color = Wash, shape: Shape? = null): Modifier {
    val amount = rememberFillFraction(if (active) 1f else 0f)
    return drawBehind {
        if (amount.value <= 0f) return@drawBehind
        if (shape == null) drawRect(color, alpha = amount.value)
        else drawOutline(shape.createOutline(size, layoutDirection, this), color, alpha = amount.value)
    }
}

/** The pill follows actual cells, including RTL, variable label widths and large type. */
@Composable
internal fun MovingSelection(
    selected: Int, count: Int,
    content: @Composable RowScope.((Int) -> Modifier) -> Unit
) {
    val bounds = remember(count) { mutableStateMapOf<Int, Rect>() }
    val enabled = LocalMotionEnabled.current
    val position = if (enabled) key(count) {
        animateFloatAsState(selected.toFloat(), tween(FitMotion.State, easing = TabEase), label = "分段选择")
    } else rememberUpdatedState(selected.toFloat())
    Row(Modifier.drawBehind {
        if (selected !in 0 until count) return@drawBehind
        val index = position.value.coerceIn(0f, (count - 1).toFloat())
        val left = index.toInt()
        val start = bounds[left] ?: return@drawBehind
        val end = bounds[left + 1] ?: start
        val pill = lerp(start, end, index - left)
        drawRoundRect(Tint, pill.topLeft, pill.size, CornerRadius(pill.height / 2))
    }) {
        content { index ->
            Modifier.onPlaced { cell -> bounds[index] = Rect(cell.positionInParent(), cell.size.toSize()) }
        }
    }
}

@Composable
internal fun SegmentItems(
    labels: List<String>, selected: Int, weighted: Boolean, contrastSelection: Boolean,
    slim: Boolean, change: (Int) -> Unit
) {
    MovingSelection(selected, labels.size) { anchor ->
        labels.forEachIndexed { index, label ->
            val active = selected == index
            val item = if (weighted) Modifier.weight(1f) else Modifier
            Box(item.then(anchor(index)).clip(CircleShape)
                .fitSelectable(active, role = Role.Tab) { change(index) }
                .padding(vertical = if (slim) 5.dp else 8.dp,
                    horizontal = if (contrastSelection && labels.size == 2) 16.dp else 12.dp),
                contentAlignment = androidx.compose.ui.Alignment.Center) {
                Label(label, size = 13, bold = active, color = if (contrastSelection && !active) Muted else Ink)
            }
        }
    }
}
