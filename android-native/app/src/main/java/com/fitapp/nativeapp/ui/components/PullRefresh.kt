package com.fitapp.nativeapp

import android.view.HapticFeedbackConstants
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

// 由一个连续的位移驱动拖动、驻留和收起。滚动容器始终按原尺寸测量。
internal class PullMotion(
    private val scope: CoroutineScope,
    private val threshold: Float,
    private val animated: () -> Boolean = { true },
    private val thresholdFeedback: () -> Unit = {}
) {
    private enum class Phase { Idle, Drag, Return, Hold, Exit }
    private var phase by mutableStateOf(Phase.Idle)
    private var distance by mutableFloatStateOf(0f)
    private var settling: Job? = null
    private var signalled = false
    val holding get() = phase == Phase.Hold
    val spinning get() = holding || phase == Phase.Exit
    val progress: Float get() {
        val fraction = distance / threshold
        val excess = (fraction - 1f).coerceAtLeast(0f)
        return if (fraction <= 1f) fraction else 1f + excess / (1f + 2f * excess)
    }

    fun drag(delta: Float): Float {
        if (holding || delta == 0f || (distance == 0f && delta < 0f)) return 0f
        if (phase != Phase.Drag) {
            settling?.cancel()
            phase = Phase.Drag
            signalled = false
        }
        val previous = distance
        distance = (distance + delta).coerceIn(0f, threshold * 3f)
        if (!signalled && previous < threshold && distance >= threshold) {
            signalled = true
            thresholdFeedback()
        }
        // Once fully extended, keep the system overscroll from stretching the list underneath.
        return if (delta > 0f) delta else distance - previous
    }

    private suspend fun settle(to: Float, velocity: Float) {
        if (!animated() || distance == to) {
            distance = to
            return
        }
        // 保留释放速度。短拉不能因惯性越过触发线，快甩也不会冲过零点。
        val span = abs(distance - to)
        val room = (if (to == 0f) threshold else 3 * threshold) - distance
        val speed = velocity.coerceIn(-12f * span, 6f * minOf(span, room.coerceAtLeast(0f)))
        animate(distance, to, initialVelocity = speed, animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy, stiffness = FitMotion.PullStiffness,
            visibilityThreshold = .003f * threshold
        )) { value, _ ->
            distance = value
        }
        distance = to
    }

    fun release(velocity: Float, request: () -> Unit, busy: () -> Boolean): Float {
        if (phase != Phase.Drag) return 0f
        if (distance <= 0f) {
            phase = Phase.Idle
            return 0f
        }
        if (distance >= threshold) {
            hold(velocity, busy)
            if (!busy()) request()
        } else {
            retract(velocity)
        }
        return velocity.coerceAtLeast(0f)
    }

    private fun retract(velocity: Float) {
        phase = Phase.Return
        settling = scope.launch {
            settle(0f, velocity)
            phase = Phase.Idle
        }
    }

    fun cancelDrag() {
        if (phase == Phase.Drag) retract(0f)
    }

    fun dispose() { settling?.cancel() }

    fun hold(velocity: Float = 0f, busy: () -> Boolean) {
        if (holding) return
        settling?.cancel()
        phase = Phase.Hold
        settling = scope.launch {
            // 确认时间和回到驻留位同步计算，快请求无需再多等待一段动画。
            coroutineScope {
                launch { delay(FitMotion.Short.toLong()) }
                settle(threshold, velocity)
            }
            snapshotFlow { busy() }.first { !it }
            phase = Phase.Exit
            settle(0f, 0f)
            phase = Phase.Idle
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
    val view = LocalView.current
    val animated = rememberUpdatedState(LocalMotionEnabled.current)
    val motion = remember(scope, threshold, view) {
        PullMotion(scope, threshold, { animated.value }) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }
    DisposableEffect(motion) { onDispose { motion.dispose() } }
    val busy = rememberUpdatedState(refreshing)
    val request = rememberUpdatedState(onRefresh)
    LaunchedEffect(refreshing, enabled, motion) {
        if (refreshing) motion.hold { busy.value }
        else if (!enabled) motion.cancelDrag()
    }
    Box(Modifier.fillMaxSize().pullRefresh(
        onPull = { motion.drag(it) },
        onRelease = { velocity ->
            if (enabled) motion.release(velocity, { request.value() }, { busy.value }) else 0f
        },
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
    val rotation = if (motion.spinning && LocalMotionEnabled.current) {
        rememberInfiniteTransition(label = "刷新").animateFloat(0f, 360f,
            infiniteRepeatable(tween(FitMotion.PullSpin, easing = LinearEasing)), label = "进度")
    } else null
    val density = LocalDensity.current
    val style = remember(density) { Stroke(width = with(density) { 2.dp.toPx() }, cap = StrokeCap.Round) }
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
            drawCircle(Tint, style = style)
            drawArc(Muted, (rotation?.value ?: 0f) - 90f,
                270f * ratio, false, style = style)
        }
    }
}
