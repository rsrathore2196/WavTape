package com.example.ui.screens.settings

import com.example.ui.theme.accentTextStyle

import com.example.ui.theme.clearGlassSurfaces
import androidx.compose.material3.LocalTextStyle
import com.example.ui.theme.AccentButton
import com.example.ui.theme.AccentRadioButton
import com.example.ui.theme.onAccentGradient
import com.example.ui.theme.brandGradient
import com.example.ui.theme.brandGradientMask
import android.content.res.Configuration
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.BackupRestoreManager
import com.example.data.local.MusicDatabase
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.SettingsGlassInset
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.liquidGlassCard
import com.example.ui.theme.liquidGlassPill
import com.example.ui.theme.liquidGlassSwitchColors
import com.example.ui.theme.bouncyClickable
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import java.io.File

@Composable
fun BackupRestorePage(
    isDarkMode: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val database = remember(context) { suspend { withContext(Dispatchers.IO) { MusicDatabase.getDatabase(context) } } }

    val appColors = LocalAppColors.current
    val cardBg = appColors.cardBackground
    val cardBorder = appColors.cardBorder
    val accentColor = appColors.primaryAccent
    val isAccentWhite = accentColor == Color.White || (appColors.isAmoled && accentColor == Color.White) || ((0.299 * accentColor.red + 0.587 * accentColor.green + 0.114 * accentColor.blue) > 0.82f)
    val btnContainerColor = if (isAccentWhite) Color.White else accentColor
    val btnContentColor = appColors.onAccentGradient
    val folderLabel = remember(appColors) { appColors.brandGradient(appColors.clearGlassSurfaces()) }

    // Auto backup switch: DEFAULT IS FALSE (off)
    var autoBackupEnabled by remember {
        mutableStateOf(BackupRestoreManager.isAutoBackupEnabled(context))
    }

    // Auto backup location path
    var autoBackupLocation by remember {
        mutableStateOf(BackupRestoreManager.getAutoBackupLocation(context))
    }

    // Last backup info & available backups
    var lastBackupInfo by remember { mutableStateOf<BackupRestoreManager.BackupInfo?>(null) }
    var availableBackups by remember { mutableStateOf<List<BackupRestoreManager.BackupInfo>>(emptyList()) }

    var isCreatingBackup by remember { mutableStateOf(false) }
    var isRestoringBackup by remember { mutableStateOf(false) }
    var statusNotification by remember { mutableStateOf<String?>(null) }
    var selectedBackupToRestore by remember { mutableStateOf<BackupRestoreManager.BackupInfo?>(null) }
    var selectedRestoreMode by remember { mutableStateOf(BackupRestoreManager.RestoreMode.MERGE) }
    var backupToConfirmReplace by remember { mutableStateOf<BackupRestoreManager.BackupInfo?>(null) }

    val refreshJob = remember { arrayOfNulls<Job>(1) }
    fun refreshBackups() {
        refreshJob[0]?.cancel()
        refreshJob[0] = coroutineScope.launch {
            val (latest, backups) = withContext(Dispatchers.IO) {
                BackupRestoreManager.getLastBackupInfo(context) to BackupRestoreManager.getAvailableBackups(context)
            }
            lastBackupInfo = latest
            availableBackups = backups
            autoBackupEnabled = BackupRestoreManager.isAutoBackupEnabled(context)
            autoBackupLocation = BackupRestoreManager.getAutoBackupLocation(context)
        }
    }

    val backupFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) coroutineScope.launch {
            try {
                withContext(com.example.performance.AppDispatchers.Io) {
                    context.contentResolver.takePersistableUriPermission(uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
                autoBackupLocation = uri.toString()
                BackupRestoreManager.setAutoBackupLocation(context, autoBackupLocation)
                refreshBackups()
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { statusNotification = "Could not keep access to the selected backup folder. Please choose it again." }
        }
    }

    // Storage permission state & flow
    var showPermissionRationaleDialog by remember { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        BackupRestoreManager.setAskedStoragePermission(context, true)
        val isGranted = BackupRestoreManager.isStoragePermissionGranted(context)
        if (isGranted) {
            pendingAction?.invoke()
            pendingAction = null
            refreshBackups()
        } else {
            // Even if general permission was denied, try running the requested action or SAF fallback
            pendingAction?.invoke()
            pendingAction = null
            refreshBackups()
        }
    }

    fun executeWithStoragePermission(action: () -> Unit) {
        val hasAsked = BackupRestoreManager.hasAskedStoragePermission(context)
        val isGranted = BackupRestoreManager.isStoragePermissionGranted(context)

        if (isGranted) {
            action()
        } else if (!hasAsked) {
            // First time using backup or restore: ask user for storage permission!
            pendingAction = action
            showPermissionRationaleDialog = true
        } else {
            action()
        }
    }

    // Document Picker launcher to restore ANY backup file from phone storage
    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            isRestoringBackup = true
            statusNotification = null
            coroutineScope.launch {
                val summary = BackupRestoreManager.restoreFromUri(context, database(), uri)
                isRestoringBackup = false
                statusNotification = summary.message
                refreshBackups()
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshBackups()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        // 1. Create Backup Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = true)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsOptionIcon(Icons.Default.Backup)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Create Backup",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = appColors.textPrimary
                        )
                        Text(
                            text = "Export playlists, library tracks & user preferences to storage",
                            fontSize = 11.5.sp,
                            color = appColors.textMuted
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                AccentButton(
                    onClick = {
                        executeWithStoragePermission {
                            isCreatingBackup = true
                            statusNotification = null
                            coroutineScope.launch {
                                val result = BackupRestoreManager.createBackup(context, database())
                                isCreatingBackup = false
                                if (result.isSuccess) {
                                    val info = result.getOrNull()
                                    statusNotification = "✓ Backup saved to phone storage: ${info?.fileName} (${info?.playlistsCount} playlists, ${info?.tracksCount} tracks)"
                                    refreshBackups()
                                } else {
                                    statusNotification = "Failed to create backup: ${result.exceptionOrNull()?.message}"
                                }
                            }
                        }
                    },
                    enabled = !isCreatingBackup,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = btnContainerColor,
                        contentColor = btnContentColor,
                        disabledContainerColor = btnContainerColor.copy(alpha = 0.5f),
                        disabledContentColor = btnContentColor.copy(alpha = 0.5f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .testTag("button_create_backup")
                ) {
                    if (isCreatingBackup) {
                        CircularProgressIndicator(
                            color = btnContentColor,
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Saving Backup...",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = btnContentColor
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Save,
                            contentDescription = null,
                            tint = btnContentColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Create Backup Now",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = btnContentColor
                        )
                    }
                }

                // Last backup details if available
                lastBackupInfo?.let { info ->
                    Spacer(modifier = Modifier.height(12.dp))
                    SettingsGlassInset(
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "LAST BACKUP",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp,
                                    color = appColors.textMuted
                                )
                                Text(
                                    text = info.sizeFormatted,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    style = accentTextStyle()
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = info.formattedDate,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = appColors.textPrimary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "File: ${info.fileName}",
                                fontSize = 11.sp,
                                color = appColors.textMuted
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 2. Auto Backup Option Card (Default OFF)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = true)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp)
                    ) {
                        SettingsOptionIcon(Icons.Default.Sync)
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Auto Backup",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = appColors.textPrimary
                            )
                            Text(
                                text = "Automated backup to phone storage (Default: Off)",
                                fontSize = 11.5.sp,
                                color = appColors.textMuted
                            )
                        }
                    }

                    com.example.ui.theme.AccentSwitch(
                        checked = autoBackupEnabled,
                        onCheckedChange = { isChecked ->
                            if (isChecked) {
                                executeWithStoragePermission {
                                    autoBackupEnabled = true
                                    BackupRestoreManager.setAutoBackupEnabled(context, true)
                                }
                            } else {
                                autoBackupEnabled = false
                                BackupRestoreManager.setAutoBackupEnabled(context, false)
                            }
                        },
                        colors = liquidGlassSwitchColors(appColors),
                        modifier = Modifier.testTag("switch_auto_backup")
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 3. Auto Backup Location Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = true)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsOptionIcon(Icons.Default.Folder)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Backup Storage Folder",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = appColors.textPrimary
                        )
                        Text(
                            text = "Folder location in phone storage",
                            fontSize = 11.5.sp,
                            color = appColors.textMuted
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                SettingsGlassInset(
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = remember(autoBackupLocation) { formatBackupLocationForDisplay(autoBackupLocation) },
                            fontSize = 12.sp,
                            color = appColors.textPrimary,
                            modifier = Modifier.weight(1f)
                        )

                        TextButton(
                            onClick = {
                                backupFolderPicker.launch(autoBackupLocation.takeIf { it.startsWith("content://") }?.let(android.net.Uri::parse))
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.DriveFileMove,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp).brandGradientMask(folderLabel)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "CHANGE",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                style = LocalTextStyle.current.copy(brush = folderLabel.brush())
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 4. Restore Backup Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = true)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsOptionIcon(Icons.Default.Restore)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Restore Backup",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = appColors.textPrimary
                        )
                        Text(
                            text = "Recover playlists and tracks directly into your music library",
                            fontSize = 11.5.sp,
                            color = appColors.textMuted
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Primary restore option: Pick ANY backup file from phone storage
                AccentButton(
                    onClick = {
                        executeWithStoragePermission {
                            openDocumentLauncher.launch(
                                arrayOf(
                                    "application/json",
                                    "application/octet-stream",
                                    "text/plain",
                                    "*/*"
                                )
                            )
                        }
                    },
                    enabled = !isRestoringBackup,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = btnContainerColor,
                        contentColor = btnContentColor,
                        disabledContainerColor = btnContainerColor.copy(alpha = 0.5f),
                        disabledContentColor = btnContentColor.copy(alpha = 0.5f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .testTag("button_restore_file_picker")
                ) {
                    if (isRestoringBackup) {
                        CircularProgressIndicator(
                            color = btnContentColor,
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Restoring Backup...",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = btnContentColor
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.UploadFile,
                            contentDescription = null,
                            tint = btnContentColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Restore Backup Now",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = btnContentColor
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                if (availableBackups.isEmpty()) {
                    Text(
                        text = "No automatic backup files detected in Downloads/WavTapeBackup. You can tap the button above to pick a backup file from anywhere in phone storage, or create a backup first.",
                        fontSize = 12.sp,
                        color = appColors.textMuted,
                        lineHeight = 16.sp
                    )
                } else {
                    Text(
                        text = "DETECTED BACKUP FILES IN PHONE STORAGE:",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        color = appColors.textMuted
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    availableBackups.take(5).forEach { backup ->
                        SettingsGlassInset(
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    executeWithStoragePermission {
                                        selectedBackupToRestore = backup
                                    }
                                }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = backup.fileName,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = appColors.textPrimary
                                    )
                                    Text(
                                        text = "${backup.formattedDate} • ${backup.sizeFormatted} • ${backup.playlistsCount} playlists, ${backup.tracksCount} tracks",
                                        fontSize = 10.5.sp,
                                        color = appColors.textMuted
                                    )
                                }

                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = accentColor.copy(alpha = 0.15f)
                                ) {
                                    Text(
                                        text = "RESTORE",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        style = accentTextStyle(),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Status Notification Banner
        if (statusNotification != null) {
            val isError = statusNotification!!.startsWith("Failed", ignoreCase = true) ||
                statusNotification!!.startsWith("Could not", ignoreCase = true)
            val bannerTint = if (isError) MaterialTheme.colorScheme.error else accentColor
            val bannerIconTint = if (isError) MaterialTheme.colorScheme.error else LiquidGlass.lightContentColor(appColors, accentColor)
            Spacer(modifier = Modifier.height(16.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = bannerTint.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, bannerTint.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Icon(
                        imageVector = if (isError) Icons.Default.Warning else Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = bannerIconTint,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = statusNotification!!,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = appColors.textPrimary
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    // Storage Permission Rationale Dialog (shown on first use)
    if (showPermissionRationaleDialog) {
        if (landscape) {
            com.example.ui.util.LandscapeSettingsDialog(
                onDismissRequest = {
                    showPermissionRationaleDialog = false
                    pendingAction = null
                },
                maxWidth = 540.dp,
                containerColor = LocalAppColors.current.scaffoldBackground,
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Security,
                            contentDescription = null,
                            tint = LiquidGlass.lightContentColor(appColors, accentColor),
                            modifier = Modifier.size(24.dp)
                        )
                        Text(
                            text = "Storage Permission Required",
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp,
                            color = appColors.textPrimary
                        )
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            showPermissionRationaleDialog = false
                            BackupRestoreManager.setAskedStoragePermission(context, true)
                            pendingAction?.invoke()
                            pendingAction = null
                        }
                    ) {
                        Text("Not Now", color = appColors.textSecondary)
                    }
                    AccentButton(
                        onClick = {
                            showPermissionRationaleDialog = false
                            BackupRestoreManager.setAskedStoragePermission(context, true)
                            permissionLauncher.launch(BackupRestoreManager.getRequiredStoragePermissions())
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = btnContainerColor,
                            contentColor = btnContentColor
                        )
                    ) {
                        Text("Grant Permission", fontWeight = FontWeight.Bold, color = btnContentColor)
                    }
                }
            ) {
                Text(
                    text = "To save backup files directly to your phone storage (in Downloads/WavTapeBackup) and restore your music library, WavTape requires storage permission.",
                    fontSize = 13.sp,
                    color = appColors.textMuted,
                    lineHeight = 18.sp
                )
            }
        } else {
            AlertDialog(
                tonalElevation = 0.dp,
                onDismissRequest = {
                    showPermissionRationaleDialog = false
                    pendingAction = null
                },
                containerColor = LocalAppColors.current.scaffoldBackground,
                icon = {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = null,
                        tint = LiquidGlass.lightContentColor(appColors, accentColor),
                        modifier = Modifier.size(28.dp)
                    )
                },
                title = {
                    Text(
                        text = "Storage Permission Required",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = appColors.textPrimary
                    )
                },
                text = {
                    Text(
                        text = "To save backup files directly to your phone storage (in Downloads/WavTapeBackup) and restore your music library, WavTape requires storage permission.",
                        fontSize = 13.sp,
                        color = appColors.textMuted,
                        lineHeight = 18.sp
                    )
                },
                confirmButton = {
                    AccentButton(
                        onClick = {
                            showPermissionRationaleDialog = false
                            BackupRestoreManager.setAskedStoragePermission(context, true)
                            permissionLauncher.launch(BackupRestoreManager.getRequiredStoragePermissions())
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = btnContainerColor,
                            contentColor = btnContentColor
                        )
                    ) {
                        Text("Grant Permission", fontWeight = FontWeight.Bold, color = btnContentColor)
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            showPermissionRationaleDialog = false
                            BackupRestoreManager.setAskedStoragePermission(context, true)
                            // User dismissed rationale, proceed with action (which can fall back to SAF)
                            pendingAction?.invoke()
                            pendingAction = null
                        }
                    ) {
                        Text("Not Now", color = appColors.textSecondary)
                    }
                }
            )
        }
    }

    // Confirm Restore Dialog
    selectedBackupToRestore?.let { backup ->
        val confirmRestoreAction: () -> Unit = {
            val fileToRestore = File(backup.filePath)
            val uriStr = backup.contentUri
            val modeToUse = selectedRestoreMode
            selectedBackupToRestore = null
            if (modeToUse == BackupRestoreManager.RestoreMode.REPLACE) {
                backupToConfirmReplace = backup
            } else {
                isRestoringBackup = true
                statusNotification = null
                coroutineScope.launch {
                    val summary = BackupRestoreManager.restoreBackup(
                        context,
                        database(),
                        backupFile = fileToRestore,
                        uriString = uriStr,
                        mode = BackupRestoreManager.RestoreMode.MERGE
                    )
                    isRestoringBackup = false
                    statusNotification = summary.message
                    refreshBackups()
                }
            }
        }
        if (landscape) {
            com.example.ui.util.LandscapeSettingsDialog(
                onDismissRequest = { selectedBackupToRestore = null },
                maxWidth = 600.dp,
                containerColor = LocalAppColors.current.scaffoldBackground,
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Restore Backup?",
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp,
                            color = appColors.textPrimary
                        )
                        Text(
                            text = "Restore '${backup.fileName}' (${backup.playlistsCount} playlists, ${backup.tracksCount} tracks).",
                            fontSize = 12.sp,
                            color = appColors.textMuted
                        )
                    }
                },
                actions = {
                    TextButton(onClick = { selectedBackupToRestore = null }) {
                        Text("Cancel", color = appColors.textSecondary)
                    }
                    AccentButton(
                        onClick = confirmRestoreAction,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = btnContainerColor,
                            contentColor = btnContentColor
                        )
                    ) {
                        Text(
                            if (selectedRestoreMode == BackupRestoreManager.RestoreMode.MERGE) "Merge Library" else "Continue to Replace...",
                            fontWeight = FontWeight.Bold,
                            color = btnContentColor
                        )
                    }
                }
            ) {
                Text(
                    text = "Choose Restore Mode:",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.5.sp,
                    color = appColors.textPrimary
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { selectedRestoreMode = BackupRestoreManager.RestoreMode.MERGE }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AccentRadioButton(
                            selected = selectedRestoreMode == BackupRestoreManager.RestoreMode.MERGE,
                            onClick = { selectedRestoreMode = BackupRestoreManager.RestoreMode.MERGE }
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Column {
                            Text("Merge with Library (Default)", fontWeight = FontWeight.Medium, fontSize = 12.5.sp, color = appColors.textPrimary)
                            Text("Preserves existing playlists, favorites, and history without overwriting.", fontSize = 11.sp, color = appColors.textMuted)
                        }
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { selectedRestoreMode = BackupRestoreManager.RestoreMode.REPLACE }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AccentRadioButton(
                            selected = selectedRestoreMode == BackupRestoreManager.RestoreMode.REPLACE,
                            onClick = { selectedRestoreMode = BackupRestoreManager.RestoreMode.REPLACE }
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Column {
                            Text("Replace Library", fontWeight = FontWeight.Medium, fontSize = 12.5.sp, color = appColors.textPrimary)
                            Text("Replaces current playlists with the backup (requires explicit confirmation).", fontSize = 11.sp, color = appColors.textMuted)
                        }
                    }
                }
            }
        } else {
            AlertDialog(
                tonalElevation = 0.dp,
                onDismissRequest = { selectedBackupToRestore = null },
                containerColor = LocalAppColors.current.scaffoldBackground,
                title = {
                    Text(
                        text = "Restore Backup?",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = appColors.textPrimary
                    )
                },
                text = {
                    Column {
                        Text(
                            text = "Restore '${backup.fileName}' (${backup.playlistsCount} playlists, ${backup.tracksCount} tracks).",
                            fontSize = 13.sp,
                            color = appColors.textPrimary,
                            lineHeight = 18.sp
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Choose Restore Mode:",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            color = appColors.textPrimary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedRestoreMode = BackupRestoreManager.RestoreMode.MERGE },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AccentRadioButton(
                                selected = selectedRestoreMode == BackupRestoreManager.RestoreMode.MERGE,
                                onClick = { selectedRestoreMode = BackupRestoreManager.RestoreMode.MERGE }
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Column {
                                Text("Merge with Library (Default)", fontWeight = FontWeight.Medium, fontSize = 13.sp, color = appColors.textPrimary)
                                Text("Preserves existing playlists, favorites, and history without overwriting.", fontSize = 11.sp, color = appColors.textMuted)
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedRestoreMode = BackupRestoreManager.RestoreMode.REPLACE },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AccentRadioButton(
                                selected = selectedRestoreMode == BackupRestoreManager.RestoreMode.REPLACE,
                                onClick = { selectedRestoreMode = BackupRestoreManager.RestoreMode.REPLACE }
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Column {
                                Text("Replace Library", fontWeight = FontWeight.Medium, fontSize = 13.sp, color = appColors.textPrimary)
                                Text("Replaces current playlists with the backup (requires explicit confirmation).", fontSize = 11.sp, color = appColors.textMuted)
                            }
                        }
                    }
                },
                confirmButton = {
                    AccentButton(
                        onClick = confirmRestoreAction,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = btnContainerColor,
                            contentColor = btnContentColor
                        )
                    ) {
                        Text(
                            if (selectedRestoreMode == BackupRestoreManager.RestoreMode.MERGE) "Merge Library" else "Continue to Replace...",
                            fontWeight = FontWeight.Bold,
                            color = btnContentColor
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { selectedBackupToRestore = null }) {
                        Text("Cancel", color = appColors.textSecondary)
                    }
                }
            )
        }
    }

    // Explicit Replace Confirmation Dialog
    backupToConfirmReplace?.let { backup ->
        val executeReplace: () -> Unit = {
            val fileToRestore = File(backup.filePath)
            val uriStr = backup.contentUri
            backupToConfirmReplace = null
            isRestoringBackup = true
            statusNotification = null
            coroutineScope.launch {
                val summary = BackupRestoreManager.restoreBackup(
                    context,
                    database(),
                    backupFile = fileToRestore,
                    uriString = uriStr,
                    mode = BackupRestoreManager.RestoreMode.REPLACE,
                    confirmReplace = true
                )
                isRestoringBackup = false
                statusNotification = summary.message
                refreshBackups()
            }
        }
        if (landscape) {
            com.example.ui.util.LandscapeSettingsDialog(
                onDismissRequest = { backupToConfirmReplace = null },
                maxWidth = 540.dp,
                containerColor = LocalAppColors.current.scaffoldBackground,
                title = {
                    Text(
                        text = "Confirm Library Replacement",
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                },
                actions = {
                    TextButton(onClick = { backupToConfirmReplace = null }) {
                        Text("Cancel", color = appColors.textSecondary)
                    }
                    Button(
                        onClick = executeReplace,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    ) {
                        Text("Permanently Replace", fontWeight = FontWeight.Bold)
                    }
                }
            ) {
                Text(
                    text = "WARNING: Replacing your library will delete your current playlists and overwrite existing library entries with '${backup.fileName}'.\n\nThis operation cannot be undone. Are you completely sure?",
                    fontSize = 13.sp,
                    color = appColors.textMuted,
                    lineHeight = 18.sp
                )
            }
        } else {
            AlertDialog(
                tonalElevation = 0.dp,
                onDismissRequest = { backupToConfirmReplace = null },
                containerColor = LocalAppColors.current.scaffoldBackground,
                title = {
                    Text(
                        text = "Confirm Library Replacement",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                },
                text = {
                    Text(
                        text = "WARNING: Replacing your library will delete your current playlists and overwrite existing library entries with '${backup.fileName}'.\n\nThis operation cannot be undone. Are you completely sure?",
                        fontSize = 13.sp,
                        color = appColors.textMuted,
                        lineHeight = 18.sp
                    )
                },
                confirmButton = {
                    Button(
                        onClick = executeReplace,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    ) {
                        Text("Permanently Replace", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { backupToConfirmReplace = null }) {
                        Text("Cancel", color = appColors.textSecondary)
                    }
                }
            )
        }
    }
}

internal fun formatBackupLocationForDisplay(location: String): String {
    if (!location.startsWith("content://")) return location
    return try {
        val uri = Uri.parse(location)
        val docId = DocumentsContract.getTreeDocumentId(uri)
        val parts = docId.split(':', limit = 2)
        if (parts.size == 2) {
            val volume = if (parts[0].equals("primary", ignoreCase = true)) "Internal Storage" else parts[0]
            val subPath = parts[1].trim('/')
            if (subPath.isEmpty()) volume else "$volume/$subPath"
        } else {
            docId.ifBlank { location }
        }
    } catch (_: Exception) {
        Uri.decode(location)
    }
}
