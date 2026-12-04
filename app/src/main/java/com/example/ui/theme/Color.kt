package com.example.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** Material accent and surface roles resolved once per selected preset. */
@Immutable
data class TonalThemeColors(
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondary: Color,
    val onSecondary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val tertiary: Color,
    val onTertiary: Color,
    val tertiaryContainer: Color,
    val onTertiaryContainer: Color,
    val background: Color,
    val onBackground: Color,
    val surface: Color,
    val onSurface: Color,
    val surfaceVariant: Color,
    val onSurfaceVariant: Color,
    val surfaceContainerLowest: Color,
    val surfaceContainerLow: Color,
    val surfaceContainer: Color,
    val surfaceContainerHigh: Color,
    val surfaceContainerHighest: Color,
    val surfaceDim: Color,
    val surfaceBright: Color,
    val outline: Color,
    val outlineVariant: Color
)

@Immutable
data class PresetGlassPalette(val primary: Color, val secondary: Color)

@Immutable
data class AppThemeColors(
    val isDark: Boolean,
    val isAmoled: Boolean = false,
    val screenBackground: Brush,
    val scaffoldBackground: Color,
    val cardBackground: Color,
    val cardBackgroundElevated: Color,
    val cardBorder: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val primaryAccent: Color,
    val secondaryAccent: Color,
    val bottomBarBackground: Color,
    val bottomBarIndicator: Color,
    val bottomBarSelectedIcon: Color,
    val bottomBarUnselectedIcon: Color,
    val miniPlayerBackground: Brush,
    val miniPlayerBorder: Color,
    val inputBackground: Color,
    val chipBackground: Color,
    val chipBorder: Color,
    val dividerColor: Color,
    val dynamicGlassEnabled: Boolean = true,
    val dynamicAlbumGlow: Boolean = true,
    val adaptAlbumArtAccent: Boolean = false,
    val highContrastTypography: Boolean = false,
    val neutralSurfaces: Boolean = false,
    val settingsSurface: Boolean = false,
    val tonalPalette: TonalThemeColors? = null,
    val glassPalette: PresetGlassPalette? = null,
    val presetGradient: PresetAccentGradient? = null,
    val brandingGradient: PresetAccentGradient? = null,
    val usesDefaultInsetGlass: Boolean = false,
    internal val albumArtAccentApplied: Boolean = false
) {
    // Copies that explicitly edit an accent must not inherit another palette's roles.
    val accentRoles: TonalThemeColors?
        get() = tonalPalette?.takeIf { it.primary == primaryAccent && it.secondary == secondaryAccent }

    internal val accentStops: PresetAccentGradient by lazy {
        activePresetGradient ?: PresetAccentGradient(primaryAccent, secondaryAccent)
    }

    val heroGradient: Brush
        get() = accentBrush()

    val onPrimaryAccent: Color
        get() = accentRoles?.onPrimary ?: contrastingContentColor(primaryAccent)

    val onSecondaryAccent: Color
        get() = accentRoles?.onSecondary ?: contrastingContentColor(secondaryAccent)

    val bottomSheetBackground: Color
        get() = if (isAmoled) Color.Black else if (isDark) cardBackground else scaffoldBackground
}

/**
 * Universal contrast calculator returning deep contrast text/icon color
 * against the supplied opaque surface using actual relative luminance.
 */
fun contrastingContentColor(background: Color): Color {
    val dark = Color(0xFF0A0A0A)
    val luminance = background.luminance()
    val darkContrast = (luminance + 0.05f) / (dark.luminance() + 0.05f)
    val lightContrast = 1.05f / (luminance + 0.05f)
    return if (darkContrast >= lightContrast) dark else Color.White
}

// Defaults use exactly the same resolver as saved presets and their previews.
val DarkAppColors = resolveAppThemeColors(true, com.example.data.local.ThemePresets.default(true).toCustomThemeState())
val LightAppColors = resolveAppThemeColors(false, com.example.data.local.ThemePresets.default(false).toCustomThemeState())

