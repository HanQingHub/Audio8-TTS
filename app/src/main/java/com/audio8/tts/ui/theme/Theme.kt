package com.audio8.tts.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.audio8.tts.ui.ThemeMode

private fun monoDarkScheme(c: MonoColors): ColorScheme = darkColorScheme(
    primary = c.fg,
    onPrimary = c.bg,
    primaryContainer = c.surfacePressed,
    onPrimaryContainer = c.fg,
    secondary = c.fgSecondary,
    onSecondary = c.bg,
    secondaryContainer = c.surface,
    onSecondaryContainer = c.fg,
    tertiary = c.fg,
    onTertiary = c.bg,
    tertiaryContainer = c.surface,
    onTertiaryContainer = c.fg,
    background = c.bg,
    onBackground = c.fg,
    surface = c.surface,
    onSurface = c.fg,
    surfaceVariant = c.surface,
    onSurfaceVariant = c.fgSecondary,
    surfaceTint = Color.Transparent,
    inverseSurface = c.fg,
    inverseOnSurface = c.bg,
    error = c.danger,
    onError = c.onDanger,
    errorContainer = c.surface,
    onErrorContainer = c.danger,
    outline = c.hairline,
    outlineVariant = c.hairline,
    scrim = c.scrim,
    surfaceBright = c.surfacePressed,
    surfaceDim = c.bg,
    surfaceContainer = c.surface,
    surfaceContainerHigh = c.surfacePressed,
    surfaceContainerHighest = c.surfacePressed,
    surfaceContainerLow = c.surface,
    surfaceContainerLowest = c.bg,
)

private fun monoLightScheme(c: MonoColors): ColorScheme = lightColorScheme(
    primary = c.fg,
    onPrimary = c.bg,
    primaryContainer = c.surfacePressed,
    onPrimaryContainer = c.fg,
    secondary = c.fgSecondary,
    onSecondary = c.bg,
    secondaryContainer = c.surface,
    onSecondaryContainer = c.fg,
    tertiary = c.fg,
    onTertiary = c.bg,
    tertiaryContainer = c.surface,
    onTertiaryContainer = c.fg,
    background = c.bg,
    onBackground = c.fg,
    surface = c.surface,
    onSurface = c.fg,
    surfaceVariant = c.surface,
    onSurfaceVariant = c.fgSecondary,
    surfaceTint = Color.Transparent,
    inverseSurface = c.fg,
    inverseOnSurface = c.bg,
    error = c.danger,
    onError = c.onDanger,
    errorContainer = c.surface,
    onErrorContainer = c.danger,
    outline = c.hairline,
    outlineVariant = c.hairline,
    scrim = c.scrim,
    surfaceBright = c.bg,
    surfaceDim = c.surface,
    surfaceContainer = c.surface,
    surfaceContainerHigh = c.surfacePressed,
    surfaceContainerHighest = c.surfacePressed,
    surfaceContainerLow = c.surface,
    surfaceContainerLowest = c.bg,
)

private val MonoMaterialTypography = Typography(
    displayLarge = MonoType.monoDisplay,
    displayMedium = MonoType.monoTitle,
    displaySmall = MonoType.title,
    headlineLarge = MonoType.title,
    headlineMedium = MonoType.headline,
    headlineSmall = MonoType.headline,
    titleLarge = MonoType.headline,
    titleMedium = MonoType.bodyMedium,
    titleSmall = MonoType.label,
    bodyLarge = MonoType.body,
    bodyMedium = MonoType.body,
    bodySmall = MonoType.meta,
    labelLarge = MonoType.button,
    labelMedium = MonoType.label,
    labelSmall = MonoType.meta,
)

private val MonoShapes = Shapes(
    extraSmall = RoundedCornerShape(MonoDimens.radiusSmall),
    small = RoundedCornerShape(MonoDimens.radiusControl),
    medium = RoundedCornerShape(MonoDimens.radiusControl),
    large = RoundedCornerShape(MonoDimens.radiusCard),
    extraLarge = RoundedCornerShape(MonoDimens.radiusSheet),
)

@Composable
fun MonoTheme(themeMode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val colors = if (dark) DarkMonoColors else LightMonoColors
    val animationsEnabled = rememberAnimationsEnabled()
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
                window.isStatusBarContrastEnforced = false
            }
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        }
    }
    CompositionLocalProvider(
        LocalMonoColors provides colors,
        LocalAnimationsEnabled provides animationsEnabled,
    ) {
        MaterialTheme(
            colorScheme = if (dark) monoDarkScheme(colors) else monoLightScheme(colors),
            typography = MonoMaterialTypography,
            shapes = MonoShapes,
            content = content,
        )
    }
}

@Composable
fun Audio8Theme(themeMode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) =
    MonoTheme(themeMode, content)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
