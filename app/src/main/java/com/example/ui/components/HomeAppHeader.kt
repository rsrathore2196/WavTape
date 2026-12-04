package com.example.ui.components

import com.example.R

import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalAppColors
import com.example.ui.util.landscapeSafeHorizontalPadding

internal val TabHeaderBaseColor = Color(0xFF101013)
internal val TabHeaderLightBaseColor = Color(0xFFF8FAFD)
internal fun tabHeaderAccentColor(accent: Color, isDark: Boolean = true): Color = com.example.ui.theme.LiquidGlass.contrastColor(
    accent, if (isDark) listOf(TabHeaderBaseColor, Color(0xFF606064))
    else listOf(Color(0xFFBFC0C2), Color.White), minimum = 3f)
private val LocalTabHeaderBackdrop = compositionLocalOf<LiquidGlassBackdrop?> { null }

/** The header samples its scrolling content, never its ancestor's recording of itself. */
@Composable
internal fun TabHeaderScaffold(
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit,
    content: @Composable (PaddingValues) -> Unit
) {
    val backdrop = rememberLiquidGlassBackdrop()
    Scaffold(modifier = modifier, containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets(0.dp), topBar = {
            CompositionLocalProvider(LocalTabHeaderBackdrop provides backdrop, content = header)
        }) { insets ->
        Box(Modifier.fillMaxSize()
            .xtremeSharedBackdropSource(enabled = LocalVisualEffectsActive.current, backdrop = backdrop)
            .background(LocalAppColors.current.scaffoldBackground)) {
            content(insets)
        }
    }
}

@Composable
internal fun HomeAppHeader(onOpenSettings: (() -> Unit)?, modifier: Modifier = Modifier, headerTag: String = "home_fixed_header",
    onOpenEcho: (() -> Unit)? = null) {
    GlassHeaderSurface(modifier, headerTag) {
        HomeHeaderContent(onOpenSettings, onOpenEcho)
    }
}

/** The docks' neutral glass material, with mode-appropriate content contrast. */
@Composable
private fun GlassHeaderSurface(modifier: Modifier = Modifier, headerTag: String,
    content: @Composable () -> Unit) {
    val colors = LocalAppColors.current
    val baseColor = if (colors.isDark) TabHeaderBaseColor else TabHeaderLightBaseColor
    val surfaceColors = remember(colors, baseColor) {
        colors.copy(cardBackground = baseColor, cardBorder = Color.White.copy(alpha = .18f))
    }
    com.example.ui.theme.AccentHeaderStatusBar(foreground = colors.textPrimary)
    Box(modifier.fillMaxWidth().testTag(headerTag), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.matchParentSize().testTag("${headerTag}_glass")
            .xtremeLiquidGlassBackground(
                shape = AbsoluteRoundedCornerShape(bottomLeft = 32.dp, bottomRight = 48.dp),
                floatingDock = true,
                headerGlass = true,
                surfaceTintAlpha = 0f,
                tintColor = Color.Transparent,
                borderWidth = 1.dp,
                elevation = 6.dp,
                appColors = surfaceColors,
                backdrop = LocalTabHeaderBackdrop.current,
                baseFillAlpha = if (colors.isDark) .30f else .46f,
                neutralFinish = true
            )
            // Covered rows must not receive taps through the translucent chrome.
            .pointerInput(Unit) { detectTapGestures(onTap = {}) })
        CompositionLocalProvider(LocalContentColor provides colors.textPrimary, content = content)
    }
}

@Composable
private fun HomeHeaderContent(onOpenSettings: (() -> Unit)?, onOpenEcho: (() -> Unit)?) {
    val colors = LocalAppColors.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Row(
        Modifier
            .then(if (landscape) Modifier else Modifier.widthIn(max = 640.dp))
            .fillMaxWidth()
            .statusBarsPadding()
            .landscapeSafeHorizontalPadding(landscape)
            .padding(
                start = 20.dp,
                end = 20.dp,
                top = if (landscape) 6.dp else 8.dp,
                bottom = if (landscape) 6.dp else 8.dp
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AppDynamicLogo(Modifier.size(48.dp).testTag("home_header_logo"),
            primaryAccent = tabHeaderAccentColor(colors.primaryAccent, colors.isDark),
            secondaryAccent = tabHeaderAccentColor(colors.secondaryAccent, colors.isDark),
            cutoutColor = if (colors.isDark) TabHeaderBaseColor else TabHeaderLightBaseColor, showGlow = false,
            adaptForLightSurface = !colors.isDark)
        BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            val wordmarkWidth = minOf(100.dp, maxWidth)
            AppBrandWordmark(
                modifier = Modifier
                    .width(wordmarkWidth)
                    .testTag("home_header_wordmark"),
                adaptForLightSurface = !colors.isDark
            )
        }
        if (onOpenEcho != null) {
            HomeHeaderAction(Icons.Outlined.GraphicEq, stringResource(R.string.echo_title), "top_echo_button", onOpenEcho)
        }
        HomeHeaderAction(Icons.Outlined.Settings, stringResource(R.string.nav_settings), "top_settings_button") { onOpenSettings?.invoke() }
    }
}

@Composable
private fun HomeHeaderAction(icon: ImageVector, label: String, tag: String, onClick: () -> Unit) {
    val colors = LocalAppColors.current
    val tint = if (colors.isDark) Color.White else Color(0xFF0E1117)
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(40.dp)
                .xtremeLiquidGlassBackground(
                    shape = CircleShape,
                    floatingDock = true,
                    surfaceTintAlpha = .02f,
                    tintColor = colors.primaryAccent,
                    borderWidth = 0.8.dp,
                    elevation = 16.dp,
                    appColors = colors,
                    backdrop = LocalTabHeaderBackdrop.current,
                    baseFillAlpha = if (colors.isDark) .32f else .30f,
                    neutralFinish = true
                )
                .testTag("${tag}_surface"),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                label,
                tint = tint,
                modifier = Modifier.size(21.dp)
            )
        }
    }
}

@Composable
internal fun AccentPageHeader(title: String, subtitle: String, headerTag: String,
    actions: @Composable RowScope.() -> Unit = {}) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    GlassHeaderSurface(headerTag = headerTag) {
        Row(
            Modifier
                .then(if (landscape) Modifier else Modifier.widthIn(max = 640.dp))
                .fillMaxWidth()
                .statusBarsPadding()
                .landscapeSafeHorizontalPadding(landscape)
                .padding(
                    start = 20.dp,
                    end = 20.dp,
                    top = if (landscape) 6.dp else 8.dp,
                    bottom = if (landscape) 6.dp else 8.dp
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = LocalContentColor.current,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-.6).sp,
                    maxLines = if (landscape) 1 else 2,
                    overflow = if (landscape) TextOverflow.Ellipsis else TextOverflow.Clip
                )
                Text(
                    subtitle,
                    color = LocalContentColor.current.copy(alpha = .90f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = if (landscape) 1 else Int.MAX_VALUE,
                    overflow = if (landscape) TextOverflow.Ellipsis else TextOverflow.Clip
                )
            }
            actions()
        }
    }
}
