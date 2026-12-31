package com.audio8.tts.ui.theme

import android.animation.ValueAnimator
import android.content.ContentResolver
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

object MonoEasing {
    val standard = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** Emphasized decelerate: fast start, long soft landing — used for entrances and reveals. */
    val emphasizedDecel = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** Emphasized accelerate: slow start, quick exit — used for dismissed elements. */
    val emphasizedAccel = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /** Gentle in-out for cross-fades and colour sweeps. */
    val gentle = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
}

object MonoMotion {
    val press = tween<Float>(durationMillis = 90, easing = LinearEasing)
    val pressFloat = tween<Float>(durationMillis = 90, easing = LinearEasing)
    val fast = tween<Float>(durationMillis = 160, easing = MonoEasing.standard)
    val fastColor = tween<Color>(durationMillis = 160, easing = MonoEasing.gentle)
    val fastDp = tween<Dp>(durationMillis = 160, easing = MonoEasing.standard)
    val crossfade = tween<Float>(durationMillis = 200, easing = MonoEasing.gentle)
    val enter = tween<Float>(durationMillis = 280, easing = MonoEasing.emphasizedDecel)
    val exit = tween<Float>(durationMillis = 170, easing = MonoEasing.emphasizedAccel)
    val tabSwitch = tween<Float>(durationMillis = 300, easing = MonoEasing.emphasizedDecel)
    val tabSwitchOffset = tween<IntOffset>(durationMillis = 300, easing = MonoEasing.emphasizedDecel)
    val enterOffset = tween<IntOffset>(durationMillis = 280, easing = MonoEasing.emphasizedDecel)
    val exitOffset = tween<IntOffset>(durationMillis = 170, easing = MonoEasing.emphasizedAccel)
    val reveal = tween<Float>(durationMillis = 560, easing = MonoEasing.emphasizedDecel)
    val expandSize = tween<IntSize>(durationMillis = 240, easing = MonoEasing.emphasizedDecel)
    val slideOffset = tween<IntOffset>(durationMillis = 260, easing = MonoEasing.emphasizedDecel)
    val sweepFast = tween<Float>(durationMillis = 900, easing = LinearEasing)
    val sweep = tween<Float>(durationMillis = 1300, easing = LinearEasing)
    val scan = tween<Float>(durationMillis = 1350, easing = LinearEasing)
    val move = spring<Float>(dampingRatio = 0.86f, stiffness = 380f)
    val moveDp = spring<Dp>(dampingRatio = 0.86f, stiffness = 380f)
    val moveOffset = spring<IntOffset>(
        dampingRatio = 0.86f,
        stiffness = 380f,
        visibilityThreshold = IntOffset(1, 1),
    )
    val sheet = spring<Float>(dampingRatio = 0.90f, stiffness = 420f)
    val sheetOffset = spring<IntOffset>(
        dampingRatio = 0.90f,
        stiffness = 420f,
        visibilityThreshold = IntOffset(1, 1),
    )

    /** Slightly under-damped pop for press/release feedback on controls. */
    val pressPop = spring<Float>(dampingRatio = 0.55f, stiffness = 620f, visibilityThreshold = 0.001f)

    /** Playful pop for selection chips and pills. */
    val chipPop = spring<Float>(dampingRatio = 0.62f, stiffness = 460f, visibilityThreshold = 0.001f)

    /** Critically-damped settle for waveform bars and level meters (no overshoot, no wobble). */
    val settle = spring<Float>(dampingRatio = 1f, stiffness = 240f, visibilityThreshold = 0.001f)

    /** Soft, slow spring for breathing / floating accents. */
    val drift = spring<Float>(dampingRatio = 0.9f, stiffness = 120f, visibilityThreshold = 0.001f)

    val softSpring: Float = Spring.DampingRatioMediumBouncy
}

val LocalAnimationsEnabled = staticCompositionLocalOf { true }

/** True unless the system animator duration scale is 0 ("remove animations"). Observes changes live. */
@Composable
fun rememberAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    val view = LocalView.current
    val resolver: ContentResolver = context.contentResolver
    fun readEnabled(): Boolean = runCatching {
        Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f &&
            ValueAnimator.areAnimatorsEnabled()
    }.getOrDefault(true)

    var enabled by remember { mutableStateOf(readEnabled()) }
    DisposableEffect(resolver, view) {
        if (view.isInEditMode) return@DisposableEffect onDispose {}
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = readEnabled()
            }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        enabled = readEnabled()
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return enabled
}
