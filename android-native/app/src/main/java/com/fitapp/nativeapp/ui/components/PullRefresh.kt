package com.fitapp.nativeapp

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.pullrefresh.pullRefresh
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// 由一个连续的位移驱动拖动、驻留和收起。滚动容器始终按原尺寸测量。
internal class PullMotion(private val scope: CoroutineScope, private val threshold: Float) {
    private var distance by mutableFloatStateOf(0f)
    private var settling: Job? = null
    var holding by mutableStateOf(false)
        private set
    val progress: Float get() {
        val fraction = distance / threshold
        val excess = (fraction - 1f).coerceAtLeast(0f)
        return if (fraction <= 1f) fraction else 1f + excess / (1f + 2f * excess)
    }

    fun drag(delta: Float): Float {
        if (holding || (distance == 0f && delta <= 0f)) return 0f
        settling?.cancel()
        val previous = distance
        distance = (distance + delta).coerceIn(0f, threshold * 3f)
        // Once fully extended, keep the system overscroll from stretching the list underneath.
        return if (delta > 0f) delta else distance - previous
    }

    private suspend fun settle(to: Float, duration: Int) {
        animate(distance, to, animationSpec = tween(duration, easing = TabEase)) { value, _ ->
            distance = value
        }
    }

    fun release(velocity: Float, request: () -> Unit, busy: () -> Boolean): Float {
        if (holding || distance <= 0f) return 0f
        settling?.cancel()
        if (distance >= threshold) {
            request()
            hold(busy)
        } else {
            settling = scope.launch { settle(0f, 230) }
        }
        return velocity.coerceAtLeast(0f)
    }

    fun hold(busy: () -> Boolean) {
        if (holding) return
        settling?.cancel()
        holding = true
        settling = scope.launch {
            settle(threshold, 175)
            // 极快响应也保留短暂的确认反馈，慢请求则等待页面真正加载完。
            delay(145)
            snapshotFlow { busy() }.first { !it }
            holding = false
            settle(0f, 260)
        }
    }
}

@Composable
fun Refreshable(app: FitApp, content: @Composable () -> Unit) {
    var refreshing by remember(app, app.epoch) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    PullRefreshBox(refreshing, onRefresh = {
        refreshing = true
        scope.launch {
            try { app.refreshFromPull() } finally { refreshing = false }
        }
    }, content = content)
}

@OptIn(ExperimentalMaterialApi::class)
@Composable
internal fun PullRefreshBox(
    refreshing: Boolean, enabled: Boolean = true, onRefresh: () -> Unit, content: @Composable () -> Unit
) {
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { 160.dp.toPx() }
    val motion = remember(scope, threshold) { PullMotion(scope, threshold) }
    val busy = rememberUpdatedState(refreshing)
    val request = rememberUpdatedState(onRefresh)
    LaunchedEffect(refreshing, motion) {
        if (refreshing) motion.hold { busy.value }
    }
    Box(Modifier.fillMaxSize().pullRefresh(
        onPull = { motion.drag(it) },
        onRelease = { velocity -> motion.release(velocity, { request.value() }, { busy.value }) },
        enabled = enabled && !refreshing
    )) {
        content()
        val visible by remember(motion) { derivedStateOf { motion.progress > 0f } }
        if (visible) RefreshDisc(motion, Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun RefreshDisc(motion: PullMotion, modifier: Modifier) {
    val holding = motion.holding
    val spin = rememberInfiniteTransition(label = "刷新")
    val rotation = spin.animateFloat(0f, 360f,
        infiniteRepeatable(tween(840, easing = LinearEasing)), label = "进度")
    Box(modifier.size(36.dp)
        .graphicsLayer {
            val progress = motion.progress
            translationY = (50.dp.toPx() * progress) - size.height
            alpha = ((progress - .14f) / .54f).coerceIn(0f, 1f)
        }
        .shadow(4.dp, CircleShape, ambientColor = FrostShadow, spotColor = FrostShadow)
        .background(Surface, CircleShape)
        .semantics { contentDescription = if (holding) "正在刷新" else "下拉刷新" },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(18.dp)) {
            val ratio = motion.progress.coerceIn(0f, 1f)
            val style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
            drawCircle(Tint, style = style)
            drawArc(Muted, rotation.value - 90f,
                270f * ratio, false, style = style)
        }
    }
}
