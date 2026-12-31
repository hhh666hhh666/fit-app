package com.fitapp.nativeapp

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// 与 FitIcon 共用 24 单位坐标。队列特有图标沿用旧端 FtIcon 轮廓。
@Composable
private fun UploadGlyph(path: String, ink: Color, size: Dp, stroke: Float) {
    val outline = remember(path) { PathParser().parsePathString(path).toPath() }
    Canvas(Modifier.size(size)) {
        scale(this.size.minDimension / 24f, Offset.Zero) {
            drawPath(outline, ink, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
internal fun UploadBadge(kind: UploadKind, size: Dp, done: Boolean = false, row: UploadRow? = null) {
    val meal = row?.mealIndex ?: -1
    val (tint, ink) = when {
        done -> MealTints[5] to UploadSuccessInk
        meal >= 0 -> MealTints[meal] to MealInks[meal]
        kind == UploadKind.Ai -> UploadScanTint to UploadScanInk
        kind == UploadKind.Diary -> UploadDiaryTint to UploadDiaryInk
        kind == UploadKind.Avatar -> MealTints[2] to MealInks[2]
        kind == UploadKind.Food -> MealTints[0] to MealInks[0]
        else -> UploadIconTint to Deep
    }
    val icon = if (row == null) 19.dp else 18.dp
    val stroke = if (row == null) 2.2f else 1.8f
    val shape = if (row == null) CircleShape else RoundedCornerShape(11.dp)
    Box(Modifier.size(size).background(tint, shape), contentAlignment = Alignment.Center) {
        when {
            done -> UploadGlyph("m5 12.5 4.5 4.5L19 7.5", ink, icon, stroke)
            meal >= 0 -> {
                val glyph = listOf(Glyph.Breakfast, Glyph.Lunch, Glyph.Dinner, Glyph.Snack)[meal]
                FitIcon(glyph, ink, Modifier.size(icon))
            }
            kind == UploadKind.Avatar -> UploadGlyph(Glyph.Person.path, ink, icon, stroke)
            kind == UploadKind.Food -> BowlIcon(Modifier.size(icon), ink)
            kind == UploadKind.Diary -> UploadGlyph(
                "M6 4h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2Z " +
                    "M4 16l5-5 5 5 3-3 3 3 M16 8a1 1 0 1 1-2 0 1 1 0 1 1 2 0Z", ink, icon, stroke)
            kind == UploadKind.Ai -> UploadGlyph(
                "M10 3c.9 6 2.7 8 8 9-5.3 1-7.1 3-8 9-.9-6-2.7-8-8-9 5.3-1 7.1-3 8-9Z M19 3v5m-2.5-2.5h5",
                ink, icon, stroke)
            else -> UploadGlyph("M12 16V3m-5 5 5-5 5 5M4 15v5h16v-5", ink, icon, stroke)
        }
    }
}

@Composable
internal fun UploadMeter(track: UploadTrack, percent: Int, height: Dp, done: Boolean = false) {
    if (track == UploadTrack.None) return
    val scan = track == UploadTrack.Scan
    val fraction = percent / 10000f
    val progress = Modifier.fillMaxWidth().height(height).clip(CircleShape).background(Tint).semantics {
        contentDescription = if (scan) "AI 识别进度" else "图片上传进度"
        progressBarRangeInfo = if (scan) ProgressBarRangeInfo.Indeterminate else ProgressBarRangeInfo(fraction, 0f..1f)
    }
    if (scan) {
        val phase = if (LocalMotionEnabled.current) {
            rememberInfiniteTransition(label = "识别").animateFloat(
                -.6f, 1f, infiniteRepeatable(tween(1450, easing = CubicBezierEasing(.42f, 0f, .58f, 1f))),
                label = "扫描光带")
        } else null
        val brush = remember {
            Brush.horizontalGradient(listOf(UploadScanInk.copy(alpha = 0f), UploadScanInk, UploadScanInk.copy(alpha = 0f)))
        }
        Canvas(progress) {
            if (phase == null) drawRect(brush)
            else translate(left = phase.value * size.width) {
                scale(.6f, 1f, Offset.Zero) { drawRect(brush) }
            }
        }
    } else {
        val animated = if (LocalMotionEnabled.current) {
            animateFloatAsState(fraction, tween(420, easing = LinearEasing), label = "图片传输")
        } else null
        Canvas(progress) {
            // 重试或队列新增时立即回落，不能显示超过已传输量的进度。
            val width = size.width * minOf(animated?.value ?: fraction, fraction)
            val fill = Size(width, size.height)
            val radius = CornerRadius(size.height / 2)
            if (done) drawRoundRect(UploadSuccessInk, size = fill, cornerRadius = radius)
            else drawRoundRect(IntakeFill, size = fill, cornerRadius = radius)
        }
    }
}