val LocalAppColors = compositionLocalOf { DarkAppColors }

// Base static constants for themes & non-composable scopes
val StaticDarkBackground = Color(0xFF070F1E)
val StaticDarkSurface = Color(0xFF0D182A)
val StaticDarkCard = Color(0xFF132238)
val StaticDarkBorder = Color(0xFF1E3554)
val StaticTextPrimary = Color(0xFFF0F9FF)

// Dynamic Composable Color Accessors
val TextPrimary: Color
    @Composable
    get() = LocalAppColors.current.textPrimary

val TextSecondary: Color
    @Composable
    get() = LocalAppColors.current.textSecondary

val TextMuted: Color
    @Composable
    get() = LocalAppColors.current.textMuted

val XtremeBackground: Color
    @Composable
    get() = LocalAppColors.current.scaffoldBackground

val XtremeSurface: Color
    @Composable
    get() = LocalAppColors.current.cardBackground

val XtremeCard: Color
    @Composable
    get() = LocalAppColors.current.cardBackground

val XtremeCardElevated: Color
    @Composable
    get() = LocalAppColors.current.cardBackgroundElevated

val XtremeBorder: Color
    @Composable
    get() = LocalAppColors.current.cardBorder

val XtremeBorderGlow: Color
    @Composable
    get() = LocalAppColors.current.primaryAccent.copy(alpha = if (LocalAppColors.current.isDark) 0.40f else 0.25f)

// Signature Accent Tones - Dynamically adapt to active theme preset & custom colors
val XtremeLightBlue: Color
    @Composable
    get() = LocalAppColors.current.primaryAccent

val XtremeCyan: Color
    @Composable
    get() = LocalAppColors.current.secondaryAccent

val XtremeDeepBlue: Color
    @Composable
    get() = LocalAppColors.current.primaryAccent

val XtremeIce: Color
    @Composable
    get() = LocalAppColors.current.primaryAccent.copy(alpha = 0.25f)

val XtremeGreen: Color
    @Composable
    get() = LocalAppColors.current.primaryAccent

val XtremePurple: Color
    @Composable
    get() = LocalAppColors.current.secondaryAccent

val XtremeRose: Color
    @Composable
    get() = Color(0xFFF43F5E)

val SliderTrackColor: Color
    @Composable
    get() = if (LocalAppColors.current.isDark) Color(0xFF1C3454) else Color(0xFFCBD5E1)

val SliderThumbColor: Color
    @Composable
    get() = LocalAppColors.current.primaryAccent

val SliderBufferedColor: Color
    @Composable
    get() = LocalAppColors.current.primaryAccent.copy(alpha = 0.4f)

// Eye-catching Signature Gradients matching the theme
object XtremeGradients {
    val LogoGradient: Brush
        @Composable
        get() = Brush.linearGradient(
            colors = listOf(
                LocalAppColors.current.secondaryAccent,
                LocalAppColors.current.primaryAccent,
                LocalAppColors.current.primaryAccent
            )
        )

    val LightBlueGradient: Brush
        @Composable
        get() = LocalAppColors.current.accentBrush()

    val ScreenBackground: Brush
        @Composable
        get() = LocalAppColors.current.screenBackground

    val PlayerAmbient: Brush
        @Composable
        get() = if (LocalAppColors.current.isDark) {
            Brush.verticalGradient(
                colors = listOf(
                    LocalAppColors.current.cardBackgroundElevated,
                    LocalAppColors.current.cardBackground,
                    LocalAppColors.current.scaffoldBackground
                )
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    LocalAppColors.current.primaryAccent.copy(alpha = 0.12f),
                    LocalAppColors.current.scaffoldBackground,
                    Color.White
                )
            )
        }

    val CardGradient: Brush
        @Composable
        get() = if (LocalAppColors.current.isDark) {
            Brush.linearGradient(
                colors = listOf(
                    LocalAppColors.current.cardBackgroundElevated,
                    LocalAppColors.current.cardBackground
                )
            )
        } else {
            Brush.linearGradient(
                colors = listOf(
                    Color(0xFFFFFFFF),
                    LocalAppColors.current.scaffoldBackground
                )
            )
        }

    val ButtonGradient: Brush
        @Composable
        get() = LocalAppColors.current.accentBrush()

    val ChipGradient: Brush
        @Composable
        get() = if (LocalAppColors.current.isDark) {
            Brush.linearGradient(
                colors = listOf(
                    LocalAppColors.current.cardBackgroundElevated,
                    LocalAppColors.current.cardBackground
                )
            )
        } else {
            Brush.linearGradient(
                colors = listOf(
                    LocalAppColors.current.chipBackground,
                    LocalAppColors.current.scaffoldBackground
                )
            )
        }
}

