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

    /** Liquid silk deceleration: effortless start, long cushioned landing (for page/panel morphs). */
    val silky = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    /** Symmetric liquid in-out for position / morph transitions. */
    val silkyInOut = CubicBezierEasing(0.45f, 0f, 0.15f, 1f)
}

object MonoMotion {
    val press = tween<Float>(durationMillis = 110, easing = MonoEasing.silky)
    val pressFloat = tween<Float>(durationMillis = 110, easing = MonoEasing.silky)
    val fast = tween<Float>(durationMillis = 200, easing = MonoEasing.silky)
    val fastColor = tween<Color>(durationMillis = 240, easing = MonoEasing.silkyInOut)
    val fastDp = tween<Dp>(durationMillis = 200, easing = MonoEasing.silky)
    val crossfade = tween<Float>(durationMillis = 260, easing = MonoEasing.silkyInOut)
    val enter = tween<Float>(durationMillis = 380, easing = MonoEasing.silky)
    val exit = tween<Float>(durationMillis = 200, easing = MonoEasing.silkyInOut)
    val tabSwitch = tween<Float>(durationMillis = 360, easing = MonoEasing.silky)
    val tabSwitchOffset = tween<IntOffset>(durationMillis = 380, easing = MonoEasing.silky)
    val enterOffset = tween<IntOffset>(durationMillis = 360, easing = MonoEasing.silky)
    val exitOffset = tween<IntOffset>(durationMillis = 200, easing = MonoEasing.silkyInOut)
    val reveal = tween<Float>(durationMillis = 680, easing = MonoEasing.silky)
    val expandSize = tween<IntSize>(durationMillis = 340, easing = MonoEasing.silky)
    val slideOffset = tween<IntOffset>(durationMillis = 360, easing = MonoEasing.silky)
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

    /** Liquid-smooth spring for sliders, pill thumbs and morphing curves (barely any overshoot). */
    val liquid = spring<Float>(dampingRatio = 0.86f, stiffness = 360f, visibilityThreshold = 0.001f)

    /** Pill-thumb / tab indicator glide: silky follow, soft settle, never rubbery. */
    val glideOffset = spring<IntOffset>(
        dampingRatio = 0.86f,
        stiffness = 380f,
        visibilityThreshold = IntOffset(1, 1),
    )

    /** Press-in spring (quick, crisp). */
    val pressIn = spring<Float>(dampingRatio = 0.92f, stiffness = 900f, visibilityThreshold = 0.001f)

    /** Size spring for primary circular buttons growing/shrinking with state. */
    val sizeSpring = spring<Float>(dampingRatio = 0.72f, stiffness = 420f, visibilityThreshold = 0.001f)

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
