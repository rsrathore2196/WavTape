package com.example.ui.screens.settings

import com.example.R

import androidx.compose.ui.res.stringResource

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Style
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.BuildConfig

// Global Single Source of Truth for Application Version
val APP_VERSION: String = BuildConfig.VERSION_NAME
val APP_VERSION_DISPLAY: String = "v$APP_VERSION"

enum class SettingsCategory(
    val title: String,
    private val rawSubtitle: String,
    val icon: ImageVector,
    val tag: String
) {
    WAVTAPE_JAM(
        title = "WavTape Jam",
        rawSubtitle = "Listen Together · Rooms · Sync",
        icon = Icons.Rounded.Groups,
        tag = "settings_cat_jam"
    ),
    ACCOUNTS_CONNECTIONS(
        title = "Accounts & Connections",
        rawSubtitle = "YouTube Music · Last.fm · Spotify",
        icon = Icons.Default.ManageAccounts,
        tag = "settings_cat_accounts"
    ),
    THEMES_APP_UI(
        title = "Appearance",
        rawSubtitle = "Dark Mode · Light Mode · System Theme · Player Layout",
        icon = Icons.Default.Style,
        tag = "settings_cat_themes"
    ),
    MUSIC_PLAYBACK(
        title = "Music & Playback",
        rawSubtitle = "Audio Quality · Equalizer & DSP · Crossfade",
        icon = Icons.Default.MusicNote,
        tag = "settings_cat_music"
    ),
    OTHER_SETTINGS(
        title = "Other Settings",
        rawSubtitle = "Clear Cache · Text & UI Sizing · Proxy Privacy",
        icon = Icons.Default.Settings,
        tag = "settings_cat_others"
    ),
    DOWNLOADS(
        title = "Downloads",
        rawSubtitle = "Offline Music · Download Quality · Storage",
        icon = Icons.Default.CloudDownload,
        tag = "settings_cat_downloads"
    ),
    BACKUP_RESTORE(
        title = "Backup & Restore",
        rawSubtitle = "Create Backup · Restore · Auto Backup · Backup Location",
        icon = Icons.Default.CloudSync,
        tag = "settings_cat_backup"
    ),
    ABOUT(
        title = "About",
        rawSubtitle = "Version $APP_VERSION_DISPLAY · Developer · Audio Engine",
        icon = Icons.Default.Info,
        tag = "settings_cat_about"
    );

    val subtitle: String
        get() = if (this == ABOUT) "Version $APP_VERSION_DISPLAY · Developer · Audio Engine" else rawSubtitle
}


@androidx.compose.runtime.Composable
internal fun SettingsCategory.localizedTitle(): String = stringResource(when (this) {
    SettingsCategory.WAVTAPE_JAM -> R.string.jam_title
    SettingsCategory.ACCOUNTS_CONNECTIONS -> R.string.settings_accounts
    SettingsCategory.THEMES_APP_UI -> R.string.settings_appearance
    SettingsCategory.MUSIC_PLAYBACK -> R.string.settings_playback
    SettingsCategory.OTHER_SETTINGS -> R.string.settings_other
    SettingsCategory.DOWNLOADS -> R.string.downloads
    SettingsCategory.BACKUP_RESTORE -> R.string.settings_backup
    SettingsCategory.ABOUT -> R.string.settings_about
})
