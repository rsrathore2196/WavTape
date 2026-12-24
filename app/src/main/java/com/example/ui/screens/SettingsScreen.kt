package com.example.ui.screens

import com.example.R

import androidx.compose.ui.res.stringResource
import com.example.ui.screens.settings.localizedTitle

import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import com.example.ui.util.landscapeContentBounds

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.bouncyClickable
import com.example.ui.theme.liquidGlassCard
import com.example.ui.theme.liquidGlassButton
import com.example.ui.theme.contrastingContentColor
import com.example.data.local.AppThemeMode
import com.example.data.local.UserProfile
import com.example.data.model.CountryData
import com.example.playback.AudioEffectsState
import com.example.playback.PlayerUiState
import com.example.ui.components.SettingsDetailOverlay
import com.example.ui.components.coversSettingsDetail
import com.example.ui.screens.settings.AboutPage
import com.example.ui.screens.settings.BackupRestorePage
import com.example.ui.screens.settings.MusicPlaybackPage
import com.example.ui.screens.settings.OtherSettingsPage
import com.example.ui.screens.settings.SourcesScreen
import com.example.ui.screens.settings.ProfileDetailPage
import com.example.ui.screens.settings.ProfileRecommendationsPage
import com.example.ui.screens.settings.SettingsCategory
import com.example.ui.screens.settings.SettingsCategoryCardGroup
import com.example.ui.screens.settings.ThemesAppUiPage
import com.example.ui.screens.settings.WavTapeJamPage
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.XtremeLightBlue
import com.example.ui.theme.settingsCanvas
import com.example.util.AppHaptics

