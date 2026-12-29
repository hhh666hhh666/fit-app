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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.semantics.Role

internal enum class PressStyle { Row, Text, Scale }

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
    onClick: () -> Unit
): Modifier {
    val source = remember { MutableInteractionSource() }
    return combinedClickable(source, indication = null, enabled = enabled, onClickLabel = onClickLabel,
        role = role, onLongClickLabel = onLongClickLabel, onLongClick = onLongClick, onClick = onClick)
        .withFeedback(source, PressStyle.Row)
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
        return keyboardFocus(source).pressFeedback(source, shrink = press == PressStyle.Scale)
    }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val amount = animateFloatAsState(
        targetValue = when {
            focused -> 1f
            pressed -> .55f
            else -> 0f
        },
        animationSpec = if (pressed) snap() else tween(150, easing = TabEase),
        label = "列表按压"
    )
    return drawBehind {
        if (amount.value > 0f) {
            drawOutline(FormRound.createOutline(size, layoutDirection, this), Tint, alpha = amount.value)
        }
    }
}