// =========================================================================
// LIQUID GLASS COLOR SYSTEM
// =========================================================================

object LiquidGlassColors {
    // 1. Oceanic Abyssal Void & Luminous Azure Glass
    val OceanicCanvas = Color(0xFF030712)
    val OceanicCard = Color(0xFF0B1220)
    val OceanicCardElevated = Color(0xFF132035)
    val OceanicBorder = Color(0xFF1E3557)
    val OceanicAccentPrimary = Color(0xFF00D2FF)
    val OceanicAccentSecondary = Color(0xFF3B82F6)

    // 2. Midnight Nebula Glass & Radiant Amethyst
    val NebulaCanvas = Color(0xFF070414)
    val NebulaCard = Color(0xFF120A28)
    val NebulaCardElevated = Color(0xFF1F1240)
    val NebulaBorder = Color(0xFF381F66)
    val NebulaAccentPrimary = Color(0xFFA855F7)
    val NebulaAccentSecondary = Color(0xFFEC4899)

    // 3. Cyberpunk Matrix & Acid Lime Glass
    val MatrixCanvas = Color(0xFF020C06)
    val MatrixCard = Color(0xFF081C10)
    val MatrixCardElevated = Color(0xFF0F2E1B)
    val MatrixBorder = Color(0xFF1B4E2F)
    val MatrixAccentPrimary = Color(0xFF10B981)
    val MatrixAccentSecondary = Color(0xFF84CC16)

    // 4. Solar Flare & Volcanic Amber Glow
    val SolarCanvas = Color(0xFF0E0502)
    val SolarCard = Color(0xFF1D0D07)
    val SolarCardElevated = Color(0xFF2E160C)
    val SolarBorder = Color(0xFF4F2314)
    val SolarAccentPrimary = Color(0xFFF97316)
    val SolarAccentSecondary = Color(0xFFFBBF24)

    // 5. Glacier Frost Crystal (Light Glass)
    val GlacierCanvas = Color(0xFFF5F9FF)
    val GlacierCard = Color(0xFFFFFFFF)
    val GlacierCardElevated = Color(0xFFE8F1FC)
    val GlacierBorder = Color(0xFFBFD7F5)
    val GlacierAccentPrimary = Color(0xFF0284C7)
    val GlacierAccentSecondary = Color(0xFF06B6D4)

    // 6. Sakura Quartz Crystal (Light Glass)
    val SakuraCanvas = Color(0xFFFFF6F8)
    val SakuraCard = Color(0xFFFFFFFF)
    val SakuraCardElevated = Color(0xFFFDE8ED)
    val SakuraBorder = Color(0xFFFBC4CF)
    val SakuraAccentPrimary = Color(0xFFE11D48)
    val SakuraAccentSecondary = Color(0xFFF43F5E)

    // Translucent Liquid Glass Overlays & Highlights
    val GlassSpecularHighlightDark = Color(0x66FFFFFF) // rgba(255, 255, 255, 0.40)
    val GlassSpecularBorderDark = Color(0x14FFFFFF)    // rgba(255, 255, 255, 0.08)
    val GlassSpecularHighlightLight = Color(0xCCFFFFFF) // rgba(255, 255, 255, 0.80)
    val GlassSpecularBorderLight = Color(0x26000000)   // rgba(0, 0, 0, 0.15)
}

