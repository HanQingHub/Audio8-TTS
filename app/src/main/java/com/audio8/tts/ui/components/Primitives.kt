@file:OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.audio8.tts.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.audio8.tts.ui.theme.LocalAnimationsEnabled
import com.audio8.tts.ui.theme.LocalMonoColors
import com.audio8.tts.ui.theme.MonoDimens
import com.audio8.tts.ui.theme.MonoEasing
import com.audio8.tts.ui.theme.MonoMotion
import com.audio8.tts.ui.theme.MonoType
import kotlin.math.floor
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------------------------
// Hairlines & press feedback
// ---------------------------------------------------------------------------------------------

@Composable
fun MonoHairline(
    modifier: Modifier = Modifier,
    color: Color = LocalMonoColors.current.hairline,
    insetStart: Dp = 0.dp,
) {
    Box(
        modifier
            .fillMaxWidth()
            .padding(start = insetStart)
            .height(1.dp)
            .drawBehind {
                val y = size.height / 2f
                drawLine(color, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            },
    )
}

fun Modifier.monoBottomBorder(color: Color, insetStart: Dp = 0.dp): Modifier = drawBehind {
    val y = size.height - 0.5f
    drawLine(color, Offset(insetStart.toPx(), y), Offset(size.width, y), strokeWidth = 1f)
}

@Composable
fun Modifier.monoClickable(
    shape: Shape = RoundedCornerShape(MonoDimens.radiusSmall),
    pressOverlay: Boolean = true,
    scaleOnPress: Float? = null,
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClickLabel: String? = null,
    onClick: () -> Unit,
): Modifier {
    val c = LocalMonoColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val overlayAlpha by animateFloatAsState(
        targetValue = if (pressed && pressOverlay && enabled) 1f else 0f,
        animationSpec = if (pressed) MonoMotion.press else MonoMotion.fast,
        label = "pressOverlay",
    )
    val scale by animateFloatAsState(
        targetValue = if (pressed && scaleOnPress != null && enabled) scaleOnPress else 1f,
        animationSpec = if (pressed) MonoMotion.press else MonoMotion.pressPop,
        label = "pressScale",
    )
    return this
        .graphicsLayer {
            if (scaleOnPress != null) {
                scaleX = scale
                scaleY = scale
            }
        }
        .clip(shape)
        .drawWithContent {
            drawContent()
            if (overlayAlpha > 0.004f) drawRect(c.pressed, alpha = overlayAlpha)
        }
        .clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = role,
            onClickLabel = onClickLabel,
            onClick = onClick,
        )
}

@Composable
fun Modifier.monoPlainClickable(
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClickLabel: String? = null,
    onClick: () -> Unit,
): Modifier {
    val interactionSource = remember { MutableInteractionSource() }
    return clickable(
        interactionSource = interactionSource,
        indication = null,
        enabled = enabled,
        role = role,
        onClickLabel = onClickLabel,
        onClick = onClick,
    )
}

// ---------------------------------------------------------------------------------------------
// Progress & spinner
// ---------------------------------------------------------------------------------------------

