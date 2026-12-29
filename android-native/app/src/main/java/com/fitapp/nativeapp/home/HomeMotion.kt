package com.fitapp.nativeapp

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

/** Only the row intersecting the moving footer needs a clipping layer. */
internal data class VisibleMovement(val pixels: Int) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rectangle(Rect(0f, 0f, size.width, pixels.toFloat()))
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
