package com.example.ui.screens

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.MusicOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SortByAlpha
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.TimerOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import com.example.ui.components.TabHeaderScaffold
import com.example.ui.components.TrackListItem
import com.example.ui.screens.settings.SettingsOptionIcon
import com.example.ui.screens.settings.SettingsPickerIconSize
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.popupOutline
import com.example.ui.util.landscapeSafeHorizontalPadding
import com.example.ui.util.rememberOptimizedImageRequest
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun LocalLibraryScreen(
    modifier: Modifier,
    landscape: Boolean,
    topBar: @Composable (@Composable () -> Unit) -> Unit,
    tabs: @Composable () -> Unit,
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
    var searchFocused by remember { mutableStateOf(false) }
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
    val showPager = page > 0 || (if (grouped) groups.size else rows.size) > 64
    val showFolderActions = category == "Folders" && group == null && folders.isNotEmpty()
    val recordingsEmpty = if (grouped) groups.isEmpty() else tracks.isEmpty()
    val emptyResults = recordingsEmpty && !showPager && !showFolderActions
    val showAccessPrompt = !allowed && folders.isEmpty() && emptyResults && count == 0
    val requestAudioAccess = { access.launch(catalog.permission) }
    val emptyMessage = if (query.isNotBlank() || musicOnly || duration > 0 || excluded.isNotEmpty())
        "No recordings match these filters." else "No local recordings found."
    var pageCenterY by remember { mutableFloatStateOf(Float.POSITIVE_INFINITY) }
    var recordingsTop by remember { mutableFloatStateOf(0f) }
    // Keep the centered state clear of the search controls on short viewports.
    val inlineEmptyState = showFolderActions || recordingsTop + with(LocalDensity.current) { 24.dp.toPx() } > pageCenterY
    val showEmptyState = showAccessPrompt || !busy && recordingsEmpty && count == 0
    val emptyState: @Composable () -> Unit = {
        if (showAccessPrompt) {
            val accent = remember(colors.primaryAccent, colors.secondaryAccent, colors.scaffoldBackground) {
                Brush.horizontalGradient(listOf(colors.primaryAccent, colors.secondaryAccent).map {
                    LiquidGlass.contrastColor(it, listOf(colors.scaffoldBackground), minimum = 4.5f)
                })
            }
            TextButton(onClick = requestAudioAccess) {
                Text("Allow audio access", textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleMedium.copy(brush = accent, fontWeight = FontWeight.SemiBold))
            }
        } else {
            Text(emptyMessage, color = colors.textPrimary, textAlign = TextAlign.Center)
        }
    }
    val divider = remember(colors.primaryAccent) {
        Brush.horizontalGradient(listOf(Color.Transparent, colors.primaryAccent.copy(alpha = .38f), Color.Transparent))
    }

    val recordings: @Composable ColumnScope.() -> Unit = {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text("Search local music", color = colors.textMuted, fontSize = 14.sp) },
            shape = SearchFieldShape,
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedBorderColor = Color.Transparent,
                unfocusedBorderColor = Color.Transparent,
                focusedTextColor = colors.textPrimary,
                unfocusedTextColor = colors.textPrimary
            ),
            modifier = Modifier.fillMaxWidth().searchFieldFrame(colors, searchFocused)
                .onFocusChanged { searchFocused = it.isFocused }.testTag("local_search_query")
        )
        Row(Modifier.fillMaxWidth().padding(top = 10.dp).selectableGroup().testTag("local_category_pills"),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (choice in listOf("Tracks", "Albums", "Artists", "Folders")) {
                val active = category == choice
                SearchCategoryPill(choice, active, colors, Modifier.weight(1f).semantics {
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
            modifier = Modifier.fillMaxSize().onGloballyPositioned { recordingsTop = it.positionInRoot().y },
            contentPadding = PaddingValues(bottom = 145.dp),
            verticalArrangement = if (emptyResults) Arrangement.SpaceBetween else Arrangement.Top
        ) {
            item {
                if (incomplete || missingFolders.isNotEmpty())
                    Text("Some locations are unavailable. Reconnect storage or add the folder again.")
                if (preparing) Text("Preparing local queue…")
                if (notice.isNotBlank()) Text(notice)
                if (group != null) TextButton(onClick = { group = null }) {
                    Text(group.orEmpty().substringBefore(0x1f.toChar()).ifBlank { "Unsorted" })
                }
            }
            if (inlineEmptyState && showEmptyState) item {
                Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) { emptyState() }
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
                    DropdownMenu(expanded = menu == track.id, onDismissRequest = { menu = null },
                        containerColor = colors.scaffoldBackground, tonalElevation = 0.dp,
                        shadowElevation = if (landscape) 0.dp else MenuDefaults.ShadowElevation,
                        border = colors.popupOutline()) {
                        com.example.ui.util.ClearLandscapePopupElevation()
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

    TabHeaderScaffold(modifier, header = {
        topBar {
            LocalLibraryActionsMenu(
                onAddFolder = { chooseFolder.launch(null) },
                onOpenFile = { chooseFile.launch(arrayOf("audio/*", "application/octet-stream")) },
                onRescan = { catalog.requestRefresh(full = true) },
                onAllowAccess = requestAudioAccess.takeIf { !allowed && !showAccessPrompt },
                collectionOrdering = ordering.takeIf { !grouped && tracks.isNotEmpty() },
                onPlayCollection = { playCollection(it) }, onSort = { sort = it },
                musicOnly = musicOnly, onToggleMusicOnly = { musicOnly = !musicOnly },
                onDuration = { duration = it }, excluded = excluded,
                onIncludeFolder = { excluded = ArrayList(excluded - it) }
            )
        }
    }) { headerInsets ->
        Box(Modifier.fillMaxSize().landscapeSafeHorizontalPadding(landscape).clipToBounds()
            .onGloballyPositioned { pageCenterY = it.boundsInRoot().center.y },
            contentAlignment = Alignment.TopCenter
        ) {
            Column((if (landscape) Modifier.fillMaxSize() else Modifier.fillMaxWidth().widthIn(max = 640.dp))
                .padding(top = headerInsets.calculateTopPadding()).testTag("library_screen")) {
                tabs()
                Column(Modifier.weight(1f).padding(horizontal = 16.dp), content = recordings)
            }
            if (!inlineEmptyState && showEmptyState) {
                Box(Modifier.align(Alignment.Center).padding(horizontal = 16.dp)) { emptyState() }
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

private enum class LocalLibraryMenuPage { Actions, Filters, Sort }

@Composable
private fun LocalLibraryActionsMenu(
    onAddFolder: () -> Unit,
    onOpenFile: () -> Unit,
    onRescan: () -> Unit,
    onAllowAccess: (() -> Unit)?,
    collectionOrdering: String?,
    onPlayCollection: (Boolean) -> Unit,
    onSort: (String) -> Unit,
    musicOnly: Boolean,
    onToggleMusicOnly: () -> Unit,
    onDuration: (Int) -> Unit,
    excluded: List<String>,
    onIncludeFolder: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(LocalLibraryMenuPage.Actions) }
    val foreground = LocalContentColor.current
    val colors = LocalAppColors.current
    Box {
        IconButton(onClick = { page = LocalLibraryMenuPage.Actions; expanded = true }, modifier = Modifier.size(46.dp)
            .clip(CircleShape).background(foreground.copy(alpha = .12f)).testTag("local_library_menu")) {
            Icon(Icons.Default.MoreVert, contentDescription = "Local files options", tint = foreground,
                modifier = Modifier.size(26.dp))
        }
        val menuLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(18.dp), containerColor = colors.scaffoldBackground, tonalElevation = 0.dp,
            shadowElevation = if (menuLandscape) 0.dp else MenuDefaults.ShadowElevation,
            border = colors.popupOutline()) {
            com.example.ui.util.ClearLandscapePopupElevation()
            if (page != LocalLibraryMenuPage.Actions) {
                LocalLibraryMenuItem("Back to actions", Icons.AutoMirrored.Filled.ArrowBack) { page = LocalLibraryMenuPage.Actions }
            }
            when (page) {
                LocalLibraryMenuPage.Actions -> {
                    if (collectionOrdering != null) {
                        LocalLibraryMenuItem("Play all", Icons.Default.PlayArrow) { expanded = false; onPlayCollection(false) }
                        LocalLibraryMenuItem("Shuffle", Icons.Default.Shuffle) { expanded = false; onPlayCollection(true) }
                        LocalLibraryMenuItem("Sort by $collectionOrdering", Icons.Default.SortByAlpha) { page = LocalLibraryMenuPage.Sort }
                    }
                    LocalLibraryMenuItem("Add folder", Icons.Default.CreateNewFolder) { expanded = false; onAddFolder() }
                    LocalLibraryMenuItem("Open file", Icons.Default.FolderOpen) { expanded = false; onOpenFile() }
                    LocalLibraryMenuItem("Rescan", Icons.Default.Refresh) { expanded = false; onRescan() }
                    LocalLibraryMenuItem("Filters", Icons.Default.FilterList) { page = LocalLibraryMenuPage.Filters }
                    if (onAllowAccess != null) LocalLibraryMenuItem("Allow audio access", Icons.Default.Headphones) {
                        expanded = false
                        onAllowAccess()
                    }
                }
                LocalLibraryMenuPage.Filters -> {
                    LocalLibraryMenuItem(if (musicOnly) "Include non-music audio" else "Hide non-music audio",
                        if (musicOnly) Icons.Default.MusicNote else Icons.Default.MusicOff) { expanded = false; onToggleMusicOnly() }
                    for (seconds in listOf(0, 15, 30, 60)) {
                        LocalLibraryMenuItem(if (seconds == 0) "Any duration" else "At least ${seconds}s",
                            if (seconds == 0) Icons.Default.TimerOff else Icons.Default.Timer) { expanded = false; onDuration(seconds) }
                    }
                    for (folder in excluded) {
                        LocalLibraryMenuItem("Include $folder", Icons.Default.CreateNewFolder) { expanded = false; onIncludeFolder(folder) }
                    }
                }
                LocalLibraryMenuPage.Sort -> {
                    for (choice in LocalMusicCatalog.SORTS) {
                        val icon = when (choice) {
                            "Title" -> Icons.Default.SortByAlpha
                            "Artist" -> Icons.Default.Person
                            "Album" -> Icons.Default.Album
                            "Added" -> Icons.Default.EventAvailable
                            "Modified" -> Icons.Default.Edit
                            "Track order" -> Icons.AutoMirrored.Filled.QueueMusic
                            else -> Icons.Default.AutoAwesome
                        }
                        LocalLibraryMenuItem(choice, icon) { expanded = false; onSort(choice) }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalLibraryMenuItem(label: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, onClick = onClick,
        leadingIcon = { SettingsOptionIcon(icon, size = SettingsPickerIconSize) })
}
