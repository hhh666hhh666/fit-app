package com.fitapp.nativeapp

import android.app.TimePickerDialog
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.background
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.LocalTime
import kotlin.math.roundToInt

// 旧端 WebView 只扣底栏，不扣透明状态栏。正文 72vh，顶距、手柄、标题和间隔共
// 20 + 8 + 20 + 64 + 24 + 24 = 160rpx，整张面板最多 88vh。下方背景延伸至导航栏。
internal fun mealPanelHeight(width: Int, height: Int, bottom: Int): Int {
    val viewport = (height - bottom).coerceAtLeast(0)
    val visible = minOf(viewport * .88f, viewport * .72f + width * (160f / 750f))
    return visible.roundToInt() + (height - viewport)
}

/** 先确定面板高度。加载照片、组合和候选时，标题与关闭按钮都不跟着内容跳动。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MealPanel(
    date: String, meal: String, time: String, clearable: Boolean,
    dismiss: () -> Unit, changeTime: (String) -> Unit, content: @Composable () -> Unit
) {
    val safe = WindowInsets.safeDrawing
    val bottom = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
    val ime = WindowInsets.ime
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val exit = rememberPanelExit(state, dismiss)
    TrackBusinessDialog()
    ModalBottomSheet(
        onDismissRequest = exit.dismissed,
        modifier = Modifier.limitSheetHeight(safe).layout { measurable, bounds ->
            // 约束来自弹窗本身，不依赖各 Android 版本 screenHeightDp 是否已扣除系统栏。
            // 仅为计算 vh 还原外层已让出的顶边；键盘打开时用足安全空间，不再扣输入法。
            val height = if (ime.getBottom(this) > 0 || !bounds.hasBoundedHeight) bounds.maxHeight else {
                val width = minOf(bounds.maxWidth, BottomSheetDefaults.SheetMaxWidth.roundToPx())
                mealPanelHeight(width, bounds.maxHeight + safe.getTop(this), bottom.getBottom(this))
                    .coerceIn(bounds.minHeight, bounds.maxHeight)
            }
            val sheet = measurable.measure(bounds.copy(maxHeight = height))
            layout(sheet.width, sheet.height) { sheet.placeRelative(0, 0) }
        },
        sheetState = state,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = CanvasBottom,
        // 保留全屏遮罩和延伸至底边的面板背景。顶部由面板限高，底栏由内容避让。
        windowInsets = safe.only(WindowInsetsSides.Horizontal).union(ime),
        scrimColor = Ink.copy(alpha = .32f),
        dragHandle = {
            Box(Modifier.testTag("meal-handle").padding(top = 10.dp, bottom = 4.dp)
                .size(38.dp, 4.dp).background(Tint, CircleShape))
        }
    ) {
        // 旧端滚动区末尾 40rpx 加面板外侧 24rpx，系统导航栏由内容容器另行避让。
        val panelWidth = minOf(LocalConfiguration.current.screenWidthDp.dp, BottomSheetDefaults.SheetMaxWidth)
        Column(Modifier.fillMaxSize().sheetBottomPadding(WindowInsets.navigationBars).imePadding().testTag("meal-content")
            .padding(horizontal = PageGutter)) {
            MealHeading(date, meal, time, clearable, exit.close, changeTime)
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(top = 6.dp, bottom = panelWidth * (64f / 750f)), Arrangement.spacedBy(12.dp)) {
                content()
            }
        }
    }
}

@Composable
internal fun MealHeading(
    date: String, meal: String, time: String, clearable: Boolean,
    dismiss: () -> Unit, changeTime: (String) -> Unit
) {
    val context = LocalContext.current
    val index = mealNames.keys.indexOf(meal)
    val config = LocalConfiguration.current
    val small = compactForm() || (clearable && config.screenWidthDp < 372 * config.fontScale)
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!small) FitIcon(Glyph.entries[index + 6], MealInks[index], Modifier.size(34.dp)
            .background(MealTints[index], RoundedCornerShape(11.dp)).padding(7.dp))
        if (small) {
            Column(Modifier.weight(1f)) {
                Label(mealNames.getValue(meal), size = 18, bold = true)
                Num(date, size = 12, color = Muted)
            }
        } else {
            Text(mealNames.getValue(meal), style = FitType.sheetTitle, color = Ink)
            Text(date, style = FitType.smallNumber, color = Muted)
        }
        Row(Modifier.padding(start = if (small) 0.dp else 6.dp).fitClick(PressStyle.Scale, role = Role.Button) {
            val start = runCatching { LocalTime.parse(time) }.getOrElse { LocalTime.now() }
            TimePickerDialog(context, { _, h, m -> changeTime(mealClock(LocalTime.of(h, m))) },
                start.hour, start.minute, true).show()
        }.clip(CircleShape).background(Tint).padding(horizontal = 9.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!small) Icon(Icons.Rounded.Schedule, null, Modifier.size(14.dp), tint = Ink)
            Text(time.ifBlank { "选择时刻" }, style = FitType.smallNumber, color = Ink)
        }
        if (clearable && time.isNotEmpty()) {
            Box(Modifier.size(30.dp, 40.dp).fitClick(PressStyle.Scale, role = Role.Button) { changeTime("") },
                contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Close, "清除这一餐的时刻", Modifier.size(21.dp)
                    .background(Tint, CircleShape).padding(4.5.dp), tint = Muted)
            }
        }
        if (!small) Spacer(Modifier.weight(1f))
        Icon(Icons.Rounded.Close, "关闭", Modifier.size(34.dp).fitClick(PressStyle.Scale, role = Role.Button,
            onClick = dismiss).clip(CircleShape).background(Tint).padding(7.dp), tint = Ink)
    }
}

@Composable
internal fun MealPhotoGrid(
    photos: List<Obj>,
    onOpen: (Long) -> Unit,
    onAdd: () -> Unit,
    thumbnail: @Composable (Long) -> Unit
) {
    if (photos.isEmpty()) {
        MealPhotoButton(onAdd)
        return
    }
    val gap = 6.dp
    val radius = 17.dp
    // 加号占最后一格。末行保留空列，让每一张照片和加号始终等宽。
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
        for (start in 0..photos.size step 4) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                repeat(4) { column ->
                    val index = start + column
                    val square = Modifier.weight(1f).aspectRatio(1f)
                    when {
                        index < photos.size -> {
                            val photo = photos[index]
                            val id = photo.getLong("id")
                            key(id) {
                                Box(square.fitClick(PressStyle.Card, role = Role.Button) { onOpen(id) }
                                    .semantics { contentDescription = "查看餐照 ${index + 1}" }
                                    .clip(RoundedCornerShape(radius)).background(Tint),
                                    contentAlignment = Alignment.BottomStart) {
                                    thumbnail(id)
                                    if (photo.optBoolean("motion")) {
                                        Label("实况", Modifier.padding(6.dp).background(Surface, CircleShape)
                                            .padding(horizontal = 5.dp, vertical = 1.dp), size = 10)
                                    }
                                }
                            }
                        }
                        index == photos.size -> Box(
                            square.fitClick(PressStyle.Card, role = Role.Button, onClick = onAdd)
                                .semantics { contentDescription = "再加几张照片" }.mealPhotoOutline(radius),
                            contentAlignment = Alignment.Center
                        ) { MealPlus(Modifier.size(12.dp), Muted, 1.5.dp) }
                        else -> Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

private fun Modifier.mealPhotoOutline(rounding: Dp) =
    clip(RoundedCornerShape(rounding)).drawWithCache {
        val radius = CornerRadius(rounding.toPx())
        val stroke = Stroke(width = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(
            floatArrayOf(2.dp.toPx(), 1.5.dp.toPx())))
        onDrawBehind { drawRoundRect(CountDash, cornerRadius = radius, style = stroke) }
    }

@Composable
internal fun MealPhotoButton(pick: () -> Unit) {
    Box(Modifier.fillMaxWidth().fitClick(PressStyle.Card, role = Role.Button, onClick = pick)
        .mealPhotoOutline(24.dp).heightIn(min = 60.dp),
        contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MealPlus(Modifier.size(12.dp), Muted, 1.5.dp)
            Text("拍照记录这一餐", style = FitType.body, color = Muted)
        }
    }
}

// 图标的可见线长与外层点击区域分开，避免字体和字号改变加号的粗细。
@Composable
internal fun MealPlus(modifier: Modifier, color: Color, stroke: Dp) {
    Canvas(modifier) {
        val width = stroke.toPx()
        val half = (size.minDimension - width) / 2f
        val dx = Offset(half, 0f)
        val dy = Offset(0f, half)
        drawLine(color, center - dx, center + dx, width, StrokeCap.Round)
        drawLine(color, center - dy, center + dy, width, StrokeCap.Round)
    }
}

// 面板中的小按钮只需一层浅影，避免相邻胶囊之间叠出卡片级的深灰阴影。
internal fun Modifier.mealCapsule(tint: Color = Surface) =
    shadow(2.dp, CircleShape, clip = false, ambientColor = FrostShadow, spotColor = FrostShadow)
        .clip(CircleShape).background(tint)

// 提示、输入和放大镜共用同一条中线。
@Composable
internal fun MealSearch(query: String, counting: Boolean = false, change: (String) -> Unit) {
    val placeholder = Muted.copy(alpha = .78f)
    val style = FitType.body.copy(color = Ink)
    BasicTextField(query, change, Modifier.fillMaxWidth().librarySearchFocus()
        .mealCapsule().padding(horizontal = 15.dp).heightIn(min = 46.dp),
        singleLine = true, textStyle = style, cursorBrush = SolidColor(Accent),
        decorationBox = { input ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Canvas(Modifier.size(16.dp).testTag("meal-search-icon")) {
                    val u = size.minDimension / 24f
                    val stroke = 1.75f * u
                    drawCircle(placeholder, 6.5f * u, Offset(11f * u, 11f * u),
                        style = Stroke(stroke))
                    drawLine(placeholder, Offset(15.8f * u, 15.8f * u),
                        Offset(20f * u, 20f * u), stroke, StrokeCap.Round)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text(if (counting) "搜索食物" else "搜索食物库",
                        style = style.copy(color = placeholder), maxLines = 1)
                    input()
                }
                if (query.isNotEmpty()) {
                    Box(Modifier.size(36.dp).fitClick(PressStyle.Scale, role = Role.Button) { change("") }
                        .clip(CircleShape)
                        .semantics { contentDescription = "清空" },
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Close, null, Modifier.size(22.dp)
                            .background(Tint, CircleShape).padding(4.dp), tint = Muted)
                    }
                }
            }
        })
}
