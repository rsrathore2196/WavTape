package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.LocalAudioEntry
import com.example.data.local.LocalAudioGroup
import com.example.data.local.LocalMusicCatalog
import com.example.data.local.PlaylistEntity
import com.example.data.model.MusicTrack
import com.example.ui.components.AddToPlaylistDialog
import com.example.ui.components.TrackListItem
import kotlinx.coroutines.launch

@Composable
internal fun LocalLibraryScreen(
    modifier: Modifier,
    playingId: String?,
    liked: Set<String>,
    playlists: List<PlaylistEntity>,
    onPlay: (MusicTrack, List<MusicTrack>) -> Unit,
    onQueue: (MusicTrack, Boolean) -> Unit,
    onFavorite: (MusicTrack) -> Unit,
    onAddToPlaylist: (Long, MusicTrack) -> Unit,
    onCreatePlaylist: () -> Unit
) {
    val context = LocalContext.current
    val catalog = remember(context) { LocalMusicCatalog.get(context) }
    val scope = rememberCoroutineScope()
    val scanned by catalog.revision.collectAsStateWithLifecycle()
    val busy by catalog.scanning.collectAsStateWithLifecycle()
    val count by catalog.count.collectAsStateWithLifecycle(0)
    val lifecycle = LocalLifecycleOwner.current
    var allowed by remember { mutableStateOf(catalog.hasMediaPermission()) }
    val access = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        catalog.requestRefresh()
    }
    var notice by remember { mutableStateOf("") }
    val chooseFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            notice = if (catalog.addFolder(uri)) "" else "Couldn’t read that folder."
        }
    }
    val chooseFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val entry = catalog.open(uri)
            if (entry == null) notice = "Couldn’t open this audio file."
            else onPlay(entry.track(), listOf(entry.track()))
        }
    }
    androidx.compose.runtime.DisposableEffect(lifecycle, catalog) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                allowed = catalog.hasMediaPermission()
                catalog.requestRefresh()
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }

    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("Tracks") }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var sort by rememberSaveable { mutableStateOf("Title") }
    var page by remember(query, category, group, sort) { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<List<LocalAudioEntry>>(emptyList()) }
    var folders by remember { mutableStateOf<List<String>>(emptyList()) }
    var groups by remember { mutableStateOf<List<LocalAudioGroup>>(emptyList()) }
    var menu by remember { mutableStateOf<String?>(null) }
    var addSong by remember { mutableStateOf<MusicTrack?>(null) }
    val grouped = category != "Tracks" && group == null
    val grouping = category.takeIf { group != null }.orEmpty()
    BackHandler(group != null) { group = null }

    LaunchedEffect(catalog, query, category, group, sort, page, scanned) {
        folders = catalog.folderUris()
        if (grouped) {
            rows = emptyList()
            groups = catalog.groups(query, category, 65, page * 64)
        } else {
            groups = emptyList()
            rows = catalog.tracks(query, grouping, group.orEmpty(), sort, 65, page * 64)
        }
    }
    val tracks = remember(rows, liked) { rows.take(64).map { row -> row.track().copy(isLiked = row.id in liked) } }
    fun playCollection(shuffle: Boolean) {
        val selectedQuery = query
        val selectedGroup = group.orEmpty()
        val selectedSort = sort
        scope.launch {
            val queue = buildList {
                var offset = 0
                while (true) {
                    val page = catalog.tracks(selectedQuery, grouping, selectedGroup, selectedSort, 256, offset)
                    addAll(page.map(LocalAudioEntry::track))
                    offset += page.size
                    if (page.size < 256) break
                }
            }.distinctBy { it.id }.let { if (shuffle) it.shuffled() else it }
            queue.firstOrNull()?.let { onPlay(it, queue) }
        }
    }

    Column(modifier.padding(horizontal = 16.dp)) {
        OutlinedTextField(query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text("Search local music") })
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (choice in listOf("Tracks", "Albums", "Artists", "Folders")) {
                FilterChip(selected = category == choice, onClick = {
                    category = choice
                    group = null
                }, label = { Text(choice) })
            }
        }
        LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 145.dp)) {
            item {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    if (!allowed) TextButton(onClick = { access.launch(catalog.permission) }) { Text("Allow audio access") }
                    TextButton(onClick = { chooseFolder.launch(null) }) { Text("Add folder") }
                    TextButton(onClick = { chooseFile.launch(arrayOf("audio/*", "application/octet-stream")) }) { Text("Open file") }
                    TextButton(onClick = { catalog.requestRefresh() }) { Text("Rescan") }
                }
                if (busy) Text("Scanning local music…") else Text("$count local tracks")
                if (notice.isNotBlank()) Text(notice)
                if (group != null) TextButton(onClick = { group = null; query = "" }) {
                    Text(group.orEmpty().substringBefore(0x1f.toChar()).ifBlank { "Unsorted" })
                }
                if (!grouped && tracks.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { playCollection(false) }) { Text("Play all") }
                    TextButton(onClick = { playCollection(true) }) { Text("Shuffle") }
                    TextButton(onClick = { sort = when (sort) { "Title" -> "Artist"; "Artist" -> "Recent"; else -> "Title" } }) {
                        Text("Sort by $sort")
                    }
                }
            }
            if (grouped) items(groups.take(64), key = { it.id }) { item ->
                Column(Modifier.fillMaxWidth().clickable { group = item.id; query = "" }.padding(12.dp)) {
                    Text(item.label.ifBlank { "Unsorted" })
                    if (category == "Albums") item.id.substringAfter(0x1f.toChar(), "").takeIf { it.isNotBlank() }
                        ?.let { Text(it) }
                    Text("${item.count} tracks")
                }
            } else items(tracks, key = { it.id }) { track ->
                androidx.compose.foundation.layout.Box {
                    TrackListItem(track, track.id == playingId, showQualityBadge = true,
                        onClick = { onPlay(track, tracks) }, onToggleFavorite = { onFavorite(track) },
                        onMoreClick = { menu = track.id })
                    DropdownMenu(expanded = menu == track.id, onDismissRequest = { menu = null }) {
                        DropdownMenuItem(text = { Text("Play next") }, onClick = { onQueue(track, true); menu = null })
                        DropdownMenuItem(text = { Text("Add to queue") }, onClick = { onQueue(track, false); menu = null })
                        DropdownMenuItem(text = { Text("Add to playlist") }, onClick = { addSong = track; menu = null })
                    }
                }
            }
            if (page > 0 || (if (grouped) groups.size else rows.size) > 64) item {
                Row {
                    TextButton(onClick = { page-- }, enabled = page > 0) { Text("Previous page") }
                    TextButton(onClick = { page++ }, enabled = (if (grouped) groups.size else rows.size) > 64) { Text("Next page") }
                }
            }
            if (category == "Folders" && group == null && folders.isNotEmpty()) item {
                for (uri in folders) {
                    TextButton(onClick = { scope.launch { catalog.removeFolder(uri) } }) {
                        Text("Remove ${android.net.Uri.parse(uri).lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':').orEmpty()}")
                    }
                }
            }
        }
    }
    addSong?.let { track ->
        AddToPlaylistDialog(track, playlists,
            onPlaylistSelected = { playlist -> onAddToPlaylist(playlist, track); addSong = null },
            onCreateNewPlaylist = { addSong = null; onCreatePlaylist() },
            onDismiss = { addSong = null })
    }
}
