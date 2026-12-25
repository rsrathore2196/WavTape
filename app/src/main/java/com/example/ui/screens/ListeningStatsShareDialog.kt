package com.example.ui.screens

import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import android.content.res.Configuration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.data.local.UserProfilePreferences
import com.example.performance.AppDispatchers
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.popupOutline
import com.example.ui.util.ListeningStatsImage
import com.example.ui.util.ListeningStatsImageRequest
import com.example.ui.util.landscapeDialogSafePadding
import com.example.ui.util.rememberAdaptivePopupMetrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun ListeningStatsShareDialog(request: ListeningStatsImageRequest, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val colors = LocalAppColors.current
    val outline = colors.popupOutline()
    val foreground = if (colors.isDark) Color.White else Color.Black
    val scope = rememberCoroutineScope()
    var image by remember(request) { mutableStateOf<File?>(null) }
    var error by remember(request) { mutableStateOf<String?>(null) }
    var retry by remember(request) { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var launching by remember { mutableStateOf(false) }
    var pendingSave by remember { mutableStateOf<File?>(null) }
    fun saveImage(source: File) {
        saving = true; error = null
        scope.launch {
            try {
                ListeningStatsImage.saveToGallery(app, source, "WavTape-" + request.period.label + "-Stats.png")
                Toast.makeText(context, "Stats image saved to Gallery", Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { error = "The image couldn't be saved to Gallery. Please retry." }
            finally { saving = false }
        }
    }
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val source = pendingSave; pendingSave = null
        if (granted && source != null) saveImage(source)
        else { saving = false; error = "Storage permission is needed to save the image to Gallery." }
    }
    LaunchedEffect(request, retry) {
        image = null; error = null
        try {
            val name = withContext(AppDispatchers.Io) { UserProfilePreferences.getUserProfile(app).name }
            image = ListeningStatsImage.create(app, request, name)
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { error = "The stats image couldn't be created. Please retry." }
    }
    val config = LocalConfiguration.current
    val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
    val previewRequest = remember(context, image) {
        image?.let { ImageRequest.Builder(context).data(it).allowHardware(true)
            .interceptorDispatcher(AppDispatchers.Io).fetcherDispatcher(AppDispatchers.Io)
            .decoderDispatcher(AppDispatchers.CpuBounded).build() }
    }
    val saveAction: () -> Unit = {
        image?.let { source ->
            if (Build.VERSION.SDK_INT < 29 && androidx.core.content.ContextCompat.checkSelfPermission(context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                pendingSave = source; saving = true
                storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            } else saveImage(source)
        }
    }
    val shareAction: () -> Unit = {
        image?.let { file ->
            scope.launch {
                launching = true
                try {
                    val intent = withContext(AppDispatchers.Io) { ListeningStatsImage.shareIntent(app, file) }
                    context.startActivity(Intent.createChooser(intent, "Share listening stats"))
                } catch (cancelled: CancellationException) { throw cancelled }
                  catch (_: Exception) { error = "No app is available to share the image." }
                finally { launching = false }
            }
        }
    }
    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        if (landscape) {
            com.example.ui.util.ConfigureLandscapeDialogWindow(clearDim = false, clearElevation = true, edgeToEdge = false)
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (landscape) {
                        Modifier.landscapeDialogSafePadding(minHorizontal = 16.dp, minVertical = 10.dp)
                    } else {
                        Modifier
                            .safeDrawingPadding()
                            .imePadding()
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            val metrics = rememberAdaptivePopupMetrics(maxWidth, maxHeight)
            val useLandscapeLayout = landscape || metrics.isLandscape
            if (useLandscapeLayout) {
                val compactLandscape = metrics.isVeryShort || metrics.isCompactWidth
                val innerPad = if (compactLandscape) 12.dp else 20.dp
                val rowSpacing = if (compactLandscape) 12.dp else 20.dp
                val dialogMaxWidth = metrics.maxDialogWidth(580.dp)
                val dialogMaxHeight = metrics.maxDialogHeight(
                    heightFraction = 0.92f,
                    preferredMax = 440.dp
                )
                val maxPreviewByHeight = (dialogMaxHeight - innerPad * 2).coerceAtLeast(0.dp)
                val maxPreviewByWidth = ((dialogMaxWidth - innerPad * 2 - rowSpacing) * 0.42f)
                    .coerceAtLeast(0.dp) * (16f / 9f)
                val landscapePreviewHeight = minOf(
                    maxPreviewByHeight,
                    maxPreviewByWidth,
                    380.dp
                ).coerceAtLeast(0.dp)

                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = colors.scaffoldBackground,
                    border = outline,
                    modifier = Modifier
                        .widthIn(max = dialogMaxWidth)
                        .fillMaxWidth()
                        .heightIn(max = dialogMaxHeight)
                        .testTag("listening_stats_share_popup")
                ) {
                    Row(
                        modifier = Modifier.padding(innerPad),
                        horizontalArrangement = Arrangement.spacedBy(rowSpacing),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .height(landscapePreviewHeight)
                                .aspectRatio(9f / 16f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(request.palette.background.first()),
                            contentAlignment = Alignment.Center
                        ) {
                            if (previewRequest != null) AsyncImage(
                                previewRequest, "Listening stats image preview",
                                contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()
                            ) else if (error == null) CircularProgressIndicator(Modifier.size(28.dp), color = colors.primaryAccent)
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(if (compactLandscape) 8.dp else 12.dp)
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Share the stats", Modifier.weight(1f), color = foreground,
                                    style = if (compactLandscape) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                IconButton(onClick = onDismiss, enabled = !saving, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.Default.Close, "Close", tint = foreground)
                                }
                            }
                            error?.let { message ->
                                Text(message, color = foreground, style = MaterialTheme.typography.bodySmall)
                                if (image == null) TextButton(onClick = { retry++ }) { Text("Retry", color = foreground) }
                            }
                            OutlinedButton(
                                onClick = saveAction,
                                enabled = image != null && !saving && !launching,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 44.dp)
                                    .testTag("save_stats_image"),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = foreground),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = if (compactLandscape) 10.dp else 12.dp)
                            ) {
                                Icon(Icons.Default.Download, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (saving) "Saving…" else "Save image", maxLines = 1)
                            }
                            com.example.ui.theme.AccentButton(
                                onClick = shareAction,
                                enabled = image != null && !saving && !launching,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 44.dp)
                                    .testTag("share_stats_image"),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = colors.primaryAccent, contentColor = colors.onPrimaryAccent),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = if (compactLandscape) 10.dp else 12.dp)
                            ) {
                                Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Share", maxLines = 1)
                            }
                        }
                    }
                }
            } else {
                val compactPortrait = metrics.isCompact
                val innerPad = if (metrics.isVeryShort) 12.dp else if (compactPortrait) 14.dp else 20.dp
                val spacing = if (metrics.isVeryShort) 8.dp else if (compactPortrait) 9.dp else 12.dp
                val dialogMaxWidth = metrics.maxDialogWidth(400.dp)
                val dialogMaxHeight = metrics.maxDialogHeight(
                    heightFraction = 0.88f,
                    preferredMax = 680.dp
                )
                val rawPreviewHeight = metrics.availableHeight * when {
                    metrics.isVeryShort -> 0.40f
                    compactPortrait -> 0.44f
                    else -> 0.50f
                }
                val maxPreviewByHeight = (dialogMaxHeight - innerPad * 2 - 110.dp).coerceAtLeast(0.dp)
                val maxPreviewByWidth = (dialogMaxWidth - innerPad * 2).coerceAtLeast(0.dp) * (16f / 9f)
                val effectivePreviewHeight = minOf(
                    rawPreviewHeight,
                    maxPreviewByHeight,
                    maxPreviewByWidth,
                    380.dp
                ).coerceAtLeast(0.dp)

                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = colors.scaffoldBackground,
                    border = outline,
                    modifier = Modifier
                        .widthIn(max = dialogMaxWidth)
                        .fillMaxWidth()
                        .heightIn(max = dialogMaxHeight)
                        .testTag("listening_stats_share_popup")
                ) {
                    Column(
                        Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(innerPad),
                        verticalArrangement = Arrangement.spacedBy(spacing),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Share the stats", Modifier.weight(1f), color = foreground,
                                style = if (compactPortrait) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold)
                            IconButton(onClick = onDismiss, enabled = !saving, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Default.Close, "Close", tint = foreground)
                            }
                        }
                        Box(Modifier.height(effectivePreviewHeight).aspectRatio(9f / 16f)
                            .clip(RoundedCornerShape(12.dp)).background(request.palette.background.first()),
                            contentAlignment = Alignment.Center) {
                            if (previewRequest != null) AsyncImage(previewRequest, "Listening stats image preview",
                                contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                            else if (error == null) CircularProgressIndicator(Modifier.size(28.dp), color = colors.primaryAccent)
                        }
                        error?.let { message ->
                            Text(message, color = foreground, style = MaterialTheme.typography.bodySmall)
                            if (image == null) TextButton(onClick = { retry++ }) { Text("Retry", color = foreground) }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(onClick = saveAction, enabled = image != null && !saving && !launching,
                                modifier = Modifier.weight(1f).heightIn(min = 44.dp).testTag("save_stats_image"),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = foreground),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = if (compactPortrait) 10.dp else 12.dp)) {
                                Icon(Icons.Default.Download, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (saving) "Saving…" else "Save image", maxLines = 1)
                            }
                            com.example.ui.theme.AccentButton(onClick = shareAction, enabled = image != null && !saving && !launching,
                                modifier = Modifier.weight(1f).heightIn(min = 44.dp).testTag("share_stats_image"),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = colors.primaryAccent, contentColor = colors.onPrimaryAccent),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = if (compactPortrait) 10.dp else 12.dp)) {
                                Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Share", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}
