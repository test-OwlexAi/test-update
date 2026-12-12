package com.owlex.ai.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

/** Light, dark, or whatever the system uses. Saved in [com.owlex.ai.Settings]. */
enum class ThemeMode { System, Light, Dark }

/**
 * Provides the Owlex palette for [dark] and maps it onto Material, so stock widgets
 * (menus, dialogs) match.
 */
@Composable
fun OwlexTheme(dark: Boolean, content: @Composable () -> Unit) {
    val palette = if (dark) DarkPalette else LightPalette
    val base = if (dark) darkColorScheme() else lightColorScheme()
    CompositionLocalProvider(LocalOwlexPalette provides palette) {
        MaterialTheme(
            colorScheme = base.copy(
                primary = palette.primary,
                onPrimary = palette.onPrimary,
                background = palette.background,
                onBackground = palette.textPrimary,
                surface = palette.surface,
                onSurface = palette.textPrimary,
                surfaceContainer = palette.surface,
                surfaceContainerLow = palette.background,
                surfaceContainerHigh = palette.menu,
                surfaceContainerHighest = palette.fill,
                onSurfaceVariant = palette.textSecondary,
                outline = palette.border,
                error = OwlexColors.Error
            ),
            typography = AppTypography,
            content = content
        )
    }
}

/** Material's text styles, all in the app's Comic font, so stock widgets use it too. */
private val AppTypography: Typography = Typography().let { t ->
    fun TextStyle.comic() = copy(fontFamily = OwlexType.Family)
    Typography(
        displayLarge = t.displayLarge.comic(), displayMedium = t.displayMedium.comic(), displaySmall = t.displaySmall.comic(),
        headlineLarge = t.headlineLarge.comic(), headlineMedium = t.headlineMedium.comic(), headlineSmall = t.headlineSmall.comic(),
        titleLarge = t.titleLarge.comic(), titleMedium = t.titleMedium.comic(), titleSmall = t.titleSmall.comic(),
        bodyLarge = t.bodyLarge.comic(), bodyMedium = t.bodyMedium.comic(), bodySmall = t.bodySmall.comic(),
        labelLarge = t.labelLarge.comic(), labelMedium = t.labelMedium.comic(), labelSmall = t.labelSmall.comic()
    )
}
