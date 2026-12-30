package com.fitapp.nativeapp

import android.os.SystemClock
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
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

// 同一次落盘只启动一条时间线。防连点和循环组换动作仍由 SetFeedback 决定。
private const val SetTravelMillis = 280

private fun Float.travel(): Float {
    val rest = 1f - this
    return 1f - rest * rest * rest * (1f + 2f * this)
}

private fun Float.between(start: Float, end: Float): Float {
    val t = ((this - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

// 一行在编辑态和摘要态间共用数值。用摘要文字的实际排版定位，不猜字宽、字号或行数。
internal class SetValueMotion(
    private val time: State<Float>, private val entering: Boolean, private val stacked: Boolean
) {
    private var shape by mutableStateOf<TextLayoutResult?>(null)
    private var origin by mutableStateOf(Offset.Zero)
    private val expanded: Float get() = if (entering) time.value.travel() else 1f - time.value.collapse()
    private val labelOnly: Boolean get() = expanded < .075f
    val borderAlpha: Float get() = expanded.between(if (stacked) .72f else .2f, .95f)

    fun measure(result: TextLayoutResult) { shape = result }
    fun Modifier.label() = onPlaced { origin = it.positionInRoot() }
        .graphicsLayer { alpha = if (labelOnly) 1f else 0f }
    fun Modifier.extra() = graphicsLayer {
        alpha = if (entering) 1f - time.value.between(0f, .34f) else time.value.between(.35f, .74f)
    }

    // 对齐常规屏的数字中心，或窄屏双行输入的起笔处。自重、空值和“次”没有一一对应的字形。
    private fun anchor(token: String): Rect? {
        val line = shape ?: return null
        val text = line.layoutInput.text.text
        val range = when (token) {
            "层数", "重量" -> if (text.firstOrNull()?.isDigit() == true) 0 until text.indexOf(' ') else return null
            "次数" -> if (text.lastOrNull()?.isDigit() == true) text.lastIndexOf(' ') + 1 until text.length else return null
            else -> text.indexOf(token).let { if (it < 0) return null else it until it + token.length }
        }
        if (range.isEmpty()) return null
        val start = line.getBoundingBox(range.first)
        val end = line.getBoundingBox(range.last)
        return Rect(start.topLeft, end.bottomRight)
    }

    @Composable
    fun Modifier.token(name: String, leftAligned: Boolean): Modifier {
        var source by remember { mutableStateOf(Offset.Zero) }
        return onPlaced { source = it.positionInRoot() }.graphicsLayer {
            val amount = expanded
            val to = anchor(name)
            alpha = when {
                labelOnly -> 0f
                to == null -> if (stacked) amount.between(.55f, .92f) else amount.between(.075f, .55f)
                else -> 1f
            }
            if (to != null) {
                val numeric = name == "重量" || name == "次数" || name == "层数"
                val startSize = if (!numeric) 12f else if (leftAligned) 16f else 20f
                val endSize = if (entering) 17f else 15f
                val factor = 1f + (endSize / startSize - 1f) * (1f - amount)
                transformOrigin = TransformOrigin(if (leftAligned) 0f else .5f, .5f)
                scaleX = factor
                scaleY = factor
                val targetX = if (leftAligned) to.left - 4.dp.toPx() * factor else to.center.x - size.width / 2
                // 双行先上下分开，再移向输入位置，收起时反过来，避免 kg 和次数相撞。
                val x = if (stacked) amount.between(.36f, 1f) else amount
                val y = if (stacked) amount.between(0f, .70f) else amount
                translationX = (origin.x + targetX - source.x) * (1f - x)
                translationY = (origin.y + to.center.y - source.y - size.height / 2) * (1f - y)
            }
        }
    }
}

@Composable
internal fun Modifier.setToken(motion: SetValueMotion?, name: String, leftAligned: Boolean = false) =
    if (motion == null) this else with(motion) { token(name, leftAligned) }

private fun Float.collapse(): Float {
    val rest = 1f - (this / .85f).coerceAtMost(1f)
    return 1f - rest * rest * rest
}


/**
 * 一块高亮、一个按钮。按实际行高定位，包括双行输入、长时长和撤销提示。
 * 过渡时只给交接的两行保留旧排版。旧排版没有编辑器、焦点或点击事件。
 */
@Composable
internal fun WorkoutSetList(
    count: Int,
    selected: Int,
    completed: Int?,
    paused: Boolean,
    stairs: Boolean,
    undo: @Composable (Int) -> Unit,
    button: @Composable (Boolean) -> Unit,
    row: @Composable (index: Int, input: Boolean, previous: Boolean, mark: State<Float>?, values: SetValueMotion?) -> Unit
) {
    val animate = LocalMotionEnabled.current && !paused
    val source = completed?.takeIf { animate && it in 0 until count && it != selected }
    val clock = remember(source) { Animatable(if (source != null) 0f else 1f) }
    LaunchedEffect(clock) {
        if (source != null) clock.animateTo(1f, tween(SetTravelMillis, easing = LinearEasing))
    }
    val moving by remember(clock) { derivedStateOf { clock.value < 1f } }
    val from = source?.takeIf { moving }
    val target = selected.takeIf { it in 0 until count }
    val last = target == null
    val mark = remember(clock, last) {
        derivedStateOf { clock.value.between(if (last) .58f else .26f, if (last) 1f else .91f) }
    }
    val stacked = !stairs && compactForm()
    val leaving = remember(clock, stacked) { SetValueMotion(clock.asState(), false, stacked) }
    val arriving = remember(clock, stacked) { SetValueMotion(clock.asState(), true, stacked) }
    val highlight = workoutProgress(if (paused) 0f else 1f)
    val right = if (stairs) 12.dp else 10.dp
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            Spacer(Modifier.graphicsLayer { alpha = highlight.value }
                .background(Wash.copy(alpha = .78f), if (stairs) RoundedCornerShape(18.dp) else FormRound))
            repeat(count) { i ->
                Box { undo(i) }
                val values = when {
                    !moving -> null
                    i == from -> leaving
                    i == target -> arriving
                    else -> null
                }
                Box { row(i, i == target, false, mark.takeIf { from == i }, values) }
            }
            if (from != null) {
                Box(Modifier.clearAndSetSemantics {}) { row(from, true, true, null, leaving) }
                if (target != null) Box(Modifier.clearAndSetSemantics {}) { row(target, false, true, null, arriving) }
            }
            Box { if (!last || from != null) button(last) }
        }
    ) { items, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val width = constraints.maxWidth
        val gap = 8.dp.roundToPx()
        val check = items.last().measure(loose)
        val rows = List(count) { items[2 * it + 2].measure(loose) }
        val hints = List(count) { items[2 * it + 1].measure(loose) }
        val oldInput = from?.let { items[2 * count + 1].measure(loose) }
        val oldLabel = if (from != null && !last) items[2 * count + 2].measure(loose) else null
        val t = clock.value
        val travel = t.travel()
        val shrink = t.collapse()
        fun mix(a: Int, b: Int, p: Float) = (a + (b - a) * p).roundToInt()
        val heights = IntArray(count) { i ->
            when {
                i == from && oldInput != null -> mix(oldInput.height, rows[i].height, if (last) shrink else travel)
                i == target && oldLabel != null -> mix(oldLabel.height, rows[i].height, travel)
                else -> rows[i].height
            }
        }
        val tops = IntArray(count)
        var height = 0
        var destination = 0
        var settled = 0
        for (i in rows.indices) {
            val margin = (if (i > 0) gap else 0) + (if (hints[i].height > 0) hints[i].height + gap else 0)
            tops[i] = height + margin
            if (i == target) destination = settled + margin
            height = tops[i] + heights[i]
            settled += margin + rows[i].height
        }
        val start = from?.let { tops[it] } ?: destination
        val y = if (last) start else mix(start, destination, travel)
        val endHeight = target?.let { rows[it].height } ?: from?.let { rows[it].height } ?: 0
        val bandHeight = mix(oldInput?.height ?: endHeight, endHeight, if (last) shrink else travel)
        val band = items.first().measure(Constraints.fixed(width, bandHeight))
        val rightPx = right.roundToPx()
        layout(width, height) {
            if (bandHeight > 0) band.placeRelativeWithLayer(0, y) { alpha = if (last) 1f - shrink else 1f }
            rows.forEachIndexed { i, item ->
                val top = tops[i]
                val hint = hints[i]
                hint.placeRelative(0, if (hint.height > 0) top - gap - hint.height else top)
                val center = top + heights[i] / 2
                val old = when (i) {
                    from -> oldInput
                    target -> oldLabel
                    else -> null
                }
                old?.placeRelative(0, center - old.height / 2)
                item.placeRelative(0, if (old == null) top else center - item.height / 2)
            }
            val shift = if (last) (11.dp.toPx() * shrink).roundToInt() else 0
            check.placeRelativeWithLayer(width - rightPx - check.width + shift, y + (bandHeight - check.height) / 2) {
                val scale = if (last) 1f - (22f / 54f) * shrink
                    else 1f - .068f * sin(PI * (t / .72f).coerceAtMost(1f)).toFloat() +
                        .016f * sin(PI * ((t - .62f) / .38f).coerceIn(0f, 1f)).toFloat()
                scaleX = scale
                scaleY = scale
                alpha = if (last) 1f - t.between(.56f, 1f) else 1f
            }
        }
    }
}

@Composable
internal fun CompletedSetMark(progress: State<Float>?, color: Color) {
    Canvas(Modifier.size(32.dp).semantics { contentDescription = "已完成" }.graphicsLayer {
        val t = progress?.value ?: 1f
        val scale = .68f + .32f * t + .128f * sin(PI * t).toFloat()
        scaleX = scale
        scaleY = scale
        alpha = (t * 2f).coerceAtMost(1f)
    }) {
        drawCircle(Wash)
        val t = progress?.value ?: 1f
        val a = Offset(size.width * .27f, size.height * .51f)
        val b = Offset(size.width * .43f, size.height * .67f)
        val c = Offset(size.width * .74f, size.height * .34f)
        fun segment(start: Offset, end: Offset, part: Float) {
            if (part > 0f) drawLine(color, start, start + (end - start) * part.coerceAtMost(1f),
                strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
        }
        segment(a, b, t * 3f)
        segment(b, c, (t - 1f / 3f) * 1.5f)
    }
}

@Composable
internal fun Modifier.recordArrival(fresh: Boolean): Modifier {
    if (!fresh || !LocalMotionEnabled.current) return this
    val scale = remember { Animatable(.66f) }
    LaunchedEffect(Unit) {
        delay(70)
        scale.animateTo(1.06f, tween(135, easing = TabEase))
        scale.animateTo(1f, tween(FitMotion.Release, easing = TabEase))
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scaleX
        alpha = ((scaleX - .66f) * 3.8f).coerceIn(0f, 1f)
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
