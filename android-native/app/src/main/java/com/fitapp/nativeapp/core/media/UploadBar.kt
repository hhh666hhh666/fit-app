package com.fitapp.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt

// 餐次弹层自身也是 Popup，系统可能把它的可见区域扩到屏幕外。
// 以承载页面实际宽度为准，收展每一帧按当前内容宽度居中，不扩大触摸窗口。
private class PanelPosition(
    val host: android.view.View, val fallback: IntSize, val bottom: Int,
    val safeTop: Int, val maxTop: Int, val margin: Int
) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
                                   popupContentSize: IntSize): IntOffset {
        val width = host.width.takeIf { it > 0 } ?: fallback.width
        val height = host.height.takeIf { it > 0 } ?: fallback.height
        val top = ((height - bottom) * .12f).roundToInt().coerceAtMost(maxTop).coerceAtLeast(safeTop)
        return IntOffset((width - popupContentSize.width) / 2, top - margin)
    }
}

@Composable
internal fun UploadBar(tasks: List<Upload>, onRetry: (Upload) -> Unit, onDiscard: (Upload) -> Unit) {
    val current = tasks.toList()
    val motion = LocalMotionEnabled.current
    // 成功回执可独立退场，保留的是无待办项的统计。取消、退出账号时不保留操作或文件。
    var receipt by remember { mutableStateOf<UploadStatus?>(null) }
    if (current.isEmpty() && receipt == null) return
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = current.isNotEmpty()
    if (current.isEmpty() && (!motion || visible.isIdle)) {
        SideEffect { receipt = null }
        return
    }

    val panel = remember(current.firstOrNull()?.id) {
        current.firstNotNullOfOrNull { it.panelState } ?: UploadBarState()
    }
    val status = if (current.isEmpty()) receipt ?: return else UploadStatus(current, panel.minimized)
    if (current.isNotEmpty()) {
        SideEffect {
            current.forEach { it.panelState = panel }
            receipt = status.takeIf { it.done }
        }
    }
    var confirm by remember(panel) { mutableStateOf<Upload?>(null) }
    val retry = confirm?.takeIf { it in current && it.failure.isNotEmpty() }
    BackHandler(enabled = status.expanded && retry == null) { panel.minimized = true }
    val density = LocalDensity.current
    val safeTop = WindowInsets.safeDrawing.getTop(density)
    val bottom = WindowInsets.navigationBars.getBottom(density)
    val host = LocalView.current.rootView
    val config = LocalConfiguration.current
    val fallback = with(density) {
        IntSize(config.screenWidthDp.dp.roundToPx(), config.screenHeightDp.dp.roundToPx() + safeTop + bottom)
    }
    val position = remember(host, fallback, density, safeTop, bottom) {
        with(density) {
            PanelPosition(host, fallback, bottom, safeTop + 12.dp.roundToPx(), 114.dp.roundToPx(), 8.dp.roundToPx())
        }
    }
    // 不抢走编辑器焦点。外点先折叠，原页面也能收到该次点击。
    Popup(popupPositionProvider = position, onDismissRequest = {
        if (retry == null && status.expanded) panel.minimized = true
    }, properties = PopupProperties(focusable = false, dismissOnClickOutside = true)) {
        val rise = with(density) { 10.dp.roundToPx() }
        val pivot = TransformOrigin(.5f, 0f)
        AnimatedVisibility(visibleState = visible,
            enter = if (!motion) EnterTransition.None else
                fadeIn(tween(150, easing = TabEase)) + slideInVertically(tween(360, easing = UploadEase)) { -rise } +
                    scaleIn(tween(360, easing = UploadEase), .92f, pivot),
            exit = if (!motion) ExitTransition.None else
                fadeOut(tween(FitMotion.State, easing = FastOutLinearInEasing)) +
                    slideOutVertically(tween(FitMotion.Tab, easing = FastOutLinearInEasing)) { -rise } +
                    scaleOut(tween(FitMotion.Tab, easing = FastOutLinearInEasing), .92f, pivot)
        ) {
            UploadCard(status, panel, current, onRetry = { task ->
                if (task in tasks && task.failure.isNotEmpty()) {
                    if (task.ai || task.uncertain) confirm = task else onRetry(task)
                }
            }, onDiscard = { task ->
                if (task in tasks && task.canDiscard) onDiscard(task)
            })
        }
    }
    if (retry != null) {
        Confirm("重新上传？", "请先核对结果。重复识别可能再次消耗额度，重复上传会新增照片。", { confirm = null }) {
            confirm = null
            if (retry in tasks && retry.failure.isNotEmpty()) onRetry(retry)
        }
    }
}

private val Upload.canDiscard: Boolean get() = !success && (failure.isNotEmpty() || state != "保存中")

