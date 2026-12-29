package com.fitapp.nativeapp

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private val CountHueIndices = listOf(1, 4, 2, 5, 3)

// A tap on the card or its + button has one origin, in card coordinates.
// The observer never consumes events, so scrolling, long press and piece editing remain separate.
private class CountTouch {
    var origin: Offset? = null
    var pressed by mutableStateOf(false)
}

private class CountBurst(val origin: Offset?, val count: Int) {
    val label = if (count % 10 == 0) "$count！" else "+1"
}

private const val MaxBursts = 4

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CountCard(
    item: CountFood,
    hueIndex: Int,
    thumb: (@Composable () -> Unit)? = null,
    onIncrement: (Int) -> Int?,
    onEditPiece: () -> Unit,
    onLongClick: () -> Unit
) {
    val slot = CountHueIndices[hueIndex % CountHueIndices.size]
    val hue = MealInks[slot]
    val background = MealTints[slot]
    val touch = remember { CountTouch() }
    val motion = LocalMotionEnabled.current
    val bursts = remember(motion) { mutableStateListOf<CountBurst>() }
    val press = remember { MutableInteractionSource() }
    val scale = animateFloatAsState(
        if (motion && touch.pressed) .985f else 1f,
        if (!motion) snap() else tween(if (touch.pressed) FitMotion.PressIn else FitMotion.Release, easing = TabEase),
        label = "计数卡按压"
    )
    fun step(delta: Int) {
        val next = onIncrement(delta) ?: return
        if (delta > 0 && motion) {
            // Only limit overlapping visual effects. Every accepted tap has already been counted.
            if (bursts.size == MaxBursts) bursts.removeAt(0)
            bursts.add(CountBurst(touch.origin, next))
        } else if (delta < 0) {
            bursts.removeAll { it.count > next }
        }
    }
    Box(
        Modifier.fillMaxWidth()
            .pointerInput(touch) {
                try {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.type == PointerEventType.Press) {
                                touch.origin = event.changes.first().position
                                touch.pressed = true
                            }
                            val final = awaitPointerEvent(PointerEventPass.Final)
                            if (final.changes.none { it.pressed }) {
                                touch.pressed = false
                                touch.origin = null
                            } else if (final.changes.any { it.isConsumed && it.position != it.previousPosition }) {
                                touch.pressed = false
                            }
                        }
                    }
                } finally {
                    touch.pressed = false
                    touch.origin = null
                }
            }
            .combinedClickable(
                interactionSource = press, indication = null, role = Role.Button,
                onLongClickLabel = "管理这项食物", onLongClick = onLongClick,
                onClickLabel = "加一", onClick = { step(1) }
            ).graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .glassFrame()
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 17.dp, end = 17.dp, top = 17.dp, bottom = 13.dp)) {
            CountHead(item, hue, background, thumb, onEditPiece)
            Spacer(Modifier.height(15.dp))
            CountBeads(item.count, hue, background)
            Spacer(Modifier.height(8.dp))
            CountControls(item, hue, ::step)
        }
        for (burst in bursts) key(burst) {
            BurstEffect(burst, hue, background, Modifier.matchParentSize()) { bursts.remove(burst) }
        }
    }
}