@Composable
fun MonoActivityIndicator(
    modifier: Modifier = Modifier,
    color: Color = LocalMonoColors.current.fg,
    size: Dp = 16.dp,
    strokeWidth: Dp = 1.8.dp,
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    if (animationsEnabled) {
        val transition = rememberInfiniteTransition(label = "spinner")
        val angle = transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(MonoMotion.sweepFast),
            label = "spinnerAngle",
        )
        Canvas(modifier.size(size).graphicsLayer { rotationZ = angle.value }) {
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = 265f,
                useCenter = false,
                style = Stroke(width = strokeWidth.toPx(), cap = StrokeCap.Round),
            )
        }
    } else {
        Canvas(modifier.size(size)) {
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = 265f,
                useCenter = false,
                style = Stroke(width = strokeWidth.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}

/** 2px monochrome linear progress; pass [progress] = null for an honest indeterminate sweep. */
@Composable
fun MonoLinearProgress(
    progress: Float?,
    modifier: Modifier = Modifier,
    color: Color = LocalMonoColors.current.fg,
    trackColor: Color = LocalMonoColors.current.track,
    height: Dp = 2.dp,
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val phase = if (progress == null && animationsEnabled) {
        val transition = rememberInfiniteTransition(label = "indeterminate")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(MonoMotion.sweep),
            label = "indeterminatePhase",
        )
    } else null

    // Smooth determinate progress so step changes (encoding %, download %, recording clock) glide
    // instead of jumping; indeterminate keeps its sweeping segment.
    val animatedProgress by animateFloatAsState(
        targetValue = (progress ?: 0f).coerceIn(0f, 1f),
        animationSpec = if (animationsEnabled) tween(durationMillis = 260, easing = MonoEasing.emphasizedDecel) else tween(0),
        label = "progressSmooth",
    )
    val shownProgress = if (animationsEnabled) animatedProgress else (progress ?: 0f).coerceIn(0f, 1f)

    Canvas(modifier.fillMaxWidth().height(height)) {
        val h = size.height
        val w = size.width
        val radius = androidx.compose.ui.geometry.CornerRadius(h / 2f, h / 2f)
        drawRoundRect(trackColor, topLeft = Offset.Zero, size = Size(w, h), cornerRadius = radius)
        if (progress != null) {
            val fw = w * shownProgress
            if (fw > 0.01f) {
                drawRoundRect(
                    color,
                    topLeft = Offset.Zero,
                    size = Size(fw.coerceAtLeast(h), h),
                    cornerRadius = radius,
                )
            }
        } else {
            val p = phase?.value ?: 0.5f
            val segW = w * 0.32f
            val travel = w + segW
            val x = p * travel - segW
            val left = x.coerceIn(0f, w)
            val right = (x + segW).coerceIn(0f, w)
            if (right > left) {
                drawRoundRect(color, topLeft = Offset(left, 0f), size = Size(right - left, h), cornerRadius = radius)
            }
        }
    }
}

/**
 * Small status dot that breathes while [pulsing]: a filled core plus an expanding, fading halo.
 * Used for live states (model ready, recording, streaming) without adding any text.
 */
@Composable
fun MonoPulseDot(
    pulsing: Boolean,
    modifier: Modifier = Modifier,
    color: Color = LocalMonoColors.current.fg,
    coreSize: Dp = 7.dp,
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val transition = rememberInfiniteTransition(label = "pulseDot")
    val phase = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = androidx.compose.animation.core.RepeatMode.Restart,
        ),
        label = "pulsePhase",
    )
    Canvas(modifier.size(coreSize * 2.4f)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val r = coreSize.toPx() / 2f
        if (pulsing && animationsEnabled) {
            val t = phase.value
            // Expanding ring: grows and fades out, then restarts without a visible seam.
            val ringR = r + (size.minDimension / 2f - r) * t
            drawCircle(color.copy(alpha = (1f - t) * 0.35f), radius = ringR, center = center)
        }
        drawCircle(color, radius = r, center = center)
    }
}

/**
 * Compact monochrome equalizer: bars rest at a low tick when idle and dance with staggered phases
 * while [active]. Used wherever audio is audibly playing (history rows, voice previews, mini player).
 */
