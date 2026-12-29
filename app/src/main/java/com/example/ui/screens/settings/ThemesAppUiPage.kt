package com.example.ui.screens.settings

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.InvertColors
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.AppThemeMode
import com.example.data.local.OtherSettingsPreferences
import com.example.data.local.PlayerEffect
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.liquidGlassCard
import com.example.ui.theme.liquidGlassSwitchColors
import com.example.ui.theme.bouncyClickable
import com.example.ui.theme.contrastingContentColor
import com.example.ui.theme.accentBrush
import com.example.ui.theme.activePresetGradient
import com.example.ui.theme.brandGradient
import com.example.ui.theme.rememberAccentLabel
import com.example.ui.theme.onAccentIconGradient
import com.example.ui.theme.onAccentGradient

private enum class ThemeSettingsPage { OVERVIEW, PRESETS, CUSTOM }

@Composable
fun ThemesAppUiPage(
    isDarkMode: Boolean,
    themeMode: AppThemeMode,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    customThemeState: com.example.data.local.CustomThemeState? = null,
    onUpdateCustomThemeState: (com.example.data.local.CustomThemeState) -> Unit = {},
    onApplyPreset: (com.example.data.local.AppThemePreset) -> Unit = {},
    isDynamicGlassEnabled: Boolean = true,
    onToggleDynamicGlass: (Boolean) -> Unit = {},
    liquidGlassProfile: com.example.performance.LiquidGlassProfileSetting = com.example.performance.LiquidGlassProfileSetting.AUTO,
    onSelectLiquidGlassProfile: (com.example.performance.LiquidGlassProfileSetting) -> Unit = {},
    appFontStyle: com.example.ui.theme.AppFontStyle = com.example.ui.theme.AppFontStyle.SYSTEM,
    onSelectAppFontStyle: (com.example.ui.theme.AppFontStyle) -> Unit = {},
    modifier: Modifier = Modifier,
    onNestedPageChanged: (String?, String?, (() -> Boolean)?) -> Unit = { _, _, _ -> }
) {
    var page by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(ThemeSettingsPage.OVERVIEW) }
    val stateHolder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val currentNavigationCallback by androidx.compose.runtime.rememberUpdatedState(onNestedPageChanged)
    val context = androidx.compose.ui.platform.LocalContext.current
    val state = customThemeState ?: remember { com.example.data.local.ThemePreferences.getCustomThemeState(context) }
    androidx.compose.runtime.LaunchedEffect(page) {
        when (page) {
            ThemeSettingsPage.OVERVIEW -> currentNavigationCallback(null, null, null)
            ThemeSettingsPage.PRESETS -> currentNavigationCallback("Theme presets", "Choose your colour palette") {
                page = ThemeSettingsPage.OVERVIEW; true
            }
            ThemeSettingsPage.CUSTOM -> currentNavigationCallback("Custom Theme Colors", "Accent, canvas & card colours") {
                page = ThemeSettingsPage.OVERVIEW; true
            }
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { currentNavigationCallback(null, null, null) }
    }
    androidx.compose.animation.AnimatedContent(
        targetState = page,
        transitionSpec = {
            val direction = if (targetState == ThemeSettingsPage.OVERVIEW) -1 else 1
            (androidx.compose.animation.slideInHorizontally(
                animationSpec = androidx.compose.animation.core.tween(220, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                initialOffsetX = { (it * 0.12f * direction).toInt() }) +
                androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200)))
                .togetherWith(androidx.compose.animation.slideOutHorizontally(
                    animationSpec = androidx.compose.animation.core.tween(180, easing = androidx.compose.animation.core.FastOutLinearInEasing),
                    targetOffsetX = { (-it * 0.08f * direction).toInt() }) +
                    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160)))
        }, modifier = modifier.fillMaxSize(), label = "ThemeSettingsPage"
    ) { destination ->
        stateHolder.SaveableStateProvider(destination.name) {
            when (destination) {
                ThemeSettingsPage.OVERVIEW -> ThemesAppUiOverview(
                    isDarkMode, themeMode, onSelectThemeMode,
                    state, onUpdateCustomThemeState, onApplyPreset, isDynamicGlassEnabled, onToggleDynamicGlass,
                    liquidGlassProfile = liquidGlassProfile,
                    onSelectLiquidGlassProfile = onSelectLiquidGlassProfile,
                    appFontStyle = appFontStyle,
                    onSelectAppFontStyle = onSelectAppFontStyle,
                    onOpenPresets = { page = ThemeSettingsPage.PRESETS }, onOpenCustomTheming = { page = ThemeSettingsPage.CUSTOM }
                )
                ThemeSettingsPage.PRESETS -> ThemePresetsPage(state, onApplyPreset)
                ThemeSettingsPage.CUSTOM -> CustomThemingPage(state, onUpdateCustomThemeState)
            }
        }
    }
}

