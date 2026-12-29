package com.fitapp.nativeapp

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

private val Destination.isHomeDetail: Boolean get() = route == "diary" || route == "body"

// 所有在屏页面共享一个位移。换向时复用已露出的页面，连续切换只保留视口内的两页和新目标。
private class PageSlide(
    val target: Destination,
    slots: Map<Destination, Int> = mapOf(target to 0),
    start: Float = 0f,
    private val duration: Int = 0,
    private val easing: Easing = FitEase
) {
    private val position = Animatable(start)
    private val end = slots.getValue(target).toFloat()
    var pages by mutableStateOf(slots)
        private set
    val settled get() = pages.size == 1

    fun next(page: Destination, motion: Boolean): PageSlide {
        // Album releases its viewer immediately when ownership of the route changes.
        // Sliding an already empty layer would expose a blank strip and stale controls.
        if (!motion || page == target || target.route == "album" || target.route == "photo" || page.route == "photo")
            return PageSlide(page)
        val from = mainTabs.indexOf(target.route)
        val to = mainTabs.indexOf(page.route)
        val tabs = from >= 0 && to >= 0
        val forward = if (tabs) to > from else page.instance > target.instance
        val at = if (settled) 0f else position.value
        val visible = pages.filterValues { abs(it - at) < 1f }
        val slot = visible[page] ?: if (forward) ceil(at).toInt() + 1 else floor(at).toInt() - 1
        if (at == slot.toFloat()) return PageSlide(page)
        val slots = visible + (page to slot)
        return when {
            tabs -> PageSlide(page, slots, at, FitMotion.Tab, TabEase)
            forward -> PageSlide(page, slots, at, FitMotion.Enter)
            // 首页有多排卡片。回场时降低起步速度，避免前两帧就横跨大半个屏幕。
            page.route == "home" && target.isHomeDetail ->
                PageSlide(page, slots, at, FitMotion.HomeReturn, FitMotion.HomeReturnEase)
            else -> PageSlide(page, slots, at, FitMotion.Exit)
        }
    }

    suspend fun run() {
        if (settled) return
        position.animateTo(end, tween(duration, easing = easing))
        pages = mapOf(target to 0)
    }

    // 整条轨道只舍入一次，防止跨过半像素时相邻两页出现细缝。
    fun offsetPx(slot: Int, width: Float) = slot * width - (position.value * width).roundToInt()
}

// 隐藏退场页的语义，拦住传给其子控件的手势。弹层覆盖页面时使用相同规则。
private fun Modifier.interactive(enabled: Boolean) =
    if (enabled) this else clearAndSetSemantics {}.pointerInput(Unit) {
        awaitEachGesture {
            do {
                val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                changes.forEach { it.consume() }
            } while (changes.any { it.pressed })
        }
    }

// Clip hit tests along the same pixel boundary as the sliding page. A dimmed
// bar must not intercept the incoming detail page's save or cancel action.
private data class BarWindow(val left: Float, val right: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rectangle(Rect(left, 0f, right, size.height))
}

internal val LocalHomeActive = compositionLocalOf { true }

// 未放置的首页不绘制、不参与点击，也不会遮住当前页面。
private fun Modifier.homePlacement(visible: Boolean) = layout { measurable, constraints ->
    val child = measurable.measure(constraints)
    layout(child.width, child.height) { if (visible) child.place(0, 0) }
}

@Composable
internal fun NavigationPages(
    page: Destination,
    covered: Boolean,
    retainHome: Boolean = false,
    parent: Destination? = null,
    bar: @Composable BoxScope.(String, Boolean) -> Unit,
    content: @Composable (Destination) -> Unit
) {
    val enabled = LocalMotionEnabled.current
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    var previous by remember { mutableStateOf(PageSlide(page)) }
    val slide = remember(page, enabled) { previous.next(page, enabled) }
    SideEffect { previous = slide }
    LaunchedEffect(slide) { slide.run() }
    val pages = slide.pages
    // 沿用底栏切页的保留机制，直接返回时首页首帧就有完整卡片。
    // 身体档案还有其他入口，只认实际栈中的直接父页，不根据上一帧猜测。
    val homeDetail = parent?.route == "home" && page.isHomeDetail
    val home = if (retainHome && (page.route in mainTabs || homeDetail)) {
        var visited by remember { mutableStateOf<Destination?>(null) }
        if (page.route == "home") SideEffect { visited = page }
        visited?.takeIf { page.route != "home" && it !in pages && (!homeDetail || it == parent) }
    } else null
    val mounted = if (home != null) pages + (home to 0) else pages
    val owner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
    // 退场页可能有编辑表单的 BackHandler。退场期间不能截获新页面的返回键。
    val inactive = remember(owner) {
        object : OnBackPressedDispatcherOwner {
            override val lifecycle = owner.lifecycle
            override val onBackPressedDispatcher = OnBackPressedDispatcher()
        }
    }
    Box(Modifier.fillMaxSize()) {
        mounted.forEach { (item, slot) ->
            key(item) {
                val active = item == page && !covered
                val cached = retainHome && item.route == "home"
                val layer = if (slide.settled || item == home) Modifier else Modifier.graphicsLayer {
                    translationX = direction * slide.offsetPx(slot, size.width)
                    clip = true
                }
                val placement = if (cached) Modifier.homePlacement(item != home) else Modifier
                Box(Modifier.fillMaxSize().then(placement).then(layer).interactive(active)) {
                    CompositionLocalProvider(
                        LocalOnBackPressedDispatcherOwner provides if (active) owner else inactive,
                        LocalHomeActive provides (!cached || page == item)
                    ) {
                        content(item)
                    }
                }
            }
        }
        val tabs = pages.filterKeys { it.route in mainTabs }
        val tab = if (page in tabs) page else tabs.keys.lastOrNull()
        if (tab != null) {
            val active = tab == page && !covered
            val layer = if (tabs.size == pages.size) Modifier else Modifier.graphicsLayer {
                // 进出二级页时按主页面的可见宽度淡出底栏，快速返回也沿同一进度恢复。
                var left = size.width
                var right = 0f
                tabs.values.forEach {
                    val start = direction * slide.offsetPx(it, size.width)
                    if (start < size.width && start > -size.width) {
                        left = minOf(left, start.coerceAtLeast(0f))
                        right = maxOf(right, (start + size.width).coerceAtMost(size.width))
                    }
                }
                clip = true
                shape = BarWindow(minOf(left, right), right)
                alpha = ((right - left) / size.width.coerceAtLeast(1f)).coerceIn(0f, 1f)
                translationY = (1f - alpha) * 16.dp.toPx()
            }
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(120.dp)
                .then(layer).interactive(active)) {
                bar(tab.route, active)
            }
        }
    }
}