@Composable
fun MonoEqualizerBars(
    active: Boolean,
    modifier: Modifier = Modifier,
    color: Color = LocalMonoColors.current.fg,
    barCount: Int = 3,
) {
    val animationsEnabled = LocalAnimationsEnabled.current
    val transition = rememberInfiniteTransition(label = "eqBars")
    val phase = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = androidx.compose.animation.core.RepeatMode.Restart,
        ),
        label = "eqPhase",
    )
    Canvas(modifier.size(width = 16.dp, height = 14.dp)) {
        val w = size.width
        val h = size.height
        val t = if (active && animationsEnabled) phase.value else 0f
        val gap = w / (barCount * 2f - 1f)
        val bw = gap
        val corner = androidx.compose.ui.geometry.CornerRadius(bw / 2f, bw / 2f)
        for (i in 0 until barCount) {
            // Each bar gets its own phase offset and speed so the group never looks mechanical.
            val p = if (active && animationsEnabled) {
                val shifted = (t + i * 0.27f) % 1f
                val wave = kotlin.math.sin(shifted * Math.PI).toFloat()
                val wave2 = kotlin.math.sin((shifted * 2f + 0.2f) * Math.PI).toFloat()
                0.30f + 0.45f * kotlin.math.abs(wave) + 0.25f * kotlin.math.abs(wave2)
            } else {
                0.34f + 0.12f * (i % 2)
            }
            val bh = (h * p.coerceIn(0.18f, 1f))
            val x = i * (bw + gap)
            drawRoundRect(
                color = color,
                topLeft = Offset(x, (h - bh) / 2f),
                size = Size(bw, bh),
                cornerRadius = corner,
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Buttons
// ---------------------------------------------------------------------------------------------

@Composable
fun MonoPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    progress: Float? = null,
    indeterminateProgress: Boolean = false,
    danger: Boolean = false,
    minHeight: Dp = MonoDimens.buttonHeight,
    contentDescription: String? = null,
) {
    val c = LocalMonoColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val baseColor = when {
        danger && enabled -> c.danger
        !enabled -> c.fg.copy(alpha = 0.12f)
        else -> c.fg
    }
    val bgColor by animateColorAsState(baseColor, MonoMotion.fastColor, label = "primaryBg")
    val textColor = when {
        !enabled -> c.fgTertiary
        danger -> c.onDanger
        else -> c.bg
    }
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.955f else 1f,
        animationSpec = if (pressed) MonoMotion.press else MonoMotion.pressPop,
        label = "primaryScale",
    )
    val pressDepth by animateFloatAsState(
        targetValue = if (pressed && enabled) 1f else 0f,
        animationSpec = MonoMotion.fast,
        label = "primaryPressDepth",
    )
    val shape = CircleShape
    Box(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(bgColor.copy(alpha = bgColor.alpha * (1f - 0.14f * pressDepth)))
            .heightIn(min = minHeight)
            .sizeIn(minWidth = 56.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClickLabel = contentDescription,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) {
                if (contentDescription != null) this.contentDescription = contentDescription
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = MonoDimens.spaceXL, vertical = MonoDimens.spaceM),
        ) {
            if (loading) {
                MonoActivityIndicator(color = textColor, size = MonoDimens.iconSmall)
                Spacer(Modifier.width(MonoDimens.spaceS))
            }
            Text(
                text = text,
                style = MonoType.button,
                color = textColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
        }
        if (progress != null || indeterminateProgress) {
            MonoLinearProgress(
                progress = progress,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp, vertical = 6.dp)
                    .height(3.dp),
                color = textColor.copy(alpha = 0.85f),
                trackColor = Color.Transparent,
                height = 3.dp,
            )
        }
    }
}

@Composable
fun MonoSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minHeight: Dp = MonoDimens.buttonHeight,
    strongBorder: Boolean = false,
    contentColor: Color? = null,
    loading: Boolean = false,
    contentDescription: String? = null,
) {
    val c = LocalMonoColors.current
    val isDangerTint = contentColor == c.danger
    val bgFill by animateColorAsState(
        targetValue = when {
            !enabled -> c.fg.copy(alpha = 0.04f)
            isDangerTint -> c.danger.copy(alpha = 0.12f)
            strongBorder -> c.tonalStrong
            else -> c.tonal
        },
        animationSpec = MonoMotion.fastColor,
        label = "secondaryBg",
    )
    val shape = CircleShape
    Box(
        modifier
            .sizeIn(minWidth = 52.dp)
            .heightIn(min = minHeight)
            .monoClickable(
                shape = shape,
                scaleOnPress = 0.96f,
                enabled = enabled,
                onClickLabel = contentDescription,
                onClick = onClick,
            )
            .background(bgFill, shape)
            .semantics(mergeDescendants = true) {
                if (contentDescription != null) this.contentDescription = contentDescription
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = MonoDimens.pageHorizontal, vertical = MonoDimens.spaceM),
        ) {
            if (loading) {
                MonoActivityIndicator(size = MonoDimens.iconSmall, color = contentColor ?: c.fg)
                Spacer(Modifier.width(MonoDimens.spaceS))
            }
            Text(
                text = text,
                style = MonoType.button,
                color = when {
                    !enabled -> c.fgTertiary
                    contentColor != null -> contentColor
                    else -> c.fg
                },
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
        }
    }
}

