package com.example.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.UserProfile
import com.example.data.model.CountryData
import com.example.ui.components.AccentGradientActionButton
import com.example.ui.components.ProfileAvatar
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.PresetAccentGradient
import com.example.ui.theme.accentBrush
import com.example.ui.theme.activePresetGradient
import com.example.ui.theme.brandGradientMask
import com.example.ui.theme.liquidGlassCard
import com.example.ui.theme.liquidGlassPill

/**
 * Clean, view-only Profile Detail screen displaying attributes:
 * - Name
 * - Country
 * - Preferred Recommendation Languages
 * With a prominent "Edit Details" button below that transitions to the Edit page.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileDetailPage(
    userProfile: UserProfile?,
    isDarkMode: Boolean,
    onEditDetailsClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = LocalAppColors.current

    val currentCountry = remember(userProfile?.countryCode, userProfile?.country) {
        CountryData.findCountry(userProfile?.countryCode ?: "")
            ?: CountryData.findCountry(userProfile?.country ?: "")
            ?: CountryData.allCountries.first()
    }

    val displayName = userProfile?.name?.trim()?.ifBlank { "WavTape Listener" } ?: "WavTape Listener"
    val displayLanguages = userProfile?.languages?.takeIf { it.isNotEmpty() } ?: listOf("English", "Hindi", "Punjabi")
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    val badgeOpacity = when {
        appColors.isAmoled -> .14f
        appColors.isDark -> .18f
        else -> .10f
    }
    val rimOpacity = when {
        appColors.isAmoled -> .50f
        appColors.isDark -> .38f
        else -> .25f
    }
    val badgeAccent = remember(appColors, badgeOpacity) {
        appColors.profileBadgeGradient(appColors.scaffoldBackground, badgeOpacity)
    }

    if (landscape) {
        Row(
            modifier = modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp)
                .testTag("profile_detail_screen"),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.Top
        ) {
            Column(
                modifier = Modifier.weight(0.40f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                ProfileAvatar(userProfile, Modifier.size(72.dp).testTag("profile_avatar"), showBackgroundHighlight = false)
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        color = appColors.textPrimary
                    )
                )
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(appColors.accentBrush(alpha = badgeOpacity))
                        .border(1.dp, appColors.accentBrush(alpha = rimOpacity), RoundedCornerShape(12.dp))
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Verified,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(13.dp).brandGradientMask(badgeAccent)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = "High-Res Hi-Fi Listener",
                            style = LocalTextStyle.current.copy(brush = badgeAccent.brush()),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                AccentGradientActionButton("Edit Details", Icons.Default.Edit, appColors, onEditDetailsClick,
                    Modifier.testTag("button_edit_profile_details"))
            }
            Column(
                modifier = Modifier.weight(0.60f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "ACCOUNT ATTRIBUTES",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = appColors.textMuted
                )
                ProfileAttributeCard(
                    icon = Icons.Default.Person,
                    label = "Display Name",
                    value = displayName,
                    appColors = appColors
                )
                ProfileAttributeCard(
                    icon = Icons.Default.Public,
                    label = "Country & Region",
                    value = "${currentCountry.flag} ${currentCountry.name} (${currentCountry.code})",
                    appColors = appColors
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = true)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            SettingsOptionIcon(Icons.Default.Translate, useAccentGradient = true)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "Preferred Recommendation Languages",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = appColors.textMuted
                                )
                                Text(
                                    text = "${displayLanguages.size} Languages Selected",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = appColors.textPrimary
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            displayLanguages.forEach { lang ->
                                Box(
                                    modifier = Modifier.liquidGlassPill(
                                        colors = appColors,
                                        shape = RoundedCornerShape(12.dp),
                                        isActive = false,
                                        elevation = 2.dp
                                    )
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(appColors.accentBrush(iconOnly = true))
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = lang,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = appColors.textPrimary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .testTag("profile_detail_screen"),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(10.dp))

        ProfileAvatar(userProfile, Modifier.size(80.dp).testTag("profile_avatar"), showBackgroundHighlight = false)

        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = displayName,
            style = MaterialTheme.typography.titleLarge.copy(
                fontWeight = FontWeight.Bold,
                color = appColors.textPrimary
            )
        )

        Spacer(modifier = Modifier.height(6.dp))

        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(appColors.accentBrush(alpha = badgeOpacity))
                .border(1.dp, appColors.accentBrush(alpha = rimOpacity), RoundedCornerShape(12.dp))
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Verified,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(13.dp).brandGradientMask(badgeAccent)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = "High-Res Hi-Fi Listener",
                    style = LocalTextStyle.current.copy(brush = badgeAccent.brush()),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Spacer(modifier = Modifier.height(28.dp))

        // Section Title
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start
        ) {
            Text(
                text = "ACCOUNT ATTRIBUTES",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                color = appColors.textMuted
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Profile Attribute 1: Name
        ProfileAttributeCard(
            icon = Icons.Default.Person,
            label = "Display Name",
            value = displayName,
            appColors = appColors
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Profile Attribute 2: Country
        ProfileAttributeCard(
            icon = Icons.Default.Public,
            label = "Country & Region",
            value = "${currentCountry.flag} ${currentCountry.name} (${currentCountry.code})",
            appColors = appColors
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Profile Attribute 3: Preferred Recommendation Languages
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SettingsOptionIcon(Icons.Default.Translate, useAccentGradient = true)

                    Spacer(modifier = Modifier.width(12.dp))

                    Column {
                        Text(
                            text = "Preferred Recommendation Languages",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = appColors.textMuted
                        )
                        Text(
                            text = "${displayLanguages.size} Languages Selected",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = appColors.textPrimary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Language Chips FlowRow
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    displayLanguages.forEach { lang ->
                        Box(
                            modifier = Modifier.liquidGlassPill(
                                colors = appColors,
                                shape = RoundedCornerShape(12.dp),
                                isActive = false,
                                elevation = 2.dp
                            )
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(appColors.accentBrush(iconOnly = true))
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = lang,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = appColors.textPrimary
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(32.dp))

        AccentGradientActionButton("Edit Details", Icons.Default.Edit, appColors, onEditDetailsClick,
            Modifier.testTag("button_edit_profile_details"))

        Spacer(modifier = Modifier.height(24.dp))
    }
}

internal fun AppThemeColors.profileBadgeGradient(background: Color, opacity: Float): PresetAccentGradient {
    val accent = activePresetGradient ?: PresetAccentGradient(primaryAccent, secondaryAccent)
    val surfaces = listOf(accent.start, accent.end).map { it.copy(alpha = opacity).compositeOver(background) }
    val contrast = if (highContrastTypography) 7f else 4.5f
    return PresetAccentGradient(
        LiquidGlass.contrastColor(accent.start, surfaces, contrast),
        LiquidGlass.contrastColor(accent.end, surfaces, contrast)
    )
}

@Composable
private fun ProfileAttributeCard(
    icon: ImageVector,
    label: String,
    value: String,
    appColors: AppThemeColors,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = true)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            SettingsOptionIcon(icon, useAccentGradient = true)

            Spacer(modifier = Modifier.width(12.dp))

            Column {
                Text(
                    text = label,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = appColors.textMuted
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = value,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = appColors.textPrimary
                )
            }
        }
    }
}
