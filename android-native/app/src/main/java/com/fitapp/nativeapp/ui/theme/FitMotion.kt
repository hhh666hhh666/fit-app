package com.fitapp.nativeapp

import android.animation.ValueAnimator
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

/** Durations in milliseconds. Compose applies nonzero system duration scales itself. */
internal object FitMotion {
    const val PressIn = 75
    const val Release = 140
    const val CardPressedScale = .98f
    const val Short = 120
    const val State = 180
    const val Tab = 220
    const val Enter = 275
    const val Exit = 215
    const val HomeReturn = 250
    val HomeReturnEase = CubicBezierEasing(.25f, .22f, .32f, 1f)
    const val PullStiffness = 1100f
    const val PullSpin = 840
    const val Correction = 920
}

internal val LocalMotionEnabled = compositionLocalOf { ValueAnimator.areAnimatorsEnabled() }

@Composable
internal fun motionEnabled(): Boolean {
    val resolver = LocalContext.current.contentResolver
    val key = Settings.Global.ANIMATOR_DURATION_SCALE
    fun enabled() = Settings.Global.getFloat(resolver, key, 1f) > 0f
    // One observer at the root, including API 26–32. Switching while a gesture is
    // active must not recreate the navigation stack or any pending business task.
    var allowed by remember(resolver) { mutableStateOf(enabled()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { allowed = enabled() }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(key), false, observer)
        allowed = enabled()
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return allowed
}

/** First frame and disabled motion show the real value. Never drive labels or writes from this. */
@Composable
internal fun rememberFillFraction(fraction: Float): State<Float> {
    val value = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    if (!LocalMotionEnabled.current) return rememberUpdatedState(value)
    return animateFloatAsState(value, tween(FitMotion.State, easing = TabEase), label = "进度")
}
