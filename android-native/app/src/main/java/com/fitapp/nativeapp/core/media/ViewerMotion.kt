package com.fitapp.nativeapp

import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs

private fun Offset.bounded(limit: Offset) = Offset(x.coerceIn(-limit.x, limit.x), y.coerceIn(-limit.y, limit.y))

/** 交互直接写入绘制层。只有离开触点后的复位和双击缩放才使用动画。 */
internal class ViewerMotion(private val scope: CoroutineScope) {
    var scale by mutableFloatStateOf(1f)
        private set
    var pan by mutableStateOf(Offset.Zero)
        private set
    var drag by mutableStateOf(Offset.Zero)
        private set
    private var settling: Job? = null
    private var finish: (() -> Unit)? = null

    fun grab() {
        settling?.cancel()
        settling = null
        finish = null
    }

    fun finishImmediately() {
        val complete = finish
        grab()
        complete?.invoke()
    }

    fun follow(delta: Offset) { drag += delta }

    fun release(velocity: Offset, enabled: Boolean) {
        if (drag == Offset.Zero) return
        grab()
        if (!enabled) {
            drag = Offset.Zero
            return
        }
        // 将初速限制在当前位置可吸收的范围，避免甩动后穿过中心反向摇摆。
        val start = drag
        val initial = velocity.bounded(Offset(abs(start.x), abs(start.y)) * 14f)
        finish = { drag = Offset.Zero }
        settling = scope.launch {
            animate(Offset.VectorConverter, start, Offset.Zero, initial,
                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow,
                    visibilityThreshold = Offset(.5f, .5f))) { value, _ -> drag = value }
            drag = Offset.Zero
            finish = null
        }
    }

    private fun anchoredPan(size: IntSize, image: Size, top: Float, origin: Offset, next: Float, delta: Offset): Offset {
        val center = Offset(size.width / 2f, size.height / 2f)
        fun shift(zoom: Float) = Offset(0f, photoCenterShift(size.width.toFloat(), size.height.toFloat(), image, top, zoom))
        val anchored = (pan + drag + shift(scale) + center - origin) * (next / scale)
        return (anchored + origin - center + delta - shift(next)).bounded(photoPanLimit(size.width, size.height, image, next))
    }

    fun transform(size: IntSize, image: Size, top: Float, origin: Offset, factor: Float, delta: Offset) {
        val next = (scale * factor).coerceIn(1f, 4f)
        pan = anchoredPan(size, image, top, origin, next, delta)
        scale = next
        drag = Offset.Zero
    }

    fun toggleZoom(size: IntSize, image: Size, top: Float, tap: Offset, enabled: Boolean) {
        grab()
        val from = scale
        val start = pan
        val release = drag
        val target = if (from == 1f) 2.5f else 1f
        val end = anchoredPan(size, image, top, tap, target, Offset.Zero)
        fun complete() {
            scale = target
            pan = end
            drag = Offset.Zero
        }
        if (!enabled) return complete()
        finish = ::complete
        settling = scope.launch {
            animate(0f, 1f, animationSpec = tween(FitMotion.Tab, easing = FitEase)) { progress, _ ->
                scale = from + (target - from) * progress
                pan = start + (end - start) * progress
                drag = release * (1f - progress)
            }
            complete()
            finish = null
        }
    }
}

@Composable
internal fun Zoomable(
    app: FitApp, file: File, move: (Int) -> Unit, close: () -> Unit,
    hasPrevious: Boolean = true, hasNext: Boolean = true
) = key(file) {
    ViewerImage(app, file, move, close, hasPrevious, hasNext)
}

