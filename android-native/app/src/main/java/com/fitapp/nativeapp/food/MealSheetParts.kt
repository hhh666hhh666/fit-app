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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.LocalTime

/** 先确定面板高度。加载照片、组合和候选时，标题与关闭按钮都不跟着内容跳动。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MealPanel(
    date: String, meal: String, time: String, clearable: Boolean,
    dismiss: () -> Unit, changeTime: (String) -> Unit, content: @Composable () -> Unit
) {
    val height = LocalConfiguration.current.screenHeightDp.dp * .835f
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = CanvasBottom,
        // Material 3 1.2 将默认顶部 inset 加在遮罩之外。只避让两侧，底部和键盘由内容处理。
        windowInsets = WindowInsets.systemBars.only(WindowInsetsSides.Horizontal),
        scrimColor = Ink.copy(alpha = .32f),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 4.dp).size(38.dp, 4.dp).background(Tint, CircleShape))
        }
    ) {
        SheetUploads()
        Column(Modifier.fillMaxWidth().height(height).navigationBarsPadding().imePadding()
            .padding(horizontal = PageGutter)) {
            MealHeading(date, meal, time, clearable, dismiss, changeTime)
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(top = 6.dp, bottom = 24.dp), Arrangement.spacedBy(12.dp)) {
                content()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MealHeading(
    date: String, meal: String, time: String, clearable: Boolean,
    dismiss: () -> Unit, changeTime: (String) -> Unit
) {
    val context = LocalContext.current
    val index = mealNames.keys.indexOf(meal)
    val small = compactForm()
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!small) FitIcon(Glyph.entries[index + 6], MealInks[index], Modifier.size(34.dp)
            .background(MealTints[index], RoundedCornerShape(11.dp)).padding(7.dp))
        if (small) {
            Column(Modifier.weight(1f)) {
                Label(mealNames.getValue(meal), size = 18, bold = true)
                Num(date, size = 12, color = Muted)
            }
        } else if (!clearable) {
            Text(mealNames.getValue(meal), style = FitType.sheetTitle, color = Ink)
            Text(date, style = FitType.smallNumber, color = Muted)
        } else FlowRow(Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(mealNames.getValue(meal), Modifier.align(Alignment.CenterVertically),
                style = FitType.sheetTitle, color = Ink)
            Text(date, Modifier.align(Alignment.CenterVertically), style = FitType.smallNumber, color = Muted)
        }
        Row(Modifier.clip(CircleShape).clickable(role = Role.Button) {
            val start = runCatching { LocalTime.parse(time) }.getOrElse { LocalTime.now() }
            TimePickerDialog(context, { _, h, m -> changeTime(mealClock(LocalTime.of(h, m))) },
                start.hour, start.minute, true).show()
        }.background(Tint).padding(horizontal = 9.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!small) Icon(Icons.Rounded.Schedule, null, Modifier.size(14.dp), tint = Ink)
            Text(time.ifBlank { "选择时刻" }, style = FitType.smallNumber, color = Ink)
        }
        if (clearable && time.isNotEmpty()) Chip("清除") { changeTime("") }
        if (!small && !clearable) Spacer(Modifier.weight(1f))
        Icon(Icons.Rounded.Close, "关闭", Modifier.size(34.dp).clip(CircleShape).background(Tint)
            .clickable(role = Role.Button, onClick = dismiss).padding(7.dp), tint = Ink)
    }
}

@Composable
internal fun MealPhotoButton(pick: () -> Unit) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).drawWithCache {
        val radius = CornerRadius(24.dp.toPx())
        val stroke = Stroke(width = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(
            floatArrayOf(2.dp.toPx(), 1.5.dp.toPx())))
        onDrawBehind { drawRoundRect(Muted.copy(alpha = .35f), cornerRadius = radius, style = stroke) }
    }.clickable(role = Role.Button, onClick = pick).heightIn(min = 60.dp),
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

// 提示和实际输入共用文字样式及中线；图标单独绘制，避免字体基线偏移。
@Composable
internal fun MealSearch(query: String, change: (String) -> Unit) {
    val placeholder = Muted.copy(alpha = .78f)
    val style = FitType.body.copy(color = Ink)
    BasicTextField(query, change, Modifier.fillMaxWidth().librarySearchFocus()
        .glassFrame(CircleShape, Surface).padding(horizontal = 15.dp).heightIn(min = 46.dp),
        singleLine = true, textStyle = style, cursorBrush = SolidColor(Accent),
        decorationBox = { input ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                // 镜片偏左上，略降图形的视觉中心以对齐中文和输入字形。
                Canvas(Modifier.offset(y = .75.dp).size(16.dp)) {
                    val u = size.minDimension / 24f
                    val stroke = 1.75f * u
                    drawCircle(placeholder, 6.5f * u, Offset(11f * u, 11f * u),
                        style = Stroke(stroke))
                    drawLine(placeholder, Offset(15.8f * u, 15.8f * u),
                        Offset(20f * u, 20f * u), stroke, StrokeCap.Round)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text("搜索食物库", style = style.copy(color = placeholder), maxLines = 1)
                    input()
                }
                if (query.isNotEmpty()) {
                    Box(Modifier.size(36.dp).clip(CircleShape)
                        .clickable(role = Role.Button) { change("") }
                        .semantics { contentDescription = "清空" },
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Close, null, Modifier.size(22.dp)
                            .background(Tint, CircleShape).padding(4.dp), tint = Muted)
                    }
                }
            }
        })
}
