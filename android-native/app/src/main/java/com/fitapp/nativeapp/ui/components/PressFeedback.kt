package com.fitapp.nativeapp

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.semantics.Role

internal enum class PressStyle { Row, Text, Scale, Card }

@Composable
internal fun Modifier.pressFeedback(
    source: MutableInteractionSource, shrink: Boolean
): Modifier = pressVisual(source, if (shrink) PressStyle.Scale else PressStyle.Text)

@Composable
private fun Modifier.pressVisual(source: MutableInteractionSource, style: PressStyle): Modifier {
    val pressed by source.collectIsPressedAsState()
    val motion = LocalMotionEnabled.current
    val card = style == PressStyle.Card
    if (card && !motion) return graphicsLayer { alpha = if (pressed) .94f else 1f }
    val fraction = animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = pressTiming(pressed, motion), label = "按压"
    )
    return graphicsLayer {
        if (motion && (card || style == PressStyle.Scale)) {
            val target = if (card) FitMotion.CardPressedScale else .96f
            scaleX = 1f + (target - 1f) * fraction.value
            scaleY = scaleX
        } else alpha = 1f - (if (style == PressStyle.Scale) .15f else .3f) * fraction.value
    }
}

private fun pressTiming(pressed: Boolean, motion: Boolean): androidx.compose.animation.core.AnimationSpec<Float> =
    if (!motion) snap() else tween(if (pressed) FitMotion.PressIn else FitMotion.Release, easing = TabEase)

// Keep the hit target outside the animated layer. Compose still handles scroll cancellation,
// disabled controls, accessibility actions and long clicks.
@Composable
internal fun Modifier.fitClick(
    press: PressStyle = PressStyle.Row,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    onClick: () -> Unit
): Modifier {
    val source = remember { MutableInteractionSource() }
    return clickable(source, indication = null, enabled = enabled, onClickLabel = onClickLabel,
        role = role, onClick = onClick).withFeedback(source, press)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.fitCombinedClick(
    enabled: Boolean = true,
    onClickLabel: String? = null,
    role: Role? = null,
    onLongClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    press: PressStyle = PressStyle.Row,
    onClick: () -> Unit
): Modifier {
    val source = remember { MutableInteractionSource() }
    return combinedClickable(source, indication = null, enabled = enabled, onClickLabel = onClickLabel,
        role = role, onLongClickLabel = onLongClickLabel, onLongClick = onLongClick, onClick = onClick)
        .withFeedback(source, press)
}

@Composable
internal fun Modifier.fitToggleable(
    value: Boolean, enabled: Boolean = true, role: Role? = null, onValueChange: (Boolean) -> Unit
): Modifier {
    val source = remember { MutableInteractionSource() }
    return toggleable(value, source, indication = null, enabled = enabled, role = role,
        onValueChange = onValueChange).keyboardFocus(source)
}

@Composable
internal fun Modifier.fitSelectable(
    selected: Boolean, enabled: Boolean = true, role: Role? = null, onClick: () -> Unit
): Modifier {
    val source = remember { MutableInteractionSource() }
    return selectable(selected, source, indication = null, enabled = enabled, role = role,
        onClick = onClick).keyboardFocus(source)
}

// Switches and single-choice rows already show their state. Keep keyboard focus visible
// without painting the whole touch target on a tap.
@Composable
private fun Modifier.keyboardFocus(source: MutableInteractionSource): Modifier {
    val focused by source.collectIsFocusedAsState()
    return drawBehind {
        if (focused) drawOutline(FormRound.createOutline(size, layoutDirection, this), Tint)
    }
}

@Composable
private fun Modifier.withFeedback(source: MutableInteractionSource, press: PressStyle): Modifier {
    if (press != PressStyle.Row) {
        return keyboardFocus(source).pressVisual(source, press)
    }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val amount = animateFloatAsState(
        targetValue = when {
            focused -> 1f
            pressed -> .55f
            else -> 0f
        },
        animationSpec = pressTiming(pressed, LocalMotionEnabled.current),
        label = "列表按压"
    )
    return drawBehind {
        if (amount.value > 0f) {
            drawOutline(FormRound.createOutline(size, layoutDirection, this), Tint, alpha = amount.value)
        }
    }
}