@Composable
fun MonoTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = LocalMonoColors.current.fg,
    contentDescription: String? = null,
) {
    val c = LocalMonoColors.current
    Box(
        modifier
            .heightIn(min = MonoDimens.iconButton)
            .sizeIn(minWidth = MonoDimens.iconButton)
            .monoClickable(
                shape = CircleShape,
                scaleOnPress = 0.94f,
                enabled = enabled,
                onClickLabel = contentDescription,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MonoType.label,
            color = if (enabled) color else c.fgTertiary,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

@Composable
fun MonoIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalMonoColors.current.fg,
    iconSize: Dp = MonoDimens.icon,
    size: Dp = MonoDimens.iconButton,
    filled: Boolean = false,
) {
    val c = LocalMonoColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val bgAlpha by animateFloatAsState(
        targetValue = when {
            !filled && !pressed -> 0f
            pressed -> 0.11f
            else -> 0.065f
        },
        animationSpec = MonoMotion.fast,
        label = "iconBtnHalo",
    )
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.86f else 1f,
        animationSpec = if (pressed) MonoMotion.pressIn else MonoMotion.pressPop,
        label = "iconBtnScale",
    )
    Box(
        modifier
            .size(size)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape)
            .background(c.fg.copy(alpha = bgAlpha))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClickLabel = contentDescription,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) tint else c.fgTertiary,
            modifier = Modifier.size(iconSize),
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Switch, segmented, slider
// ---------------------------------------------------------------------------------------------

@Composable
fun MonoSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
) {
    val c = LocalMonoColors.current
    val haptics = LocalHapticFeedback.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val spec: AnimationSpec<Float> = if (animationsEnabled) MonoMotion.move else MonoMotion.fast
    val fraction by animateFloatAsState(if (checked) 1f else 0f, spec, label = "switchFraction")
    val thumbPop = remember { Animatable(1f) }
    LaunchedEffect(checked, animationsEnabled) {
        if (animationsEnabled) {
            thumbPop.snapTo(0.78f)
            thumbPop.animateTo(1f, MonoMotion.pressPop)
        } else {
            thumbPop.snapTo(1f)
        }
    }
    Box(
        modifier
            .sizeIn(minWidth = 56.dp)
            .monoPlainClickable(enabled = enabled, role = Role.Switch) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCheckedChange(!checked)
            }
            .semantics {
                if (contentDescription != null) this.contentDescription = contentDescription
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(46.dp, 28.dp).graphicsLayer { alpha = if (enabled) 1f else 0.4f }) {
            val trackW = size.width
            val trackH = size.height
            val r = trackH / 2f
            drawRoundRect(
                color = lerp(c.track, c.fg, fraction),
                topLeft = Offset.Zero,
                size = Size(trackW, trackH),
                cornerRadius = CornerRadius(r, r),
            )
            val thumbR = 10.5.dp.toPx() * thumbPop.value
            val minCx = 3.5.dp.toPx() + 10.5.dp.toPx()
            val maxCx = trackW - minCx
            drawCircle(
                color = lerp(c.fg, c.bg, fraction),
                radius = thumbR,
                center = Offset(minCx + (maxCx - minCx) * fraction, trackH / 2f),
            )
        }
    }
}