@Composable
private fun ThemesAppUiOverview(
    isDarkMode: Boolean,
    themeMode: AppThemeMode,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    customThemeState: com.example.data.local.CustomThemeState? = null,
    onUpdateCustomThemeState: (com.example.data.local.CustomThemeState) -> Unit = {},
    onApplyPreset: (com.example.data.local.AppThemePreset) -> Unit = {},
    isDynamicGlassEnabled: Boolean = true,
    onToggleDynamicGlass: (Boolean) -> Unit = {},
    liquidGlassProfile: com.example.performance.LiquidGlassProfileSetting = com.example.performance.LiquidGlassProfileSetting.AUTO,
    onSelectLiquidGlassProfile: (com.example.performance.LiquidGlassProfileSetting) -> Unit = {},
    appFontStyle: com.example.ui.theme.AppFontStyle = com.example.ui.theme.AppFontStyle.SYSTEM,
    onSelectAppFontStyle: (com.example.ui.theme.AppFontStyle) -> Unit = {},
    modifier: Modifier = Modifier,
    onOpenPresets: () -> Unit = {},
    onOpenCustomTheming: () -> Unit = {}
) {
    val appColors = LocalAppColors.current
    val accentColor = appColors.primaryAccent
    val dividerColor = appColors.dividerColor
    val dynamicGlassAvailable = com.example.ui.components.LocalLiquidGlassProfile.current.supportsDynamicGlass
    val dynamicGlassActive = isDynamicGlassEnabled && dynamicGlassAvailable

    val settingsContext = androidx.compose.ui.platform.LocalContext.current
    val playerExperienceFlow = remember(settingsContext) {
        com.example.data.local.OtherSettingsPreferences.observePlayerExperience(settingsContext)
    }
    val playerExperience by playerExperienceFlow.collectAsStateWithLifecycle(
        initialValue = com.example.data.local.OtherSettingsPreferences.playerExperienceSettings(settingsContext))
    var showPlayerStyleDialog by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        // Theme Selection Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = false)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsOptionIcon(Icons.Default.InvertColors)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Color Theme Mode",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = appColors.textPrimary
                        )
                        Text(
                            text = "Select your preferred visual style",
                            fontSize = 11.5.sp,
                            color = appColors.textMuted
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ThemeModeOptionCard(
                        mode = AppThemeMode.SYSTEM,
                        title = "System",
                        subtitle = "Auto adapt",
                        icon = Icons.Default.BrightnessAuto,
                        isSelected = themeMode == AppThemeMode.SYSTEM,
                        isDarkMode = isDarkMode,
                        accentColor = accentColor,
                        onClick = { onSelectThemeMode(AppThemeMode.SYSTEM) },
                        modifier = Modifier.weight(1f)
                    )
                    ThemeModeOptionCard(
                        mode = AppThemeMode.DARK,
                        title = "Dark",
                        subtitle = "Soft darkness",
                        icon = Icons.Default.DarkMode,
                        isSelected = themeMode == AppThemeMode.DARK,
                        isDarkMode = isDarkMode,
                        accentColor = accentColor,
                        onClick = { onSelectThemeMode(AppThemeMode.DARK) },
                        modifier = Modifier.weight(1f)
                    )
                    ThemeModeOptionCard(
                        mode = AppThemeMode.LIGHT,
                        title = "Light",
                        subtitle = "Bright surfaces",
                        icon = Icons.Default.LightMode,
                        isSelected = themeMode == AppThemeMode.LIGHT,
                        isDarkMode = isDarkMode,
                        accentColor = accentColor,
                        onClick = { onSelectThemeMode(AppThemeMode.LIGHT) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Theme Customization Options (Accent Color, Canvas, Card, Gradients, 10 Presets)
        ThemeCustomizationSection(
            isDarkMode = isDarkMode,
            customThemeState = customThemeState,
            onUpdateCustomThemeState = onUpdateCustomThemeState,
            onApplyPreset = onApplyPreset,
            onOpenPresets = onOpenPresets,
            onOpenCustomTheming = onOpenCustomTheming
        )

        Spacer(modifier = Modifier.height(16.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(
                    appColors,
                    shape = RoundedCornerShape(22.dp),
                    elevation = 6.dp,
                    translucency = 0.82f,
                    tintAccent = false
                )
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                SettingsOptionIcon(Icons.Default.AutoFixHigh)

                Spacer(modifier = Modifier.width(14.dp))

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Text(
                        text = "Adapt Album Art Accent",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = appColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Uses a soft gradient from the playing album art across buttons, pills, switches, and icons",
                        fontSize = 11.5.sp,
                        color = appColors.textMuted
                    )
                }

                com.example.ui.theme.AccentSwitch(
                    checked = playerExperience.adaptAlbumArtAccent,
                    onCheckedChange = {
                        com.example.data.local.OtherSettingsPreferences.setAdaptAlbumArtAccent(settingsContext, it)
                    },
                    colors = liquidGlassSwitchColors(appColors),
                    modifier = Modifier.testTag("switch_adapt_album_art_accent")
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        var showFontStyleDialog by remember { mutableStateOf(false) }

        if (showFontStyleDialog) {
            FontStylePickerDialog(
                selectedFont = appFontStyle,
                onSelectFont = onSelectAppFontStyle,
                onDismiss = { showFontStyleDialog = false }
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(
                    appColors,
                    shape = RoundedCornerShape(22.dp),
                    elevation = 6.dp,
                    translucency = 0.82f,
                    tintAccent = false
                )
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .bouncyClickable(onClick = { showFontStyleDialog = true })
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .testTag("appearance_font_style_button")
            ) {
                val usePresetIcon = appColors.activePresetGradient != null
                SettingsIconFrame(fillBrush = if (usePresetIcon) appColors.accentBrush(iconOnly = true) else null) {
                    Text(
                        text = "Aa",
                        fontFamily = appFontStyle.fontFamily,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (usePresetIcon) appColors.onAccentIconGradient
                        else LiquidGlass.lightContentColor(appColors, appColors.primaryAccent),
                        maxLines = 1
                    )
                }

                Spacer(modifier = Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Font Style",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = appColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = appFontStyle.displayName,
                        fontFamily = appFontStyle.fontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = LocalTextStyle.current.copy(
                            brush = rememberAccentLabel(appColors.cardBackground).brush()
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("appearance_font_style_current")
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "Choose font style",
                    tint = appColors.textMuted,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Visual Effects & Glow Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = false)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsOptionIcon(Icons.Default.ViewCarousel)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Player Screen Visuals",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = appColors.textPrimary
                        )
                        Text(
                            text = "Aesthetic ambient blur and rendering",
                            fontSize = 11.5.sp,
                            color = appColors.textMuted
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .bouncyClickable { showPlayerStyleDialog = true }
                        .padding(vertical = 4.dp)
                        .testTag("row_player_screen_ui")
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp)
                    ) {
                        Text(
                            text = "Player Screen UI",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = appColors.textPrimary
                        )
                        Text(
                            text = playerExperience.playerStyle.label,
                            fontSize = 11.sp,
                            color = appColors.textMuted
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = "Choose player screen UI",
                        tint = appColors.textMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }

                HorizontalDivider(color = dividerColor, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp)
                    ) {
                        Text(
                            text = "Full-Screen Album Art",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = appColors.textPrimary
                        )
                        Text(
                            text = "Runs the cover art to the edges of the player instead of a square sleeve",
                            fontSize = 11.sp,
                            color = appColors.textMuted
                        )
                    }
                    com.example.ui.theme.AccentSwitch(
                        checked = playerExperience.fullScreenAlbumArt,
                        onCheckedChange = { com.example.data.local.OtherSettingsPreferences.setFullScreenAlbumArt(settingsContext, it) },
                        colors = liquidGlassSwitchColors(appColors),
                        modifier = Modifier.testTag("switch_full_screen_album_art")
                    )
                }

                HorizontalDivider(color = dividerColor, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp)
                    ) {
                        Text(
                            text = "Dynamic Ambient Album Glow",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = appColors.textPrimary
                        )
                        Text(
                            text = if (dynamicGlassActive) "Diffuses album artwork color onto the player background"
                            else "Applies when Dynamic Blur & Liquid Glass is active",
                            fontSize = 11.sp,
                            color = appColors.textMuted
                        )
                    }
                    com.example.ui.theme.AccentSwitch(
                        checked = playerExperience.dynamicAlbumGlow,
                        onCheckedChange = { com.example.data.local.OtherSettingsPreferences.setDynamicAlbumGlow(settingsContext, it) },
                        colors = liquidGlassSwitchColors(appColors),
                        modifier = Modifier.testTag("switch_ambient_glow")
                    )
                }

                HorizontalDivider(color = dividerColor, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))

                PlayerEffectSetting(playerExperience.playerEffect,
                    dynamicGlassActive && playerExperience.dynamicAlbumGlow) { effect ->
                    OtherSettingsPreferences.setPlayerEffect(settingsContext, effect)
                }

                HorizontalDivider(color = dividerColor, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp)
                    ) {
                        Text(
                            text = "High Contrast Typography",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = appColors.textPrimary
                        )
                        Text(
                            text = "Enhances text visibility on bright album art",
                            fontSize = 11.sp,
                            color = appColors.textMuted
                        )
                    }
                    com.example.ui.theme.AccentSwitch(
                        checked = playerExperience.highContrastTypography,
                        onCheckedChange = { com.example.data.local.OtherSettingsPreferences.setHighContrastTypography(settingsContext, it) },
                        colors = liquidGlassSwitchColors(appColors),
                        modifier = Modifier.testTag("switch_high_contrast")
                    )
                }

                HorizontalDivider(color = dividerColor, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp)
                    ) {
                        Text(
                            text = "Dynamic Blur & Liquid Glass",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = appColors.textPrimary
                        )
                        Text(
                            text = if (dynamicGlassAvailable) {
                                "Live backdrop blur on the mini player, bottom bar, and player pop-ups."
                            } else {
                                "Paused when the rendering profile or device conditions disable live blur."
                            },
                            fontSize = 11.sp,
                            color = appColors.textMuted
                        )
                    }
                    com.example.ui.theme.AccentSwitch(
                        checked = dynamicGlassActive,
                        onCheckedChange = onToggleDynamicGlass,
                        enabled = dynamicGlassAvailable,
                        colors = liquidGlassSwitchColors(appColors),
                        modifier = Modifier.testTag("switch_dynamic_glass")
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                Column(Modifier.fillMaxWidth()) {
                    Text("Rendering Profile", fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold, color = appColors.textPrimary)
                    Text("Premium uses deeper blur and richer glass. Balanced uses lighter blur. Fast uses static surfaces.",
                        fontSize = 11.sp, color = appColors.textMuted)
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    com.example.performance.LiquidGlassProfileSetting.values().forEach { setting ->
                        val isSelected = liquidGlassProfile == setting
                        val label = when (setting) {
                            com.example.performance.LiquidGlassProfileSetting.AUTO -> "Auto"
                            com.example.performance.LiquidGlassProfileSetting.PREMIUM -> "Premium"
                            com.example.performance.LiquidGlassProfileSetting.BALANCED -> "Balanced"
                            com.example.performance.LiquidGlassProfileSetting.PERFORMANCE -> "Fast"
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (isSelected) appColors.accentBrush(alpha = if (appColors.isDark) 0.30f else 0.18f)
                                    else SolidColor(appColors.cardBackgroundElevated)
                                )
                                .border(
                                    1.dp,
                                    if (isSelected) appColors.accentBrush() else SolidColor(appColors.cardBorder),
                                    RoundedCornerShape(10.dp)
                                )
                                .bouncyClickable(onClick = { onSelectLiquidGlassProfile(setting) })
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSelected) Color.Unspecified else appColors.textPrimary,
                                style = if (isSelected) LocalTextStyle.current.copy(
                                    brush = rememberAccentLabel(appColors.cardBackground).brush()
                                ) else LocalTextStyle.current
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }

    if (showPlayerStyleDialog) {
        com.example.ui.components.PlayerScreenStyleDialog(
            currentStyle = playerExperience.playerStyle,
            onSelectStyle = { style ->
                com.example.data.local.OtherSettingsPreferences.setPlayerScreenStyle(settingsContext, style)
            },
            onDismiss = { showPlayerStyleDialog = false }
        )
    }
}