@Composable
internal fun SettingsScreen(
    effectsState: AudioEffectsState,
    isDarkMode: Boolean,
    themeMode: AppThemeMode,
    userProfile: UserProfile?,
    currentLocalTrack: com.example.data.model.MusicTrack? = null,
    onUpdateProfile: (UserProfile) -> Unit = {},
    onSelectThemeMode: (AppThemeMode) -> Unit,
    onToggleDarkMode: () -> Unit,
    onCrystalClarityToggle: (Boolean) -> Unit,
    onToggleEqualizer: (Boolean) -> Unit,
    onOpenEqualizer: () -> Unit,
    onSelectPreset: (String) -> Unit,
    customThemeState: com.example.data.local.CustomThemeState? = null,
    onUpdateCustomThemeState: (com.example.data.local.CustomThemeState) -> Unit = {},
    onApplyPreset: (com.example.data.local.AppThemePreset) -> Unit = {},
    onTextScaleChanged: (Int) -> Unit = {},
    onUiScaleChanged: (Int) -> Unit = {},
    isDynamicGlassEnabled: Boolean = true,
    onToggleDynamicGlass: (Boolean) -> Unit = {},
    liquidGlassProfile: com.example.performance.LiquidGlassProfileSetting = com.example.performance.LiquidGlassProfileSetting.AUTO,
    onSelectLiquidGlassProfile: (com.example.performance.LiquidGlassProfileSetting) -> Unit = {},
    appFontStyle: com.example.ui.theme.AppFontStyle = com.example.ui.theme.AppFontStyle.SYSTEM,
    onSelectAppFontStyle: (com.example.ui.theme.AppFontStyle) -> Unit = {},
    onSubpageStateChanged: (Boolean) -> Unit = {},
    onNavigateBackToHome: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var selectedCategory by remember { mutableStateOf<SettingsCategory?>(null) }
    var isViewingProfileDetail by remember { mutableStateOf(false) }
    var subPageTitle by remember { mutableStateOf<String?>(null) }
    var subPageSubtitle by remember { mutableStateOf<String?>(null) }
    var subPageBackAction by remember { mutableStateOf<(() -> Boolean)?>(null) }
    var showSourcesScreen by remember { mutableStateOf(false) }
    val sourcesTransition = updateTransition(showSourcesScreen, label = "streaming_sources_navigation")
    val themeColors = LocalAppColors.current
    val settingsColors = remember(themeColors) { LiquidGlass.settingsColors(themeColors) }
    val accentColor = settingsColors.primaryAccent
    val pageState = rememberSaveableStateHolder()
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val settingsCanvas = Modifier.fillMaxSize().settingsCanvas(settingsColors)
    val pageFrame = settingsCanvas.landscapeContentBounds(landscape, maxWidthDp = 880).statusBarsPadding()
    val detailWidth = if (landscape) Modifier.wrapContentWidth().widthIn(max = 800.dp) else Modifier

    var showEditProfileSheet by remember { mutableStateOf(false) }

    // Reset subpage state and notify parent when category or profile detail changes
    LaunchedEffect(selectedCategory, isViewingProfileDetail) {
        if (!isViewingProfileDetail) {
            subPageTitle = null
            subPageSubtitle = null
            subPageBackAction = null
        }
        onSubpageStateChanged(selectedCategory != null || isViewingProfileDetail)
    }

    androidx.compose.runtime.CompositionLocalProvider(LocalAppColors provides settingsColors) {
    if (showEditProfileSheet) {
        com.example.ui.components.EditProfileSheet(
            userProfile = userProfile ?: com.example.data.local.UserProfile(),
            onDismiss = { showEditProfileSheet = false },
            onSave = { updated ->
                onUpdateProfile(updated)
                showEditProfileSheet = false
            }
        )
    }

    // Ensure mini player state resets when leaving Settings
    DisposableEffect(Unit) {
        onDispose {
            onSubpageStateChanged(false)
        }
    }

    // Handle back button when in a category subpage or nested subpage, or return to Home
    BackHandler(enabled = true) {
        if (showSourcesScreen) {
            showSourcesScreen = false
        } else if (isViewingProfileDetail) {
            isViewingProfileDetail = false
        } else if (selectedCategory != null) {
            if (subPageBackAction?.invoke() != true) {
                selectedCategory = null
            }
        } else {
            onNavigateBackToHome()
        }
    }

    Box(modifier.fillMaxSize().testTag("settings_screen")) {
    Column(pageFrame.then(if (sourcesTransition.coversSettingsDetail) Modifier.clearAndSetSemantics { } else Modifier)) {
        SettingsTopBar(
            selectedCategory = if (isViewingProfileDetail) null else selectedCategory,
            subPageTitle = if (isViewingProfileDetail) "Profile" else subPageTitle,
            subPageSubtitle = when {
                isViewingProfileDetail -> "Account attributes & languages"
                selectedCategory == SettingsCategory.WAVTAPE_JAM && subPageSubtitle == null -> "Listen Together · Rooms · Sync"
                else -> subPageSubtitle
            },
            isDarkMode = isDarkMode,
            landscape = landscape,
            modifier = if (isViewingProfileDetail || selectedCategory != null)
                detailWidth.align(Alignment.CenterHorizontally) else Modifier
        )

        if (isViewingProfileDetail) {
            pageState.SaveableStateProvider("profile") {
                ProfileDetailPage(
                    userProfile = userProfile,
                    isDarkMode = isDarkMode,
                    onEditDetailsClick = { showEditProfileSheet = true },
                    modifier = Modifier.weight(1f).align(Alignment.CenterHorizontally).then(detailWidth).navigationBarsPadding()
                )
            }
        } else {
            // Content Area: Category List or Category Detail Subpage
            AnimatedContent(
                targetState = selectedCategory,
                transitionSpec = {
                    if (targetState != null) {
                        (slideInHorizontally(
                            initialOffsetX = { fullWidth -> (fullWidth * 0.12f).toInt() },
                            animationSpec = tween(220, easing = FastOutSlowInEasing)
                        ) + fadeIn(animationSpec = tween(200, easing = LinearOutSlowInEasing)))
                            .togetherWith(
                                slideOutHorizontally(
                                    targetOffsetX = { fullWidth -> (-fullWidth * 0.08f).toInt() },
                                    animationSpec = tween(180, easing = FastOutLinearInEasing)
                                ) + fadeOut(animationSpec = tween(160))
                            )
                    } else {
                        (slideInHorizontally(
                            initialOffsetX = { fullWidth -> (-fullWidth * 0.08f).toInt() },
                            animationSpec = tween(220, easing = FastOutSlowInEasing)
                        ) + fadeIn(animationSpec = tween(200, easing = LinearOutSlowInEasing)))
                            .togetherWith(
                                slideOutHorizontally(
                                    targetOffsetX = { fullWidth -> (fullWidth * 0.12f).toInt() },
                                    animationSpec = tween(180, easing = FastOutLinearInEasing)
                                ) + fadeOut(animationSpec = tween(160))
                            )
                    }
                },
                // Bound each page to the space below the header. Its own scroll
                // container handles gestures; the Settings background never scrolls.
                modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().navigationBarsPadding(),
                contentAlignment = Alignment.TopCenter,
                label = "SettingsCategoryTransition"
            ) { category ->
                pageState.SaveableStateProvider(category?.name ?: "overview") {
                    val bounds = if (category != null) detailWidth else Modifier
                    Box(bounds.fillMaxSize().testTag("settings_page_${category?.name ?: "overview"}")) {
                        if (category == null) {
                            // Categorized Overview (Matching screenshot structure)
                            SettingsOverviewList(
                                userProfile = userProfile,
                                isDarkMode = isDarkMode,
                                onProfileClick = { isViewingProfileDetail = true },
                                onCategoryClick = { selectedCategory = it },
                                landscape = landscape
                            )
                        } else {
                            // Sub-Page for the selected category
                            when (category) {
                                SettingsCategory.WAVTAPE_JAM -> WavTapeJamPage(
                                    defaultDisplayName = userProfile?.name.orEmpty(),
                                    currentLocalTrack = currentLocalTrack
                                )
                                SettingsCategory.ACCOUNTS_CONNECTIONS -> com.example.ui.screens.settings.AccountsConnectionsPage()
                                SettingsCategory.DOWNLOADS -> com.example.ui.screens.settings.DownloadsPage()
                                SettingsCategory.THEMES_APP_UI -> {
                                    ThemesAppUiPage(
                                        isDarkMode = isDarkMode,
                                        themeMode = themeMode,
                                        onSelectThemeMode = onSelectThemeMode,
                                        customThemeState = customThemeState,
                                        onUpdateCustomThemeState = onUpdateCustomThemeState,
                                        onApplyPreset = onApplyPreset,
                                        isDynamicGlassEnabled = isDynamicGlassEnabled,
                                        onToggleDynamicGlass = onToggleDynamicGlass,
                                        liquidGlassProfile = liquidGlassProfile,
                                        onSelectLiquidGlassProfile = onSelectLiquidGlassProfile,
                                        appFontStyle = appFontStyle,
                                        onSelectAppFontStyle = onSelectAppFontStyle,
                                        onNestedPageChanged = { title, subtitle, back ->
                                            if (selectedCategory == SettingsCategory.THEMES_APP_UI) {
                                                subPageTitle = title; subPageSubtitle = subtitle; subPageBackAction = back
                                            }
                                        }
                                    )
                                }
                                SettingsCategory.MUSIC_PLAYBACK -> {
                                    MusicPlaybackPage(
                                        effectsState = effectsState,
                                        isDarkMode = isDarkMode,
                                        onCrystalClarityToggle = onCrystalClarityToggle,
                                        onToggleEqualizer = onToggleEqualizer,
                                        onOpenEqualizer = onOpenEqualizer,
                                        onSelectPreset = onSelectPreset
                                    )
                                }
                                SettingsCategory.OTHER_SETTINGS -> {
                                    OtherSettingsPage(
                                        isDarkMode = isDarkMode,
                                        onOpenSourcesScreen = { showSourcesScreen = true }
                                    )
                                }
                                SettingsCategory.BACKUP_RESTORE -> {
                                    BackupRestorePage(
                                        isDarkMode = isDarkMode
                                    )
                                }
                                SettingsCategory.ABOUT -> {
                                    AboutPage(
                                        isDarkMode = isDarkMode
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    SettingsDetailOverlay(sourcesTransition) {
        SourcesScreen(onNavigateBack = { showSourcesScreen = false },
            modifier = settingsCanvas.landscapeContentBounds(landscape, maxWidthDp = 800)
                .statusBarsPadding()
                .then(if (landscape) Modifier.navigationBarsPadding() else Modifier))
    }
    }
}
}

@Composable
private fun SettingsTopBar(
    selectedCategory: SettingsCategory?,
    subPageTitle: String? = null,
    subPageSubtitle: String? = null,
    isDarkMode: Boolean,
    landscape: Boolean,
    modifier: Modifier = Modifier
) {
    val isMainSettings = selectedCategory == null && subPageTitle == null
    val appColors = com.example.ui.theme.LocalAppColors.current
    if (landscape) {
        val title = subPageTitle ?: selectedCategory?.localizedTitle() ?: stringResource(R.string.nav_settings)
        val subtitle = if (isMainSettings) null else subPageSubtitle ?: "Tap to customize options"
        val label: @Composable () -> Unit = {
            Text(title, fontSize = 24.sp, lineHeight = 28.sp,
                fontWeight = if (isMainSettings) FontWeight.Black else FontWeight.Bold,
                color = appColors.textPrimary,
                modifier = if (isMainSettings) Modifier else Modifier.testTag("settings_subpage_title"))
        }
        val detail: @Composable () -> Unit = {
            if (subtitle != null) Text(subtitle, fontSize = 12.sp, lineHeight = 16.sp, color = appColors.textMuted,
                modifier = Modifier.testTag("settings_subpage_subtitle"))
        }
        BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
            if (subtitle != null && maxWidth >= 520.dp && LocalDensity.current.fontScale <= 1.25f) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { label() }
                    Box(Modifier.widthIn(max = 280.dp)) { detail() }
                }
            } else {
                Column { label(); detail() }
            }
        }
        return
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(
                horizontal = 20.dp,
                vertical = if (isMainSettings) 16.dp else 10.dp
            )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Column {
                Text(
                    text = subPageTitle ?: (selectedCategory?.localizedTitle() ?: stringResource(R.string.nav_settings)),
                    fontWeight = if (isMainSettings) FontWeight.Black else FontWeight.Bold,
                    fontSize = if (isMainSettings) 34.sp else 27.5.sp,
                    lineHeight = if (isMainSettings) 40.sp else 33.sp,
                    letterSpacing = if (isMainSettings) (-0.8).sp else (-0.4).sp,
                    color = appColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (!isMainSettings) Modifier.testTag("settings_subpage_title") else Modifier
                )
                if (!isMainSettings) {
                    Text(
                        text = subPageSubtitle ?: "Tap to customize options",
                        fontSize = 14.375.sp,
                        lineHeight = 19.sp,
                        color = appColors.textMuted,
                        modifier = Modifier.testTag("settings_subpage_subtitle")
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsOverviewList(
    userProfile: UserProfile?,
    isDarkMode: Boolean,
    onProfileClick: () -> Unit,
    onCategoryClick: (SettingsCategory) -> Unit,
    landscape: Boolean,
    modifier: Modifier = Modifier
) {
    val profile: @Composable () -> Unit = {
        MainProfilePreviewBar(userProfile, isDarkMode, onProfileClick)
    }
    val categories: @Composable (List<SettingsCategory>) -> Unit = {
        SettingsCategoryCardGroup(it, isDarkMode, onCategoryClick)
    }
    val jam = listOf(SettingsCategory.WAVTAPE_JAM)
    val appearance = listOf(SettingsCategory.ACCOUNTS_CONNECTIONS, SettingsCategory.THEMES_APP_UI)
    val playback = listOf(SettingsCategory.MUSIC_PLAYBACK, SettingsCategory.OTHER_SETTINGS)
    val storage = listOf(SettingsCategory.DOWNLOADS, SettingsCategory.BACKUP_RESTORE, SettingsCategory.ABOUT)
    val scroll = rememberScrollState()
    BoxWithConstraints(
        modifier.fillMaxSize().testTag("settings_overview").verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        val split = landscape && maxWidth >= 548.dp && LocalDensity.current.fontScale <= 1.25f
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            profile()
            categories(jam)
            if (split) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        categories(appearance)
                        categories(playback)
                    }
                    Box(Modifier.weight(1f)) { categories(storage) }
                }
            } else {
                categories(appearance)
                categories(playback)
                categories(storage)
            }
            // The dock overlays the Settings overview.
            Spacer(Modifier.height(144.dp))
        }
    }
}

@Composable
private fun MainProfilePreviewBar(
    userProfile: UserProfile?,
    isDarkMode: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appColors = LocalAppColors.current
    val cardBg = appColors.cardBackground
    val cardBorder = appColors.cardBorder
    val accentColor = appColors.primaryAccent

    val currentCountry = remember(userProfile?.countryCode, userProfile?.country) {
        CountryData.findCountry(userProfile?.countryCode ?: "")
            ?: CountryData.findCountry(userProfile?.country ?: "")
            ?: CountryData.allCountries.first()
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlassCard(appColors, shape = RoundedCornerShape(20.dp), elevation = 4.dp, translucency = 0.86f, tintAccent = true)
            .bouncyClickable {
                AppHaptics.performTap(context)
                onClick()
            }
            .testTag("main_profile_preview_bar")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            com.example.ui.components.ProfileAvatar(userProfile, Modifier.size(50.dp).testTag("profile_preview_avatar"))

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                val activeFontStyle = com.example.ui.theme.LocalAppFontStyle.current
                Text(
                    text = userProfile?.name?.ifBlank { "WAVTAPE LISTENER" }?.trim()?.uppercase() ?: "WAVTAPE LISTENER",
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = if (activeFontStyle == com.example.ui.theme.AppFontStyle.SYSTEM) FontFamily.SansSerif else activeFontStyle.fontFamily,
                    fontSize = 17.sp,
                    letterSpacing = 0.5.sp,
                    color = appColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = currentCountry.flag, fontSize = 13.sp)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "${currentCountry.name} • First Priority Hits",
                        fontSize = 12.sp,
                        color = appColors.textSecondary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForwardIos,
                contentDescription = "Edit Profile",
                tint = if (appColors.isDark) appColors.textPrimary.copy(alpha = 0.70f) else appColors.textMuted,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}