@Composable
fun MonoSegmented(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabledOptions: List<Boolean> = options.map { true },
    compact: Boolean = false,
) {
    if (options.isEmpty()) return
    val c = LocalMonoColors.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val animationsEnabled = LocalAnimationsEnabled.current
    val shape = CircleShape
    Box(
        modifier
            .clip(shape)
            .background(c.track)
            .padding(4.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(if (compact) MonoDimens.iconButtonSmall else MonoDimens.iconButton)) {
            val count = options.size
            val segW = constraints.maxWidth.toFloat() / count.toFloat()
            val targetOffset = selectedIndex.coerceIn(0, count - 1) * segW
            val animOffset = remember { Animatable(targetOffset) }
            LaunchedEffect(targetOffset, segW, animationsEnabled) {
                if (!animationsEnabled) animOffset.snapTo(targetOffset)
                else animOffset.animateTo(
                    targetOffset,
                    androidx.compose.animation.core.spring(
                        dampingRatio = 0.82f,
                        stiffness = 420f,
                        visibilityThreshold = 0.5f,
                    ),
                )
            }
            Box(
                Modifier
                    .offset { IntOffset(animOffset.value.roundToInt(), 0) }
                    .width(with(density) { segW.toDp() })
                    .fillMaxHeight()
                    .padding(horizontal = 2.dp)
                    .clip(CircleShape)
                    .background(c.fg),
            )
            Row(Modifier.fillMaxSize()) {
                options.forEachIndexed { index, label ->
                    val isSel = index == selectedIndex
                    val itemEnabled = enabledOptions.getOrElse(index) { true }
                    val labelScale by animateFloatAsState(
                        targetValue = if (isSel) 1f else 0.95f,
                        animationSpec = if (animationsEnabled) MonoMotion.chipPop else MonoMotion.fast,
                        label = "segLabelScale",
                    )
                    val labelColor by animateColorAsState(
                        targetValue = when {
                            isSel -> c.bg
                            !itemEnabled -> c.fgTertiary
                            else -> c.fgSecondary
                        },
                        animationSpec = MonoMotion.fastColor,
                        label = "segLabelColor",
                    )
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .monoClickable(
                                shape = CircleShape,
                                enabled = itemEnabled,
                                scaleOnPress = 0.96f,
                                role = Role.Tab,
                                onClick = {
                                    if (!isSel) {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSelect(index)
                                    }
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = if (compact) MonoType.label else MonoType.button,
                            color = labelColor,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                            modifier = Modifier
                                .graphicsLayer { scaleX = labelScale; scaleY = labelScale }
                                .padding(horizontal = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun MonoSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Float = 0f,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val c = LocalMonoColors.current
    var dragging by remember { mutableStateOf(false) }

    fun quantize(raw: Float): Float {
        val clamped = raw.coerceIn(valueRange.start, valueRange.endInclusive)
        if (step <= 0f) return clamped
        val snapped = ((clamped - valueRange.start) / step).roundToInt() * step + valueRange.start
        return (snapped * 10000f).roundToInt() / 10000f
    }

    val fraction = ((value - valueRange.start) / (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-6f))
        .coerceIn(0f, 1f)
    val animationsEnabled = LocalAnimationsEnabled.current
    // Direct manipulation stays 1:1 with the finger; programmatic changes (step buttons, dialog,
    // reset) glide to the new value with the shared spring so the thumb never teleports.
    val shownFraction by animateFloatAsState(
        targetValue = fraction,
        animationSpec = if (dragging || !animationsEnabled) tween(durationMillis = 0) else MonoMotion.move,
        label = "sliderFraction",
    )
    val thumbScale by animateFloatAsState(
        targetValue = if (dragging) 1.22f else 1f,
        animationSpec = if (dragging) MonoMotion.press else MonoMotion.pressPop,
        label = "thumbScale",
    )
    val dragHalo by animateFloatAsState(
        targetValue = if (dragging && enabled) 1f else 0f,
        animationSpec = MonoMotion.fast,
        label = "sliderHalo",
    )

    Box(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = value.coerceIn(valueRange.start, valueRange.endInclusive),
                    range = valueRange,
                    steps = if (step > 0f) (((valueRange.endInclusive - valueRange.start) / step).roundToInt() - 1).coerceAtLeast(0) else 0,
                )
            }
            .pointerInput(enabled, valueRange, step) {
                if (!enabled) return@pointerInput
                val padPx = 12.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val w = size.width.toFloat().coerceAtLeast(2f * padPx + 1f)
                    fun xToVal(x: Float): Float {
                        val f = ((x - padPx) / (w - 2f * padPx)).coerceIn(0f, 1f)
                        val raw = valueRange.start + f * (valueRange.endInclusive - valueRange.start)
                        return quantize(raw)
                    }
                    down.consume()
                    dragging = true
                    onValueChange(xToVal(down.position.x))
                    val pid = down.id
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pid }
                        if (change == null || !change.pressed) {
                            change?.consume()
                            dragging = false
                            onValueChangeFinished?.invoke()
                            break
                        }
                        change.consume()
                        onValueChange(xToVal(change.position.x))
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cy = size.height / 2f
            val startX = 12.dp.toPx()
            val endX = size.width - startX
            val w = (endX - startX).coerceAtLeast(1f)
            drawLine(c.track, Offset(startX, cy), Offset(endX, cy), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            val activeX = startX + w * shownFraction
            drawLine(c.fg, Offset(startX, cy), Offset(activeX, cy), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            if (dragHalo > 0.004f) {
                drawCircle(c.fg.copy(alpha = 0.12f * dragHalo), radius = 18.dp.toPx() * thumbScale, center = Offset(activeX, cy))
            }
            drawCircle(c.bg, radius = 11.dp.toPx() * thumbScale, center = Offset(activeX, cy))
            drawCircle(
                color = if (enabled) c.fg else c.fgTertiary,
                radius = 7.2.dp.toPx() * thumbScale,
                center = Offset(activeX, cy),
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Numeric control row & dialogs & inputs
// ---------------------------------------------------------------------------------------------

@Composable
fun MonoNumericControlRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    decimals: Int = 2,
    onInfo: (() -> Unit)? = null,
    contentAlpha: Float = 1f,
    preview: (@Composable () -> Unit)? = null,
) {
    val c = LocalMonoColors.current
    val haptics = LocalHapticFeedback.current
    var showInputDialog by remember { mutableStateOf(false) }
    // Brief flash on the value pill whenever the readout changes, so +/− and dialog edits register.
    val valueFlash = remember { Animatable(0f) }
    LaunchedEffect(valueText) {
        valueFlash.snapTo(1f)
        valueFlash.animateTo(0f, tween(durationMillis = 380, easing = MonoEasing.emphasizedDecel))
    }

    Column(modifier.fillMaxWidth().graphicsLayer { alpha = contentAlpha }.padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MonoType.bodyMedium, color = c.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (onInfo != null) {
                    Spacer(Modifier.width(2.dp))
                    MonoIconButton(
                        MonoIcons.Info,
                        "查看 $label 说明",
                        onInfo,
                        tint = c.fgTertiary,
                        iconSize = MonoDimens.iconSmall,
                        size = MonoDimens.iconButtonSmall,
                    )
                }
            }
            Box(
                Modifier
                    .heightIn(min = MonoDimens.controlCompact)
                    .widthIn(min = 64.dp)
                    .clip(CircleShape)
                    .background(c.tonal)
                    .drawBehind {
                        val f = valueFlash.value
                        if (f > 0.004f) drawCircle(c.fg.copy(alpha = 0.08f * f), radius = size.maxDimension)
                    }
                    .monoPlainClickable(enabled = enabled, onClickLabel = "输入数值") { showInputDialog = true }
                    .padding(horizontal = MonoDimens.spaceM, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(valueText, style = MonoType.monoValue, color = c.fg, maxLines = 1, softWrap = false)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            MonoIconButton(
                icon = MonoIcons.Minus,
                contentDescription = "$label 减少",
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    val next = (value - step).coerceIn(valueRange.start, valueRange.endInclusive)
                    val clean = if (decimals <= 0) next.roundToInt().toFloat() else (next * 10000f).roundToInt() / 10000f
                    onValueChange(clean)
                },
                enabled = enabled && value > valueRange.start + 1e-6f,
                tint = c.fg,
                iconSize = MonoDimens.icon,
                size = MonoDimens.iconButton,
            )
            MonoSlider(
                value = value,
                onValueChange = onValueChange,
                valueRange = valueRange,
                step = step,
                modifier = Modifier.weight(1f),
                enabled = enabled,
            )
            MonoIconButton(
                icon = MonoIcons.Plus,
                contentDescription = "$label 增加",
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    val next = (value + step).coerceIn(valueRange.start, valueRange.endInclusive)
                    val clean = if (decimals <= 0) next.roundToInt().toFloat() else (next * 10000f).roundToInt() / 10000f
                    onValueChange(clean)
                },
                enabled = enabled && value < valueRange.endInclusive - 1e-6f,
                tint = c.fg,
                iconSize = MonoDimens.icon,
                size = MonoDimens.iconButton,
            )
        }
        if (preview != null) {
            preview()
        }
    }

    if (showInputDialog) {
        MonoNumberInputDialog(
            title = label,
            initialValue = value,
            valueRange = valueRange.start.toDouble()..valueRange.endInclusive.toDouble(),
            isInteger = decimals <= 0,
        onConfirm = { v -> onValueChange(v.toFloat()); showInputDialog = false },
        onDismiss = { showInputDialog = false },
        decimals = decimals,
    )
    }
}

@Composable
fun MonoNumberInputDialog(
    title: String,
    initialValue: Number,
    valueRange: ClosedFloatingPointRange<Double>,
    isInteger: Boolean,
    onConfirm: (Double) -> Unit,
    onDismiss: () -> Unit,
    decimals: Int = -1,
) {
    val c = LocalMonoColors.current
    val initialText = when {
        isInteger -> initialValue.toDouble().roundToInt().toLong().toString()
        decimals >= 0 -> String.format(java.util.Locale.US, "%.${decimals}f", initialValue.toDouble())
        else -> initialValue.toString()
    }
    var text by remember { mutableStateOf(initialText) }
    var invalid by remember { mutableStateOf(false) }
    fun submit() {
        val parsed = text.toDoubleOrNull()
        if (parsed != null && parsed in valueRange.start..valueRange.endInclusive && (!isInteger || parsed == floor(parsed))) {
            onConfirm(parsed)
        } else invalid = true
    }

    MonoDialogShell(title = title, onDismiss = onDismiss) {
        BasicTextField(
            value = text,
            onValueChange = { raw ->
                val filtered = raw.filter { it.isDigit() || it == '.' || it == '-' }
                if (filtered.count { it == '.' } <= 1 && filtered.indexOf('-').let { idx -> idx <= 0 }) {
                    text = filtered
                    invalid = false
                }
            },
            singleLine = true,
            textStyle = MonoType.monoTitle.copy(color = c.fg),
            cursorBrush = SolidColor(c.fg),
            keyboardOptions = KeyboardOptions(keyboardType = if (isInteger) KeyboardType.Number else KeyboardType.Decimal),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            decorationBox = { inner ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(MonoDimens.radiusControl))
                        .background(if (invalid) c.danger.copy(alpha = 0.12f) else c.surfacePressed)
                        .padding(horizontal = MonoDimens.pageHorizontal, vertical = MonoDimens.spaceL),
                ) { inner() }
            },
        )
        Spacer(Modifier.height(8.dp))
        val rangeLabel = if (isInteger) {
            "${valueRange.start.toLong()} – ${valueRange.endInclusive.toLong()}"
        } else {
            "${valueRange.start} – ${valueRange.endInclusive}"
        }
        Text(
            text = if (invalid) "请输入 $rangeLabel 范围内的数值" else rangeLabel,
            style = MonoType.meta,
            color = if (invalid) c.danger else c.fgSecondary,
        )
        if (valueRange.start < 0) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                MonoTextButton(
                    text = if (text.trim().startsWith("-")) "符号 + / −" else "符号 − / +",
                    onClick = { text = if (text.startsWith("-")) text.drop(1) else "-$text" },
                    color = c.fgSecondary,
                )
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            MonoSecondaryButton("取消", onDismiss, Modifier.weight(1f))
            MonoPrimaryButton("确定", ::submit, Modifier.weight(1f))
        }
    }
}

@Composable
fun MonoLongInputDialog(
    title: String,
    initialValue: Long,
    min: Long,
    max: Long,
    onConfirm: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalMonoColors.current
    var text by remember { mutableStateOf(initialValue.toString()) }
    var invalid by remember { mutableStateOf(false) }
    fun submit() {
        val v = text.toLongOrNull()
        if (v != null && v in min..max) onConfirm(v) else invalid = true
    }
    MonoDialogShell(title = title, onDismiss = onDismiss) {
        BasicTextField(
            value = text,
            onValueChange = { raw ->
                val f = raw.filter { it.isDigit() }
                if (f.length <= 12) {
                    text = f
                    invalid = false
                }
            },
            singleLine = true,
            textStyle = MonoType.monoTitle.copy(color = c.fg),
            cursorBrush = SolidColor(c.fg),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            decorationBox = { inner ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(MonoDimens.radiusControl))
                        .background(if (invalid) c.danger.copy(alpha = 0.12f) else c.surfacePressed)
                        .padding(horizontal = MonoDimens.pageHorizontal, vertical = MonoDimens.spaceL),
                ) { inner() }
            },
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (invalid) "请输入 $min – $max 之间的整数" else "$min – $max",
            style = MonoType.meta,
            color = if (invalid) c.danger else c.fgSecondary,
        )
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            MonoSecondaryButton("取消", onDismiss, Modifier.weight(1f))
            MonoPrimaryButton("确定", ::submit, Modifier.weight(1f))
        }
    }
}

@Composable
fun MonoUnderlineField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    label: String? = null,
    minLines: Int = 1,
    maxLines: Int = 4,
    singleLine: Boolean = false,
    enabled: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    val c = LocalMonoColors.current
    var focused by remember { mutableStateOf(false) }
    val focusLine by animateFloatAsState(
        targetValue = if (focused) 1f else 0f,
        animationSpec = MonoMotion.liquid,
        label = "fieldFocusLine",
    )
    val lineColor by animateColorAsState(if (focused) c.fg else c.hairline, MonoMotion.fastColor, label = "fieldLine")

    Column(modifier.fillMaxWidth()) {
        if (label != null) {
            Text(label, style = MonoType.label, color = c.fgSecondary)
            Spacer(Modifier.height(MonoDimens.spaceXS))
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused },
            enabled = enabled,
            textStyle = MonoType.body.copy(color = c.fg),
            cursorBrush = SolidColor(c.fg),
            minLines = minLines,
            maxLines = maxLines,
            singleLine = singleLine,
            keyboardOptions = keyboardOptions,
            decorationBox = { inner ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp)
                        .heightIn(min = 30.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) {
                        Text(
                            placeholder,
                            style = MonoType.body,
                            color = c.fgTertiary,
                            maxLines = minLines.coerceAtMost(2),
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
            },
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(2.dp)
                .clip(CircleShape)
                .background(c.hairline)
                .drawBehind {
                    if (focusLine > 0.005f) {
                        val w = size.width * focusLine
                        drawLine(
                            c.fg,
                            Offset(0f, size.height / 2f),
                            Offset(w, size.height / 2f),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                },
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Rows, section headers, top bars, dialogs, menus
// ---------------------------------------------------------------------------------------------

@Composable
fun MonoSettingRow(
    label: String,
    value: String? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    showChevron: Boolean = false,
    labelColor: Color = LocalMonoColors.current.fg,
    hairline: Boolean = false,
) {
    val c = LocalMonoColors.current
    val rowShape = RoundedCornerShape(MonoDimens.radiusControl)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(rowShape)
            .heightIn(min = MonoDimens.rowHeight)
            .then(
                if (onClick != null) Modifier.monoClickable(shape = rowShape, pressOverlay = true, scaleOnPress = 0.99f, onClick = onClick)
                else Modifier,
            )
            .then(if (hairline) Modifier.monoBottomBorder(c.hairline) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MonoType.bodyMedium,
            color = labelColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (value != null) {
            Text(
                text = value,
                style = MonoType.label,
                color = c.fgSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
        if (trailing != null) {
            Spacer(Modifier.width(6.dp))
            trailing()
        }
        if (showChevron) {
            Spacer(Modifier.width(2.dp))
            Icon(MonoIcons.ChevronRight, contentDescription = null, tint = c.fgTertiary, modifier = Modifier.size(MonoDimens.iconSmall))
        }
    }
}

@Composable
fun MonoSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = LocalMonoColors.current
    Row(
        modifier = modifier.fillMaxWidth().padding(top = MonoDimens.sectionTop, bottom = MonoDimens.sectionBottom),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MonoType.label, color = c.fgSecondary, modifier = Modifier.weight(1f), maxLines = 1)
        if (trailing != null) trailing()
    }
}

@Composable
fun MonoTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    large: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = LocalMonoColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(MonoDimens.topBarHeight)
            .padding(
                start = if (onBack != null) MonoDimens.spaceS else MonoDimens.pageHorizontal,
                end = if (actions != null) MonoDimens.spaceM else MonoDimens.pageHorizontal,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            MonoIconButton(MonoIcons.ChevronLeft, "返回", onBack)
            Spacer(Modifier.width(MonoDimens.spaceXS))
        }
        Text(
            text = title,
            style = if (large) MonoType.title else MonoType.headline,
            color = c.fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (actions != null) {
            Row(verticalAlignment = Alignment.CenterVertically) { actions() }
        }
    }
}

@Composable
fun MonoDialogShell(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalMonoColors.current
    val shape = RoundedCornerShape(MonoDimens.radiusSheet)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .padding(horizontal = MonoDimens.pageHorizontal)
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .shadow(18.dp, shape, clip = false)
                    .clip(shape)
                    .background(c.surface)
                    .padding(MonoDimens.spaceXL),
            ) {
                Text(title, style = MonoType.headline, color = c.fg)
                Spacer(Modifier.height(MonoDimens.spaceL))
                content()
            }
        }
    }
}

@Composable
fun MonoConfirmDialog(
    title: String,
    message: String? = null,
    confirmText: String = "确认",
    dismissText: String = "取消",
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    MonoDialogShell(title = title, onDismiss = onDismiss) {
        if (!message.isNullOrBlank()) {
            Text(message, style = MonoType.body, color = LocalMonoColors.current.fgSecondary)
            Spacer(Modifier.height(20.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(MonoDimens.spaceM), modifier = Modifier.fillMaxWidth()) {
            MonoSecondaryButton(dismissText, onDismiss, Modifier.weight(1f))
            MonoPrimaryButton(
                text = confirmText,
                onClick = { onDismiss(); onConfirm() },
                modifier = Modifier.weight(1f),
                danger = destructive,
            )
        }
    }
}

@Composable
fun MonoDropdownMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    items: List<Triple<String, Boolean, () -> Unit>>,
) {
    val c = LocalMonoColors.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        shape = RoundedCornerShape(MonoDimens.radiusControl),
        border = null,
        tonalElevation = 0.dp,
        shadowElevation = 12.dp,
    ) {
        items.forEach { (label, enabled, action) ->
            DropdownMenuItem(
                text = { Text(label, style = MonoType.label, maxLines = 1, softWrap = false) },
                enabled = enabled,
                onClick = { onDismiss(); action() },
                colors = MenuDefaults.itemColors(
                    textColor = c.fg,
                    disabledTextColor = c.fgTertiary,
                ),
            )
        }
    }
}