@Composable
private fun CountHead(
    item: CountFood, hue: Color, background: Color, thumb: (@Composable () -> Unit)?, onEdit: () -> Unit
) {
    val base = item.food.foodUnit()
    val piece = item.piece?.let { "一${item.unit} ${it.foodNumber()}$base" }
    val pieceColor = if (piece == null) hue else Muted
    val energy = item.knownNutrient("kcal")?.takeIf { item.count > 0 && it.isFinite() }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(11.dp), Alignment.CenterVertically) {
        if (thumb != null) thumb()
        else Box(
            Modifier.size(46.dp).background(background, FormRound),
            contentAlignment = Alignment.Center
        ) { BowlIcon(Modifier.size(22.dp), hue) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(item.name, color = Ink, style = FitType.sectionTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(
                Modifier.clip(CircleShape).background(if (piece == null) background else Color.Transparent)
                    .fitClick(press = PressStyle.Text, role = Role.Button, onClickLabel = "修改单位和重量", onClick = onEdit)
                    .padding(horizontal = if (piece == null) 6.dp else 0.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                Num(piece ?: "一${item.unit}多少 $base？", Modifier.weight(1f, fill = false), size = 13, color = pieceColor)
                Icon(Icons.Outlined.Edit, null, Modifier.size(12.dp), tint = pieceColor)
            }
        }
        if (energy != null) {
            Row(Modifier.align(Alignment.Top), Arrangement.spacedBy(3.dp), Alignment.Bottom) {
                CountRoll(energy.roundToInt(), 17, DietLinkInk, Modifier.alignByBaseline())
                Label("大卡", Modifier.alignByBaseline(), size = 11, color = Muted, bold = true)
            }
        }
    }
}

@Composable
private fun CountControls(item: CountFood, hue: Color, step: (Int) -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    val amount = item.grams?.let { "共 ${it.foodNumber()}${item.food.foodUnit()}" }
    val hint = if (item.count == 0) "吃一个，点一下" else amount ?: "还没填重量"
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Three digits still fit. Keep the stepper under the user's finger across 99 -> 100.
        val stack = maxWidth < 300.dp || fontScale >= 1.25f || item.unit.length > 2 || item.count >= 1000
        val controls: @Composable () -> Unit = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                CountStep(item.name, false, item.count > 0, hue) { step(-1) }
                Row(
                    Modifier.weight(1f, fill = false).widthIn(min = 69.dp)
                        .clearAndSetSemantics { text = AnnotatedString("${item.count}${item.unit}") },
                    horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val digits = item.count.toString().length
                    val size = when {
                        digits > 5 -> 16
                        digits > 3 || (stack && fontScale >= 1.25f) -> 22
                        else -> 29
                    }
                    CountRoll(item.count, size, if (item.count == 0) LoginHint else Ink, Modifier.alignByBaseline(), pop = true)
                    Label(item.unit, Modifier.alignByBaseline(), size = 14, color = Muted, bold = true)
                }
                CountStep(item.name, true, true, hue) { step(1) }
            }
        }
        if (stack) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Num(hint, size = 13, color = Muted)
                Box(Modifier.align(Alignment.End)) { controls() }
            }
        } else {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Num(hint, Modifier.weight(1f), size = 13, color = Muted)
                controls()
            }
        }
    }
}

@Composable
private fun CountStep(name: String, add: Boolean, enabled: Boolean, hue: Color, click: () -> Unit) {
    val shape = RoundedCornerShape(11.dp)
    Box(
        Modifier.size(40.dp).semantics { contentDescription = name + if (add) "加一" else "减一" }
            .fitClick(PressStyle.Scale, enabled = enabled, role = Role.Button, onClick = click)
            .graphicsLayer { alpha = if (enabled) 1f else .35f }
            .then(if (add) Modifier.shadow(6.dp, shape, ambientColor = hue, spotColor = hue) else Modifier)
            .clip(shape).background(if (add) hue else Tint),
        contentAlignment = Alignment.Center
    ) {
        Icon(if (add) Icons.Rounded.Add else Icons.Rounded.Remove, null,
            Modifier.size(if (add) 23.dp else 21.dp), tint = if (add) Surface else Muted)
    }
}

@Composable
private fun BurstEffect(burst: CountBurst, hue: Color, tint: Color, modifier: Modifier, done: () -> Unit) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(burst) {
        progress.animateTo(1f, tween(740, easing = LinearEasing))
        done()
    }
    BoxWithConstraints(modifier) {
        val at = burst.origin ?: Offset(constraints.maxWidth / 2f, constraints.maxHeight / 2f)
        val cardWidth = constraints.maxWidth.toFloat()
        Canvas(Modifier.fillMaxSize()) {
            val f = TabEase.transform((progress.value * 740f / 620f).coerceAtMost(1f))
            drawCircle(tint, 104.dp.toPx() * (.1f + 1.5f * f), at, alpha = .55f * (1f - f))
        }
        Text(
            burst.label,
            Modifier.clearAndSetSemantics {}.graphicsLayer {
                val enter = progress.value < .2f
                val t = TabEase.transform(if (enter) progress.value / .2f else (progress.value - .2f) / .8f)
                alpha = if (enter) t else 1f - t
                scaleX = if (enter) .6f + .5f * t else 1.1f - .1f * t
                scaleY = scaleX
                // Keep the peak readable for taps near the card edge, including wide "100！" labels.
                val inset = (size.width * .55f).coerceAtMost(cardWidth / 2)
                translationX = at.x.coerceIn(inset, cardWidth - inset) - size.width / 2
                translationY = at.y.coerceAtLeast(size.height) - size.height * (if (enter) .3f + .5f * t else .8f + 1.5f * t)
            },
            color = hue, fontSize = 25.sp, lineHeight = 32.sp, style = FitType.metric, fontWeight = FontWeight.ExtraBold
        )
    }
}
