package com.example.ui.components

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.data.importer.PortablePlaylist
import com.example.data.importer.WAVTAPE_PLAYLIST_MIME
import com.example.data.importer.portableM3u
import com.example.data.local.PlaylistWithTracks
import com.example.data.local.SmartRules
import com.example.performance.AppDispatchers
import com.example.ui.theme.LocalAppColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun SharePlaylistDialog(playlist: PlaylistWithTracks, rules: SmartRules?, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = LocalAppColors.current
    var includeSnapshot by remember { mutableStateOf(true) }
    var sharing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun share(extension: String?, mime: String) {
        if (sharing) return
        sharing = true
        error = null
        scope.launch {
            try {
                val intent = withContext(AppDispatchers.Io) {
                    val portable = PortablePlaylist.from(playlist, rules, includeSnapshot || extension != "wavtape")
                    val content = when (extension) {
                        "wavtape" -> portable.encode()
                        "m3u8" -> requireNotNull(portableM3u(playlist.musicTracks)) { "No compatible public audio links to export." }
                        else -> portable.readable().also {
                            require(it.length <= 120_000) { "This track list is too large to send as text. Share the playlist file instead." }
                        }
                    }
                    Intent(Intent.ACTION_SEND).apply {
                        type = mime
                        putExtra(Intent.EXTRA_SUBJECT, portable.title)
                        if (extension == null) putExtra(Intent.EXTRA_TEXT, content)
                        else {
                            val folder = File(context.cacheDir, "shared-playlists").apply { mkdirs() }
                            folder.listFiles().orEmpty().sortedByDescending(File::lastModified).drop(11).forEach(File::delete)
                            val name = portable.title.filter { it.isLetterOrDigit() || it == ' ' }.trim().take(60).ifBlank { "Playlist" }
                            val file = File.createTempFile("$name-", ".$extension", folder)
                            try { file.writeText(content) } catch (error: Exception) { file.delete(); throw error }
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData = ClipData.newUri(context.contentResolver, portable.title, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    }
                }
                context.startActivity(Intent.createChooser(intent, "Share Playlist"))
                dismiss()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.message ?: "Could not share this playlist." }
            finally { sharing = false }
        }
    }
    AlertDialog(onDismissRequest = { if (!sharing) dismiss() }, containerColor = colors.scaffoldBackground,
        shape = RoundedCornerShape(24.dp), title = { Text("Share Playlist") },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(playlist.playlist.title)
                if (rules != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(includeSnapshot, { includeSnapshot = it })
                    Text("Include current tracks in the WavTape file")
                }
                TextButton({ share("wavtape", WAVTAPE_PLAYLIST_MIME) }, enabled = !sharing) { Text("WavTape playlist file") }
                TextButton({ share("m3u8", "application/vnd.apple.mpegurl") }, enabled = !sharing && playlist.musicTracks.isNotEmpty()) {
                    Text("M3U8 · public audio links")
                }
                TextButton({ share(null, "text/plain") }, enabled = !sharing && playlist.musicTracks.isNotEmpty()) { Text("Readable track list") }
                error?.let { Text(it, color = colors.textSecondary) }
            }
        },
        confirmButton = { TextButton(dismiss, enabled = !sharing) { Text("Done") } })
}

@Composable
internal fun ImportPortablePlaylistDialog(
    playlist: PortablePlaylist,
    progress: Int?,
    error: String?,
    dismiss: () -> Unit,
    accept: (Boolean) -> Unit
) {
    val colors = LocalAppColors.current
    var dynamic by remember(playlist) { mutableStateOf(playlist.rules != null) }
    AlertDialog(onDismissRequest = dismiss, containerColor = colors.scaffoldBackground,
        shape = RoundedCornerShape(24.dp), title = { Text("Import Playlist") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(playlist.title)
                Text("${playlist.tracks.size} tracks")
                if (playlist.description.isNotBlank()) Text(playlist.description)
                if (playlist.rules != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(dynamic, { dynamic = it }, enabled = progress == null)
                    Text("Import as a smart playlist")
                }
                if (progress != null) Text("Checked $progress of ${playlist.tracks.distinct().size} unique tracks")
                else playlist.tracks.take(10).forEach { track ->
                    Text(listOf(track.title, track.artist).filter(String::isNotEmpty).joinToString(" — "))
                }
                error?.let { Text(it, color = colors.textSecondary) }
            }
        },
        confirmButton = {
            TextButton({ accept(dynamic) }, enabled = progress == null) { Text("Import") }
        },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } })
}