@Composable
private fun ViewerImage(
    app: FitApp, file: File, move: (Int) -> Unit, close: () -> Unit,
    hasPrevious: Boolean, hasNext: Boolean
) {
    val status = WindowInsets.statusBars
    val inViewer = LocalViewerVisible.current != null
    var imageSize by remember { mutableStateOf(Size.Zero) }
    var invalid by remember { mutableStateOf(false) }
    if (invalid) {
        Label("图片无法解码，可尝试保存原件", color = Surface)
        return
    }
    val scope = rememberCoroutineScope()
    val motion = remember { ViewerMotion(scope) }
    val enabled = LocalMotionEnabled.current
    val animate by rememberUpdatedState(enabled)
    val navigate by rememberUpdatedState(move)
    val dismiss by rememberUpdatedState(close)
    val previous by rememberUpdatedState(hasPrevious)
    val next by rememberUpdatedState(hasNext)
    LaunchedEffect(enabled) { if (!enabled) motion.finishImmediately() }
    val reveal = animateFloatAsState(if (imageSize == Size.Zero) 0f else 1f,
        if (enabled) tween(FitMotion.Short, easing = FitEase) else snap(), label = "照片解码")
    AsyncImage(model = file, contentDescription = "照片", imageLoader = app.images, contentScale = ContentScale.Fit,
        onSuccess = { state ->
            val drawable = state.result.drawable
            imageSize = Size(drawable.intrinsicWidth.toFloat(), drawable.intrinsicHeight.toFloat())
        },
        onError = { invalid = true }, modifier = Modifier.fillMaxSize()
            .pointerInput(file) {
                detectTapGestures(onDoubleTap = {
                    val top = if (inViewer) status.getTop(this).toFloat() else 0f
                    motion.toggleZoom(size, imageSize, top, it, animate)
                })
            }
            .pointerInput(file) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    motion.grab()
                    val velocity = VelocityTracker()
                    velocity.addPosition(down.uptimeMillis, down.position)
                    var travel = Offset.Zero
                    var zooming = motion.scale > 1f
                    var claimed = false
                    var cancelled = false
                    val canGoBack = previous
                    val canGoForward = next
                    fun displayDistance(raw: Float) =
                        if ((raw > 0f && !canGoBack) || (raw < 0f && !canGoForward)) raw * .35f else raw
                    do {
                        val event = awaitPointerEvent()
                        val delta = event.calculatePan()
                        val prior = travel
                        travel += delta
                        zooming = zooming || event.changes.size > 1
                        claimed = claimed || event.changes.size > 1 || travel.getDistance() > viewConfiguration.touchSlop
                        if (event.changes.any { it.isConsumed }) cancelled = true
                        if (!cancelled && zooming && claimed) {
                            val origin = event.calculateCentroid(useCurrent = false)
                            if (origin != Offset.Unspecified) {
                                val top = if (inViewer) status.getTop(this).toFloat() else 0f
                                motion.transform(size, imageSize, top, origin, event.calculateZoom(), delta)
                            }
                        } else if (!cancelled && !zooming) {
                            val point = event.changes.first()
                            velocity.addPosition(point.uptimeMillis, point.position)
                            if (claimed) motion.follow(Offset(displayDistance(travel.x) - displayDistance(prior.x), delta.y))
                        }
                        // 放大后仍要让外层双击识别器接收到轻触的 up，才能复原。
                        if (claimed) event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    val speed = if (cancelled || zooming) Offset.Zero else velocity.calculateVelocity().let { Offset(it.x, it.y) }
                    motion.release(speed, animate)
                    // 仅以本次手指行程决定操作，不能把接住的回弹位移计入阈值。
                    if (!cancelled && !zooming && claimed) {
                        if (abs(travel.x) > 60.dp.toPx() && abs(travel.x) > abs(travel.y))
                            navigate(if (travel.x > 0) -1 else 1)
                        else if (abs(travel.y) > 90.dp.toPx() && abs(travel.y) > abs(travel.x)) dismiss()
                    }
                }
            }
            .graphicsLayer {
                val scale = motion.scale
                scaleX = scale
                scaleY = scale
                val limit = photoPanLimit(size.width.toInt(), size.height.toInt(), imageSize, scale)
                val displacement = motion.pan.bounded(limit) + motion.drag
                val top = if (inViewer) status.getTop(this).toFloat() else 0f
                translationX = displacement.x
                translationY = displacement.y + photoCenterShift(size.width, size.height, imageSize, top, scale)
                alpha = if (enabled) reveal.value else 1f
            })
}
