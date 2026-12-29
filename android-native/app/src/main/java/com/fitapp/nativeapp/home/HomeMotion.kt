package com.fitapp.nativeapp

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

/** Only the row intersecting the moving footer needs a clipping layer. */
internal data class VisibleMovement(val pixels: Int) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rectangle(Rect(0f, 0f, size.width, pixels.toFloat()))
}

/** 只擦除动作行自身的像素，保留下方的玻璃底色、独立箭头和页脚。 */
internal fun Modifier.movementFade(end: IntState, height: Float, progress: State<Float>) = drawWithCache {
    val bottom = end.intValue.toFloat()
    if (bottom == 0f) return@drawWithCache onDrawWithContent { drawContent() }
    val mask = Brush.verticalGradient(
        listOf(Color.Transparent, Color.Black), startY = bottom - height, endY = bottom
    )
    val bounds = Rect(Offset.Zero, size)
    val paint = Paint()
    onDrawWithContent {
        drawContext.canvas.withSaveLayer(bounds, paint) {
            drawContent()
            drawRect(mask, alpha = 1f - progress.value, blendMode = BlendMode.DstOut)
        }
    }
}

/** Show the real value immediately. A first read or a repeat of the same result needs no accent. */
@Composable
internal fun HomeMetric(value: String, modifier: Modifier, size: Int) {
    val enabled = LocalMotionEnabled.current
    val scale = remember { Animatable(1f) }
    var last by remember { mutableStateOf(value) }
    LaunchedEffect(value, enabled) {
        val changed = last != value && last != "—" && value != "—"
        last = value
        if (enabled && changed) {
            scale.animateTo(1.035f, tween(FitMotion.PressIn, easing = TabEase))
            scale.animateTo(1f, tween(FitMotion.Release, easing = TabEase))
        } else if (scale.value != 1f) scale.snapTo(1f)
    }
    DisplayNum(value, modifier.graphicsLayer {
        scaleX = if (enabled) scale.value else 1f
        scaleY = scaleX
    }, size)
}
