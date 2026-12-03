package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.data.local.LocalAudioEntry
import com.example.data.local.LocalAudioFilter
import com.example.data.local.LocalAudioGroup
import com.example.data.local.LocalMusicCatalog
import com.example.data.local.PlaylistEntity
import com.example.data.model.MusicTrack
import com.example.ui.components.AddToPlaylistDialog
import com.example.ui.components.TrackListItem
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.bouncyClickable
import com.example.ui.theme.rememberLiquidGlassPill
import com.example.ui.util.rememberOptimizedImageRequest
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest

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
    val incomplete by catalog.scanIncomplete.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current
    var allowed by remember { mutableStateOf(catalog.hasMediaPermission()) }
    val access = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        catalog.requestRefresh()
    }
    var notice by remember { mutableStateOf("") }
    var loadingQueue by remember { mutableStateOf<Job?>(null) }
    var preparing by remember { mutableStateOf(false) }
    val chooseFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            notice = if (catalog.addFolder(uri)) "" else "Couldn’t read that folder."
        }
    }
    val chooseFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            loadingQueue?.cancel()
            preparing = false
            loadingQueue = scope.launch {
                val entry = catalog.open(uri)
                if (entry == null) notice = "Couldn’t open this audio file."
                else onPlay(entry.track(), listOf(entry.track()))
            }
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
    var sort by rememberSaveable { mutableStateOf("Auto") }
    var musicOnly by rememberSaveable { mutableStateOf(false) }
    var duration by rememberSaveable { mutableIntStateOf(0) }
    var excluded by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val filter = LocalAudioFilter(musicOnly, duration * 1000L, excludedFolders = excluded)
    var page by rememberSaveable(query, category, group, sort, musicOnly, duration, excluded) { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    var count by remember { mutableIntStateOf(0) }
    var preferencesLoaded by rememberSaveable { mutableStateOf(false) }
    var filterMenu by remember { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var missingFolders by remember { mutableStateOf(emptySet<String>()) }
    var rows by remember { mutableStateOf<List<LocalAudioEntry>>(emptyList()) }
    var folders by remember { mutableStateOf<List<String>>(emptyList()) }
    var groups by remember { mutableStateOf<List<LocalAudioGroup>>(emptyList()) }
    var menu by remember { mutableStateOf<String?>(null) }
    var addSong by remember { mutableStateOf<MusicTrack?>(null) }
    val grouped = category != "Tracks" && group == null
    val grouping = category.takeIf { group != null }.orEmpty()
    val ordering = if (sort == "Auto") { if (grouping == "Albums") "Track order" else "Title" } else sort
    BackHandler(group != null) { group = null }

    LaunchedEffect(catalog) {
        if (!preferencesLoaded) {
            val saved = catalog.preferences()
            sort = saved.sort
            musicOnly = saved.musicOnly
            duration = saved.minimumSeconds
            excluded = ArrayList(saved.excludedFolders)
            preferencesLoaded = true
        }
    }
    LaunchedEffect(preferencesLoaded, sort, musicOnly, duration, excluded) {
        if (preferencesLoaded) catalog.rememberPreferences(
            LocalMusicCatalog.LocalLibraryPreferences(sort, musicOnly, duration, excluded.toSet()))
    }

    LaunchedEffect(catalog, query, category, group, ordering, page, scanned, filter, allowed) {
        folders = catalog.folderUris()
        missingFolders = catalog.unavailableFolders()
        count = catalog.count(query, grouping, group.orEmpty(), filter)
        if (grouped) {
            rows = emptyList()
            groups = catalog.groups(query, category, 65, page * 64, filter)
            if (groups.isEmpty() && page > 0) page = 0
        } else {
            groups = emptyList()
            rows = catalog.tracks(query, grouping, group.orEmpty(), ordering, 65, page * 64, filter)
            if (rows.isEmpty() && page > 0) page = 0
        }
    }
    LaunchedEffect(catalog, category, group, query, page) {
        snapshotFlow {
            val rowIds = if (grouped) groups.associate { it.id to it.coverCandidate }
                else rows.associate { it.id to it.id.takeIf { _ -> it.embeddedArtwork } }
            listState.layoutInfo.visibleItemsInfo.mapNotNull { rowIds[it.key] }.distinct()
        }.collectLatest { visible -> catalog.loadVisibleArtwork(visible) }
    }
    val tracks = remember(rows, liked) { rows.take(64).map { row -> row.track().copy(isLiked = row.id in liked) } }
    fun playCollection(shuffle: Boolean, selectedId: String? = null) {
        loadingQueue?.cancel()
        val selectedQuery = query
        val selectedGroup = group.orEmpty()
        preparing = true
        loadingQueue = scope.launch {
            try {
                val queue = catalog.collection(selectedQuery, grouping, selectedGroup, ordering, filter, shuffle)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val selected = if (selectedId == null) queue.firstOrNull() else queue.firstOrNull { it.id == selectedId }
                if (selected == null) notice = "This local selection is unavailable. Check audio access or rescan."
                else {
                    notice = ""
                    onPlay(selected.copy(isLiked = selected.id in liked), queue)
                }
            } finally {
                if (kotlinx.coroutines.currentCoroutineContext().isActive) preparing = false
            }
        }
    }

    fun changePage(delta: Int) {
        page += delta
        scope.launch { listState.scrollToItem(0) }
    }

    val colors = LocalAppColors.current
    val selectedContent = searchPillContentColor(colors)
    val showPager = page > 0 || (if (grouped) groups.size else rows.size) > 64
    val showFolderActions = category == "Folders" && group == null && folders.isNotEmpty()
    val emptyResults = (if (grouped) groups.isEmpty() else tracks.isEmpty()) && !showPager && !showFolderActions
    val divider = remember(colors.primaryAccent) {
        Brush.horizontalGradient(listOf(Color.Transparent, colors.primaryAccent.copy(alpha = .38f), Color.Transparent))
    }

    Column(modifier.padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text("Search local music", color = colors.textMuted, fontSize = 14.sp) },
            shape = SearchFieldShape,
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = colors.inputBackground,
                unfocusedContainerColor = colors.inputBackground,
                focusedBorderColor = colors.primaryAccent,
                unfocusedBorderColor = Color.Transparent,
                focusedTextColor = colors.textPrimary,
                unfocusedTextColor = colors.textPrimary
            ),
            modifier = Modifier.fillMaxWidth().searchFieldFrame(colors).testTag("local_search_query")
        )
        Row(Modifier.fillMaxWidth().padding(top = 10.dp).selectableGroup().testTag("local_category_pills"),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (choice in listOf("Tracks", "Albums", "Artists", "Folders")) {
                val active = category == choice
                SearchCategoryPill(choice, active, colors, selectedContent, Modifier.weight(1f).semantics {
                    selected = active
                    role = Role.Tab
                }) {
                    category = choice
                    group = null
                }
            }
        }
        Box(Modifier.align(Alignment.CenterHorizontally).fillMaxWidth(.86f).padding(vertical = 10.dp)
            .height(1.dp).background(divider).testTag("local_action_divider"))
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 145.dp),
            verticalArrangement = if (emptyResults) Arrangement.SpaceBetween else Arrangement.Top
        ) {
            item {
                LocalLibraryActionRow {
                    if (!allowed) LocalLibraryActionPill("Allow audio access") { access.launch(catalog.permission) }
                    LocalLibraryActionPill("Add folder") { chooseFolder.launch(null) }
                    LocalLibraryActionPill("Open file") { chooseFile.launch(arrayOf("audio/*", "application/octet-stream")) }
                    LocalLibraryActionPill("Rescan") { catalog.requestRefresh(full = true) }
                }
                if (incomplete || missingFolders.isNotEmpty())
                    Text("Some locations are unavailable. Reconnect storage or add the folder again.")
                if (!busy && count == 0) Text(if (!allowed && folders.isEmpty()) "Allow audio access or add a folder to find local music."
                    else if (query.isNotBlank() || musicOnly || duration > 0 || excluded.isNotEmpty()) "No recordings match these filters."
                    else "No local recordings found.")
                if (preparing) Text("Preparing local queue…")
                if (notice.isNotBlank()) Text(notice)
                if (group != null) TextButton(onClick = { group = null }) {
                    Text(group.orEmpty().substringBefore(0x1f.toChar()).ifBlank { "Unsorted" })
                }
                LocalLibraryActionRow(Modifier.padding(top = 8.dp)) {
                    if (!grouped && tracks.isNotEmpty()) {
                        LocalLibraryActionPill("Play all") { playCollection(false) }
                        LocalLibraryActionPill("Shuffle") { playCollection(true) }
                        Box {
                            LocalLibraryActionPill("Sort by $ordering") { sortMenu = true }
                            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                for (choice in LocalMusicCatalog.SORTS) {
                                    DropdownMenuItem(text = { Text(choice) }, onClick = { sort = choice; sortMenu = false })
                                }
                            }
                        }
                    }
                    Box {
                        LocalLibraryActionPill("Filters") { filterMenu = true }
                        DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {
                            DropdownMenuItem(text = { Text(if (musicOnly) "Include non-music audio" else "Hide non-music audio") },
                                onClick = { musicOnly = !musicOnly; filterMenu = false })
                            for (seconds in listOf(0, 15, 30, 60)) {
                                DropdownMenuItem(text = { Text(if (seconds == 0) "Any duration" else "At least ${seconds}s") },
                                    onClick = { duration = seconds; filterMenu = false })
                            }
                            for (folder in excluded) {
                                DropdownMenuItem(text = { Text("Include $folder") },
                                    onClick = { excluded = ArrayList(excluded - folder); filterMenu = false })
                            }
                        }
                    }
                }
            }
            if (grouped) items(groups.take(64), key = { it.id }) { item ->
                Row(Modifier.fillMaxWidth().clickable {
                    group = item.id
                    scope.launch { listState.scrollToItem(0) }
                }.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (item.artwork.isNotEmpty()) {
                        AsyncImage(rememberOptimizedImageRequest(item.artwork, 128), null, Modifier.size(44.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(item.label.ifBlank { "Unsorted" })
                        if (category == "Albums") item.id.substringAfter(0x1f.toChar(), "").takeIf { it.isNotBlank() }
                            ?.let { Text(it) }
                        Text("${item.count} tracks")
                    }
                    if (category == "Folders" && item.id.isNotBlank()) TextButton(onClick = {
                        excluded = ArrayList(excluded + item.id)
                    }) { Text("Exclude") }
                }
            } else items(tracks, key = { it.id }) { track ->
                Box {
                    TrackListItem(track, track.id == playingId, showQualityBadge = true,
                        onClick = { playCollection(false, track.id) }, onToggleFavorite = { onFavorite(track) },
                        onMoreClick = { menu = track.id })
                    DropdownMenu(expanded = menu == track.id, onDismissRequest = { menu = null }) {
                        DropdownMenuItem(text = { Text("Play next") }, onClick = { onQueue(track, true); menu = null })
                        DropdownMenuItem(text = { Text("Add to queue") }, onClick = { onQueue(track, false); menu = null })
                        DropdownMenuItem(text = { Text("Add to playlist") }, onClick = { addSong = track; menu = null })
                    }
                }
            }
            if (showPager) item {
                Row {
                    TextButton(onClick = { changePage(-1) }, enabled = page > 0) { Text("Previous page") }
                    TextButton(onClick = { changePage(1) }, enabled = (if (grouped) groups.size else rows.size) > 64) { Text("Next page") }
                }
            }
            if (showFolderActions) item {
                for (uri in folders) {
                    TextButton(onClick = { scope.launch { catalog.removeFolder(uri) } }) {
                        Text("Remove ${android.net.Uri.parse(uri).lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':').orEmpty()}")
                    }
                }
            }
            item {
                Text(
                    text = if (busy) "Scanning local music…" else "$count local tracks",
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag("local_track_count"),
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center
                )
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


@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalLibraryActionRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) { content() }
}

@Composable
private fun LocalLibraryActionPill(label: String, onClick: () -> Unit) {
    val colors = LocalAppColors.current
    Box(
        Modifier.heightIn(min = 36.dp).rememberLiquidGlassPill(colors, elevation = 1.dp)
            .bouncyClickable(onClick = onClick).semantics { role = Role.Button }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = colors.textPrimary, style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}