@Composable
private fun UploadCard(status: UploadStatus, panel: UploadBarState, tasks: List<Upload>,
                       onRetry: (Upload) -> Unit, onDiscard: (Upload) -> Unit) {
    val config = LocalConfiguration.current
    val screen = config.screenWidthDp.dp
    val full = minOf(screen * .92f, 370.dp)
    val wide = tasks.size > 9
    val compact = minOf(screen * (if (wide) .88f else .84f),
        (if (wide) 264.dp else 236.dp) * config.fontScale.coerceAtLeast(1f))
    val motion = LocalMotionEnabled.current
    val open = status.expanded
    // 同一阻尼进度驱动尺寸和图层，反向时保留速度。每帧只测量正在变化的边界，
    // 不重组明细，不在收起后留下覆盖下方按钮的透明触摸区。
    val fold = animateFloatAsState(if (open) 1f else 0f,
        animationSpec = if (motion) UploadFold else snap(), label = "上传窗收展")
    val hasDetails by remember(fold) { derivedStateOf { fold.value > 0f } }
    val rows = remember(panel, tasks) { tasks.associateWith { UploadRow(it, panel.number(it)) } }
    Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 16.dp)
        .layout { measurable, limits ->
            val width = limits.constrainWidth(lerp(minOf(compact, full), full, fold.value).roundToPx())
            val card = measurable.measure(limits.copy(minWidth = width, maxWidth = width))
            layout(width, card.height) { card.place(0, 0) }
        }
        .shadow(10.dp, UploadRound).background(Surface).border(Dp.Hairline, LineColor, UploadRound)
        .semantics { paneTitle = "图片上传队列" }, horizontalAlignment = Alignment.CenterHorizontally) {
        UploadHeader(status, fold) { panel.minimized = !panel.minimized }
        if (open || hasDetails) {
            // 明细始终按展开宽度排版，收起时只裁剪外壳，避免文字重排。
            val height = minOf(config.screenHeightDp.dp * .38f, 310.dp)
            val resize = if (motion) Modifier.animateContentSize(tween(285, easing = UploadEase)) else Modifier
            Column(Modifier.clipToBounds().layout { measurable, limits ->
                val width = full.roundToPx()
                val body = measurable.measure(limits.copy(minWidth = width, maxWidth = width))
                val shown = limits.constrainHeight((body.height * fold.value).roundToInt())
                layout(limits.maxWidth, shown) {
                    body.placeWithLayer((limits.maxWidth - width) / 2, 0) {
                        alpha = fold.value.coerceIn(0f, 1f)
                    }
                }
            }.heightIn(max = height).then(resize).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
                status.pending.forEach { task ->
                    key(task.id) {
                        UploadItem(rows.getValue(task), status, open, onRetry, onDiscard)
                    }
                }
                if (status.pending.any { it.canDiscard && it.failure.isEmpty() }) {
                    Label("取消仅停止本机任务，服务端可能已处理。", size = 12, color = Muted)
                }
            }
        }
    }
}

@Composable
private fun UploadHeader(status: UploadStatus, fold: State<Float>, toggle: () -> Unit) {
    val open = status.expanded
    val control = if (status.done) Modifier else Modifier
        .fitClick(press = PressStyle.Text, role = Role.Button, onClick = toggle)
        .semantics { contentDescription = if (open) "最小化上传进度" else "展开上传进度" }
    Row(Modifier.fillMaxWidth().layout { measurable, limits ->
        val height = limits.constrainHeight(lerp(52.dp, 66.dp, fold.value).roundToPx())
        val header = measurable.measure(limits.copy(minHeight = height))
        layout(header.width, header.height) { header.place(0, 0) }
    }.then(control).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.layout { measurable, _ ->
            val edge = lerp(26.dp, 34.dp, fold.value).roundToPx()
            val badge = measurable.measure(Constraints.fixed(edge, edge))
            layout(edge, edge) { badge.place(0, 0) }
        }, propagateMinConstraints = true) { UploadBadge(status.kind, 34.dp, done = status.done) }
        val font = 13
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Label(status.title, Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite },
                        font, if (status.failures > 0) Danger else Ink)
                    status.count?.let { Num(it, size = 12, color = Muted) }
                }
                if (status.track == UploadTrack.Amount) {
                    Num(uploadPercentText(status.percent), size = font, color = if (status.done) UploadSuccessInk else Deep)
                }
            }
            UploadMeter(status.track, status.percent, 5.dp, status.done)
        }
        if (!status.done) {
            FitIcon(Glyph.ChevronRight, Muted, Modifier.size(16.dp).graphicsLayer {
                rotationZ = 90f - 180f * fold.value
            }, selected = true)
        }
    }
}

@Composable
private fun UploadItem(row: UploadRow, status: UploadStatus, enabled: Boolean,
                       onRetry: (Upload) -> Unit, onDiscard: (Upload) -> Unit) {
    val task = row.task
    val failed = task.failure.isNotEmpty()
    val single = status.count == null
    val singleAi = status.singleAi != null
    val amount = !failed && !single && !singleAi && task.state in listOf("上传中", "保存中")
    val track = when {
        !singleAi && task.scanning -> UploadTrack.Scan
        amount -> UploadTrack.Amount
        else -> UploadTrack.None
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(LineColor))
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if ((!single && !singleAi) || task.kind == UploadKind.Meal) {
            UploadBadge(task.kind, 34.dp, row = row)
        }
        Column(Modifier.weight(1f).padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Label(row.title(single), Modifier.weight(1f, fill = false), 13)
                    row.date?.let { Num(it, size = 12, color = Muted) }
                }
                if (amount && task.state == "上传中") {
                    Num(uploadPercentText(task.percent * 100), size = 13, color = DietLinkInk)
                } else if (!singleAi && !failed && (!single || task.state == "等待" || task.state == "准备中")) {
                    Label(task.stage, size = 12, color = Muted)
                }
            }
            UploadMeter(track, task.percent * 100, 3.dp)
            if (failed) Label(task.failure, size = 13, color = Danger)
        }
        if (failed) {
            Label("重试", Modifier.fitClick(press = PressStyle.Text, enabled = enabled, role = Role.Button) {
                onRetry(task)
            }.sizeIn(minWidth = 48.dp, minHeight = 48.dp).wrapContentSize(), 13, Deep, true)
        }
        if (task.canDiscard) {
            Label(if (failed) "移除" else "取消", Modifier.fitClick(press = PressStyle.Text, enabled = enabled, role = Role.Button,
                onClickLabel = if (failed) "移除${task.label}" else "取消${task.label}") { onDiscard(task) }
                .semantics { contentDescription = "移除任务" }
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp).wrapContentSize(), 13, Muted)
        }
    }
}
