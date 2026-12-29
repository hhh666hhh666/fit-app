package com.fitapp.nativeapp

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Only the drawing rolls. Layout, baselines and accessibility always expose the latest value. */
@Composable
internal fun CountRoll(
    value: Int,
    size: Int,
    color: Color,
    modifier: Modifier = Modifier,
    pop: Boolean = false
) {
    val digits = value.coerceAtLeast(0).toString()
    val style = (if (pop || size >= 22) FitType.metric else FitType.number)
        .copy(fontSize = size.sp, lineHeight = (size * 1.1f).sp)
    if (!ValueAnimator.areAnimatorsEnabled()) {
        Text(digits, modifier, color, style = style, maxLines = 1)
        return
    }

    val measurer = rememberTextMeasurer()
    val glyphs = remember(measurer, style) { List(10) { measurer.measure(it.toString(), style) } }
    val previous = remember { mutableIntStateOf(value) }
    val before = remember(value) { previous.intValue }
    SideEffect { previous.intValue = value }
    val zoom = remember { Animatable(1f) }
    LaunchedEffect(value, pop) {
        zoom.snapTo(1f)
        if (pop && value > before && value % 10 == 0) {
            zoom.animateTo(1.18f, tween(168, easing = FitEase))
            zoom.animateTo(1f, tween(392, easing = FitEase))
        }
    }
    // Key by place, not string index. A new high digit rolls from zero on carry.
    val positions = digits.mapIndexed { i, char ->
        val place = digits.lastIndex - i
        key(place) {
            val target = char.digitToInt().toFloat()
            val position = remember {
                Animatable(if (place >= before.toString().length) 0f else target)
            }
            LaunchedEffect(target) { position.animateTo(target, tween(420, easing = FitEase)) }
            position
        }
    }
    Text(
        digits, modifier.graphicsLayer { scaleX = zoom.value; scaleY = zoom.value }
            .drawWithContent {
                if (positions.indices.all { positions[it].value == digits[it].digitToInt().toFloat() }) {
                    drawContent()
                } else {
                    val width = this.size.width / digits.length
                    val height = this.size.height
                    clipRect {
                        positions.forEachIndexed { i, position ->
                            val offset = position.value.coerceIn(0f, 9f)
                            val first = offset.toInt()
                            for (n in first..minOf(first + 1, 9)) {
                                val x = (i + .5f) * width - glyphs[n].size.width / 2f
                                drawText(glyphs[n], color, Offset(x, (n - offset) * height))
                            }
                        }
                    }
                }
            },
        color, style = style, maxLines = 1
    )
}

/** The ones row finishes merging at 480 ms, then the next ten appears at 520 ms. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CountBeads(count: Int, hueFg: Color, hueBg: Color) {
    val enabled = ValueAnimator.areAnimatorsEnabled()
    val tens = count / 10
    val previous = remember { mutableIntStateOf(count) }
    val before = remember(count) { previous.intValue }
    SideEffect { previous.intValue = count }
    // An immediate 10 -> 11 must not cancel the merge. 10 -> 9 must cancel it.
    val merge = remember(tens, enabled) { Animatable(if (enabled && tens > before / 10) 0f else 1f) }
    LaunchedEffect(merge) {
        if (merge.value < 1f) merge.animateTo(1f, tween(520, easing = LinearEasing))
    }
    val merging by remember(merge) { derivedStateOf { merge.value < 1f } }
    val badges = if (merging) tens - 1 else tens
    val ones = if (merging) 10 else count % 10
    val added = enabled && count > before
    val fill = remember(ones, enabled) { Animatable(if (added && ones > 0) 0f else 1f) }
    LaunchedEffect(fill) {
        if (fill.value < 1f) fill.animateTo(1f, tween(260, easing = LinearEasing))
    }

    FlowRow(
        Modifier.fillMaxWidth().clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        // Keep unusually large or weightless counts bounded rather than composing thousands of views.
        if (badges > 6) {
            Box(Modifier.heightIn(min = 26.dp).background(hueBg, CircleShape)
                .padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                Label("× $badges 组", size = 11, color = hueFg, bold = true)
            }
        } else repeat(badges) { i ->
            TenBadge(hueFg, added && i == badges - 1)
        }
        Canvas(Modifier.width(184.dp).height(26.dp)) {
            val unit = size.width / 184f
            val baseRadius = 6.5f * unit
            val outline = Stroke(width = 1.5f * unit)
            val edge = FrostShadow.copy(alpha = .20f)
            val collapse = if (merging) FastOutLinearInEasing.transform((merge.value * 520 / 480).coerceAtMost(1f)) else 0f
            repeat(10) { i ->
                val phase = if (i == ones - 1) fill.value else 1f
                val scale = when {
                    merging -> 1f - .6f * collapse
                    phase < .7f -> .3f + .95f * FitEase.transform(phase / .7f)
                    else -> 1.25f - .25f * FitEase.transform((phase - .7f) / .3f)
                }
                val radius = baseRadius * scale
                val x = baseRadius + 19f * unit * i - (15f + 19f * i) * unit * collapse
                val center = Offset(x, size.height / 2)
                val tint = if (i < ones) TabEase.transform((phase * 260 / 150).coerceAtMost(1f)) else 0f
                if (tint > 0f) drawCircle(hueFg, radius, center, alpha = tint * (1f - collapse))
                if (tint < 1f) drawCircle(lerp(edge, hueFg, tint), (radius - outline.width / 2).coerceAtLeast(0f),
                    center, alpha = 1f - collapse, style = outline)
            }
        }
    }
}

@Composable
private fun TenBadge(color: Color, enter: Boolean) {
    val progress = remember { Animatable(if (enter) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (progress.value < 1f) progress.animateTo(1f, tween(520, easing = LinearEasing))
    }
    Box(
        Modifier.size(26.dp).graphicsLayer {
            val t = progress.value
            alpha = FitEase.transform((t / .6f).coerceAtMost(1f))
            val zoom = if (t < .6f) .2f + .95f * alpha else 1.15f - .15f * FitEase.transform((t - .6f) / .4f)
            scaleX = zoom
            scaleY = zoom
        }.shadow(4.dp, CircleShape, ambientColor = color, spotColor = color).background(color, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text("10", color = Surface, style = FitType.metric, fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1)
    }
}
