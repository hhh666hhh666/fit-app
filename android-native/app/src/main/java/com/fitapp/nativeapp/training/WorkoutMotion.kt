package com.fitapp.nativeapp

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

internal class SetReceipt(val move: Int, val row: Int, val record: Boolean) {
    val holdMillis = if (record) 900L else 450L
}

// 完成回执可随时收起。下一次完成的防连点窗口独立计时，关闭动画、手动切动作都不会缩短它。
internal class SetFeedback(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private var protectedUntil by mutableLongStateOf(0L)
    private var receipt by mutableStateOf<SetReceipt?>(null)
    fun dismiss() { receipt = null }

    @Composable
    fun coolingDown(): Boolean {
        val deadline = protectedUntil
        if (deadline == 0L) return false
        LaunchedEffect(deadline) {
            while (deadline == protectedUntil) {
                val remaining = deadline - now()
                if (remaining <= 0L) {
                    protectedUntil = 0L
                    break
                }
                delay(remaining)
            }
        }
        return now() < deadline
    }

    // 只在本机提交成功后调用；写入失败时允许复用同一回调重试。
    fun acknowledgement(move: Int, row: Int, record: Boolean, haptic: () -> Unit): (() -> Unit)? {
        if (now() < protectedUntil) return null
        var sent = false
        return {
            if (!sent) {
                sent = true
                val next = SetReceipt(move, row, record)
                protectedUntil = now() + next.holdMillis
                receipt = next
                haptic()
            }
        }
    }

    @Composable
    fun visible(): SetReceipt? {
        val current = receipt ?: return null
        val motion = LocalMotionEnabled.current
        LaunchedEffect(current, motion) {
            if (motion) delay(current.holdMillis)
            if (receipt === current) dismiss()
        }
        return current.takeIf { motion }
    }
}

@Composable
internal fun workoutProgress(target: Float): State<Float> {
    if (!LocalMotionEnabled.current) return rememberUpdatedState(target)
    return animateFloatAsState(target, tween(FitMotion.State, easing = TabEase), label = "训练状态")
}

@Composable
internal fun Modifier.setCheckIn(fresh: Boolean, record: Boolean = false): Modifier {
    if (!fresh || !LocalMotionEnabled.current) return this
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(if (record) FitMotion.Enter else FitMotion.State, easing = FitEase))
    }
    return graphicsLayer {
        scaleX = .76f + .24f * progress.value
        scaleY = scaleX
        alpha = .55f + .45f * progress.value
    }
}

// 首屏保持原位。换动作仅显示一个可编辑卡片，避免退出中的旧输入框截获焦点。
@Composable
internal fun Modifier.moveArrival(index: Int): Modifier {
    var previous by remember { mutableIntStateOf(index) }
    val motion = LocalMotionEnabled.current
    val direction = remember(index, motion) { index.compareTo(previous) }
    SideEffect { previous = index }
    if (direction == 0 || !motion) return this
    val offset = remember(index) { Animatable(direction.toFloat()) }
    LaunchedEffect(index) { offset.animateTo(0f, tween(FitMotion.State, easing = FitEase)) }
    return graphicsLayer { translationX = 10.dp.toPx() * offset.value }
}

@Composable
internal fun FollowSessionMove(chips: LazyListState, index: Int) {
    val motion = LocalMotionEnabled.current
    LaunchedEffect(chips, index, motion) {
        val view = chips.layoutInfo
        val item = view.visibleItemsInfo.firstOrNull { it.index == index }
        if (item == null) {
            if (motion) chips.animateScrollToItem(index) else chips.scrollToItem(index)
            return@LaunchedEffect
        }
        val distance = when {
            item.offset < view.viewportStartOffset -> item.offset - view.viewportStartOffset
            item.offset + item.size > view.viewportEndOffset -> item.offset + item.size - view.viewportEndOffset
            else -> return@LaunchedEffect
        }
        if (motion) chips.animateScrollBy(distance.toFloat(), tween(FitMotion.State, easing = TabEase))
        else chips.scrollToItem(index)
    }
}