@Composable
private fun PlayerEffectSetting(selected: PlayerEffect, isActive: Boolean, onSelect: (PlayerEffect) -> Unit) {
    val colors = LocalAppColors.current
    Column(Modifier.fillMaxWidth()) {
        Text("Player Effect", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
        Text(if (isActive) "Default mirrors the artwork and Legacy blends its top and bottom colors."
            else "Applies when Dynamic Blur & Liquid Glass and Dynamic Ambient Album Glow are both active.",
            fontSize = 11.sp, color = colors.textMuted)
    }
    Row(Modifier.padding(top = 10.dp).fillMaxWidth()
        .clip(RoundedCornerShape(16.dp)).background(colors.textPrimary.copy(alpha = .07f))
        .padding(4.dp).selectableGroup()) {
        PlayerEffect.entries.forEach { effect ->
            val active = selected == effect
            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                .then(if (active) Modifier.background(colors.heroGradient) else Modifier)
                .selectable(selected = active, role = Role.RadioButton, onClick = { if (!active) onSelect(effect) })
                .testTag("player_effect_${effect.storageKey}"), contentAlignment = Alignment.Center) {
                Text(effect.label, color = if (active) colors.onAccentGradient else colors.textPrimary,
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ThemeModeOptionCard(
    mode: AppThemeMode,
    title: String,
    subtitle: String,
    icon: ImageVector,
    isSelected: Boolean,
    isDarkMode: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val appColors = LocalAppColors.current
    val cardShape = remember { RoundedCornerShape(16.dp) }
    val isAmoled = appColors.isAmoled
    val themedSelection = isSelected && appColors.activePresetGradient != null
    val readableAccent = remember(appColors, accentColor) { LiquidGlass.lightContentColor(appColors, accentColor) }

    // Clear Water 3D Liquid Glass body: strictly 10% visibility (90% blur translucency)
    val glassBackground = if (isSelected) {
        if (appColors.isDark) accentColor.copy(alpha = if (isAmoled) 0.18f else 0.14f)
        else accentColor.copy(alpha = 0.10f).compositeOver(appColors.cardBackground).copy(alpha = 0.96f)
    } else {
        if (isDarkMode) Color.White.copy(alpha = 0.08f) else appColors.cardBackground.copy(alpha = 0.96f)
    }

    val outline = LiquidGlass.contrastColor(if (isSelected) accentColor else appColors.cardBorder,
        listOf(glassBackground.compositeOver(appColors.cardBackground), appColors.cardBackground),
        if (isSelected) 3f else 1.5f)
    val borderBrush = if (isSelected) {
        remember(appColors, glassBackground) {
            appColors.brandGradient(listOf(glassBackground.compositeOver(appColors.cardBackground), appColors.cardBackground))
                .brush()
        }
    } else SolidColor(outline)
    val labelBrush = if (themedSelection) remember(appColors, glassBackground) {
        appColors.brandGradient(glassBackground.compositeOver(appColors.cardBackground)).brush()
    } else null
    val labelStyle = LocalTextStyle.current.let { style -> labelBrush?.let { style.copy(brush = it) } ?: style }
    val selectedLabelColor = if (appColors.isDark) accentColor else readableAccent

    Box(
        modifier = modifier
            .shadow(
                elevation = 2.dp,
                shape = cardShape,
                spotColor = Color.Black.copy(alpha = if (isDarkMode) 0.24f else 0.08f),
                ambientColor = if (isDarkMode) Color.Black.copy(alpha = 0.20f) else Color.Black.copy(alpha = 0.04f)
            )
            .clip(cardShape)
            .background(glassBackground)
            .border(
                BorderStroke(if (isSelected) 1.5.dp else 1.3.dp, borderBrush),
                cardShape
            )
            .bouncyClickable {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            }
            .testTag("theme_button_${mode.storageKey}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 14.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            val onAccentColor = remember(accentColor) {
                contrastingContentColor(accentColor)
            }

            val inactiveIcon = Color(0xff6b7280)
            val circleBg = if (!appColors.isDark) {
                val fill = (if (isSelected) accentColor.copy(alpha = 0.22f) else Color.Black.copy(alpha = 0.05f))
                    .compositeOver(appColors.cardBackground)
                // Only the active mode uses the real accent. Inactive icons stay
                // neutral, and pale accents gain contrast through their backing.
                LiquidGlass.contrastColor(fill, listOf(if (isSelected) accentColor else inactiveIcon), 3f)
            } else if (isSelected) {
                if (isAmoled && accentColor == Color.White) Color.White else accentColor.copy(alpha = 0.22f)
            } else {
                if (isDarkMode) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)
            }
            val circleBorder = if (isSelected) {
                if (appColors.isDark) accentColor else LiquidGlass.lightOutlineColor(appColors, true)
            } else {
                if (isDarkMode) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.10f)
            }
            val iconTint = if (themedSelection) {
                appColors.onAccentIconGradient
            } else if (!appColors.isDark) {
                if (isSelected) accentColor else LiquidGlass.contrastColor(inactiveIcon, listOf(circleBg), 3f)
            } else if (isSelected) {
                if (isAmoled && accentColor == Color.White) Color(0xFF0A0A0A) else accentColor
            } else {
                appColors.textSecondary
            }

            Box(
                modifier = Modifier
                    .size(SettingsOptionIconSize)
                    .clip(CircleShape)
                    .then(if (themedSelection) Modifier.background(appColors.accentBrush(iconOnly = true))
                        else Modifier.background(circleBg))
                    .border(BorderStroke(if (isSelected) 1.2.dp else 1.dp,
                        if (isSelected) appColors.accentBrush() else SolidColor(circleBorder)), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = iconTint,
                    modifier = Modifier.size(16.dp)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = title,
                fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                fontSize = 13.5.sp,
                style = labelStyle,
                color = when {
                    themedSelection -> Color.Unspecified
                    isSelected -> selectedLabelColor
                    else -> appColors.textPrimary
                },
                maxLines = 1
            )

            Spacer(modifier = Modifier.height(2.dp))

            Text(
                text = subtitle,
                fontSize = 10.5.sp,
                style = labelStyle,
                color = when {
                    themedSelection -> Color.Unspecified
                    isSelected && appColors.isDark -> selectedLabelColor.copy(alpha = .85f)
                    isSelected -> selectedLabelColor
                    else -> appColors.textMuted
                },
                maxLines = 1
            )

            Spacer(modifier = Modifier.height(4.dp))

            if (isSelected) {
                Box(
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .then(if (themedSelection) Modifier.background(appColors.accentBrush())
                            else Modifier.background(accentColor))
                        .border(BorderStroke(1.dp, appColors.accentBrush()), RoundedCornerShape(6.dp))
                ) {
                    Text(
                        text = "ACTIVE",
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.5.sp,
                        color = if (themedSelection) appColors.onAccentGradient else onAccentColor,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            } else {
                Spacer(modifier = Modifier.height(18.dp))
            }
        }
    }
}
