package com.example.ui.screens

import com.example.ui.util.localizedCatalogText

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.example.ui.util.landscapeContentBounds
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogAlbum
import com.example.data.repository.CatalogArtist
import com.example.data.repository.ResolvedTrackMetadata
import com.example.data.repository.TrackMetadataResolver
import com.example.ui.components.ArtistPortrait
import com.example.ui.components.bouncyOverscroll
import com.example.ui.components.headerArtworkEdgeBlend
import com.example.ui.theme.accentTextStyle
import com.example.ui.theme.accentContentMask
import com.example.ui.theme.LocalAppColors
import com.example.ui.util.ImageConfig
import com.example.ui.util.buildOptimizedImageRequest
import com.example.ui.util.cachedPlayerCover
import com.example.ui.util.rememberOptimizedImageRequest
import kotlinx.coroutines.CancellationException

/**
 * Full-screen catalog-style Track Info page displaying full-bleed merged cover art,
 * track title, round cards for Artist Names, Album Name (real album, never playlist name),
 * Composer (when available), Genre, and additional verified track details.
 */
@Composable
fun TrackInfoScreen(
    track: MusicTrack,
    sourcePlaylistTitle: String? = null,
    listState: LazyListState = rememberLazyListState(),
    onOpenArtist: (CatalogArtist) -> Unit = {},
    onOpenAlbum: (CatalogAlbum) -> Unit = {},
    onOpenAlbumByName: (String, String) -> Unit = { _, _ -> },
    onOpenGenre: (String) -> Unit = {},
    resolveRemoteMetadata: Boolean = true
) {
    val context = LocalContext.current
    val colors = LocalAppColors.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    val instantPlayerSquare = remember(track.id, track.coverUrl) {
        cachedPlayerCover(track)?.url
    }
    val identityRevision by com.example.data.repository.CanonicalArtistIdentity.updates.collectAsStateWithLifecycle()
    var metadata by remember(track.id, sourcePlaylistTitle, instantPlayerSquare) {
        mutableStateOf(TrackMetadataResolver.initial(track, sourcePlaylistTitle, instantPlayerSquare))
    }

    LaunchedEffect(track.id, track.artist, track.artistCredits, identityRevision, sourcePlaylistTitle, instantPlayerSquare) {
        val freshInitial = TrackMetadataResolver.initial(track, sourcePlaylistTitle, instantPlayerSquare)
        if (metadata.track.id != track.id || !metadata.isEnriched) {
            metadata = freshInitial
        } else if (TrackMetadataResolver.hasMeaningfulArtistChange(metadata.artists, freshInitial.artists)) {
            metadata = metadata.copy(track = track, artists = freshInitial.artists)
        }
    }

    LaunchedEffect(track.id, sourcePlaylistTitle, resolveRemoteMetadata) {
        if (!resolveRemoteMetadata) return@LaunchedEffect
        val expectedTrackId = track.id
        try {
            val resolved = TrackMetadataResolver.resolve(context, track, sourcePlaylistTitle)
            if (resolved.track.id == expectedTrackId) {
                metadata = if (!resolved.hasVerifiedSquareCover && !instantPlayerSquare.isNullOrBlank()) {
                    resolved.copy(coverUrl = instantPlayerSquare, hasVerifiedSquareCover = true)
                } else {
                    resolved
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (metadata.track.id == expectedTrackId) {
                metadata = metadata.copy(isEnriched = true)
            }
        }
    }

    val summaryLine = remember(metadata.durationMs, metadata.year, metadata.language) {
        buildList {
            if (metadata.durationMs > 0L) add(formatTrackDuration(metadata.durationMs))
            metadata.year?.takeIf { it.isNotBlank() }?.let(::add)
            metadata.language?.takeIf { it.isNotBlank() }?.let(::add)
        }.joinToString(" • ")
    }

    val extraRows = remember(metadata) {
        buildList {
            if (metadata.lyricists.isNotEmpty()) add("Lyricist" to metadata.lyricists.joinToString(", "))
            metadata.year?.takeIf { it.isNotBlank() }?.let { add("Release Year" to it) }
            metadata.language?.takeIf { it.isNotBlank() }?.let { add("Language" to it) }
            if (metadata.durationMs > 0L) add("Duration" to formatTrackDuration(metadata.durationMs))
            metadata.label?.takeIf { it.isNotBlank() }?.let { add("Label" to it) }
            metadata.isrc?.takeIf { it.isNotBlank() }?.let { add("ISRC" to it) }
        }
    }

    var squareCoverFailed by remember(track.id, metadata.coverUrl) { mutableStateOf(false) }
    val verifiedSquareUrl = metadata.coverUrl.takeIf {
        !squareCoverFailed &&
            it.isNotBlank() &&
            (metadata.hasVerifiedSquareCover || TrackMetadataResolver.isLikelySquareAudioCoverUrl(it))
    }
    val fallbackCoverUrl = track.coverUrl.ifBlank { metadata.coverUrl }
    val displayCoverUrl = verifiedSquareUrl ?: fallbackCoverUrl
    val artworkRequest = remember(context, track.id, displayCoverUrl, verifiedSquareUrl) {
        val base = buildOptimizedImageRequest(
            context = context,
            url = displayCoverUrl,
            targetSize = ImageConfig.PLAYER_SCREEN_SIZE,
            track = track,
            crossfadeEnabled = true,
            requireSquareSongArtwork = verifiedSquareUrl != null,
            allowVideoFallback = verifiedSquareUrl == null
        )
        if (verifiedSquareUrl != null && fallbackCoverUrl.isNotBlank() && fallbackCoverUrl != verifiedSquareUrl) {
            base.newBuilder()
                .listener(onError = { _, _ -> squareCoverFailed = true })
                .build()
        } else {
            base
        }
    }

    if (landscape) {
        LandscapeTrackInfoLayout(
            metadata = metadata,
            artworkRequest = artworkRequest,
            summaryLine = summaryLine,
            extraRows = extraRows,
            resolveRemoteMetadata = resolveRemoteMetadata,
            listState = listState,
            onOpenArtist = onOpenArtist,
            onOpenAlbum = onOpenAlbum,
            onOpenAlbumByName = onOpenAlbumByName,
            onOpenGenre = onOpenGenre
        )
        return
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(colors.scaffoldBackground)
            .landscapeContentBounds(landscape)
            .testTag("track_info_screen")
            .bouncyOverscroll(),
        contentPadding = PaddingValues(bottom = 180.dp)
    ) {
        // Full-bleed cover artwork in portrait
        item("track_info_header") {
            if (false) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 14.dp)
                        .testTag("track_info_header"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AsyncImage(
                        model = artworkRequest,
                        contentDescription = metadata.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(132.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(colors.cardBackgroundElevated)
                            .testTag("track_info_artwork")
                    )
                    Spacer(Modifier.width(20.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "TRACK INFO",
                            color = colors.textMuted,
                            style = MaterialTheme.typography.labelMedium
                        )
                        Text(
                            text = metadata.title,
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("track_info_title")
                        )
                        if (summaryLine.isNotBlank()) {
                            Text(
                                text = summaryLine,
                                style = accentTextStyle(style = MaterialTheme.typography.bodySmall),
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                        if (resolveRemoteMetadata && !metadata.isEnriched) {
                            TrackMetadataProgress(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 10.dp)
                                    .height(2.dp)
                                    .clip(CircleShape)
                            )
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(colors.scaffoldBackground)
                            .testTag("track_info_header")
                    ) {
                        AsyncImage(
                            model = artworkRequest,
                            contentDescription = metadata.title,
                            contentScale = if (verifiedSquareUrl != null) ContentScale.Crop else ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .testTag("track_info_artwork")
                                .headerArtworkEdgeBlend(
                                    topFade = 0.10f,
                                    bottomFade = 0.10f,
                                    topMargin = 0.01f,
                                    bottomMargin = 0.02f
                                )
                        )
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 12.dp)
                    ) {
                        Text(
                            text = "TRACK INFO",
                            color = colors.textMuted,
                            style = MaterialTheme.typography.labelMedium
                        )
                        Text(
                            text = metadata.title,
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.headlineLarge,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .testTag("track_info_title")
                        )
                        if (summaryLine.isNotBlank()) {
                            Text(
                                text = summaryLine,
                                style = accentTextStyle(style = MaterialTheme.typography.bodySmall),
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                        if (resolveRemoteMetadata && !metadata.isEnriched) {
                            TrackMetadataProgress(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 10.dp)
                                    .height(2.dp)
                                    .clip(CircleShape)
                            )
                        }
                    }
                }
            }
        }

        // Section 1: Artist Names (round artist cards, only for this track)
        if (metadata.artists.isNotEmpty()) {
            item("track_info_artists") {
                TrackInfoSectionHeading(
                    title = "Artist Names",
                    tag = "track_info_artists_heading"
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    itemsIndexed(
                        items = metadata.artists,
                        key = { idx, artist ->
                            val sig = TrackMetadataResolver.artistCreditSignature(listOf(artist)).first()
                            "artist_${sig.id}_${sig.name}_${sig.verified}_$idx"
                        }
                    ) { index, artist ->
                        val verifiedArtist = remember(artist, identityRevision) {
                            com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(artist)
                        }
                        val displayArtist = remember(artist, verifiedArtist, identityRevision) {
                            if (verifiedArtist) com.example.data.repository.CanonicalArtistIdentity.canonicalize(artist) else artist
                        }
                        Column(
                            modifier = Modifier
                                .width(108.dp)
                                .then(
                                    if (verifiedArtist) {
                                        Modifier.clickable {
                                            onOpenArtist(displayArtist)
                                        }
                                    } else {
                                        Modifier
                                    }
                                )
                                .testTag("track_info_artist_$index"),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            ArtistPortrait(
                                artist = displayArtist,
                                modifier = Modifier
                                    .size(104.dp)
                                    .clip(CircleShape)
                                    .border(1.dp, colors.cardBorder, CircleShape)
                            )
                            Text(
                                text = localizedCatalogText(displayArtist.name),
                                color = colors.textPrimary,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 8.dp)
                            )
                        }
                    }
                }
            }
        }

        // Section 2: Album Name (real album, never playlist name, in matching round card shape)
        metadata.album?.let { album ->
            item("track_info_album") {
                TrackInfoSectionHeading(
                    title = "Album Name",
                    tag = "track_info_album_heading"
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.Start
                ) {
                    Column(
                        modifier = Modifier
                            .width(124.dp)
                            .clickable {
                                if (album.id.isNotBlank()) {
                                    onOpenAlbum(album)
                                } else {
                                    onOpenAlbumByName(album.title, metadata.primaryArtistName)
                                }
                            }
                            .testTag("track_info_album_card"),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(104.dp)
                                .clip(CircleShape)
                                .background(colors.cardBackgroundElevated)
                                .border(1.dp, colors.cardBorder, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            val artUrl = album.image
                                .takeUnless { TrackMetadataResolver.isVideoThumbnailUrl(it) }
                                .orEmpty()
                                .ifBlank { metadata.coverUrl }
                            if (artUrl.isNotBlank()) {
                                AsyncImage(
                                    model = rememberOptimizedImageRequest(artUrl, targetSize = 512),
                                    contentDescription = album.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Album,
                                    contentDescription = null,
                                    tint = colors.primaryAccent,
                                    modifier = Modifier.size(40.dp)
                                )
                            }
                        }
                        Text(
                            text = localizedCatalogText(album.title),
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                        if (album.year.isNotBlank()) {
                            Text(
                                text = album.year,
                                color = colors.textMuted,
                                style = MaterialTheme.typography.labelSmall,
                                textAlign = TextAlign.Center,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        // Section 3: Composer (shown ONLY when composer details are available, round cards)
        if (metadata.composers.isNotEmpty()) {
            item("track_info_composers") {
                TrackInfoSectionHeading(
                    title = "Composer",
                    tag = "track_info_composer_heading"
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    itemsIndexed(
                        items = metadata.composers,
                        key = { idx, name -> "composer_${name}_$idx" }
                    ) { index, composerName ->
                        RoundMetadataCard(
                            label = composerName,
                            icon = Icons.Default.MusicNote,
                            brush = Brush.linearGradient(
                                listOf(
                                    colors.primaryAccent.copy(alpha = 0.28f),
                                    colors.cardBackgroundElevated
                                )
                            ),
                            iconTint = colors.primaryAccent,
                            modifier = Modifier.testTag("track_info_composer_$index"),
                            onClick = null
                        )
                    }
                }
            }
        }

        // Section 4: Genre (specific genre related to this track, round card, clickable to genre page)
        metadata.genre?.takeIf { it.isNotBlank() }?.let { genreName ->
            item("track_info_genre") {
                TrackInfoSectionHeading(
                    title = "Genre",
                    tag = "track_info_genre_heading"
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.Start
                ) {
                    RoundMetadataCard(
                        label = genreName,
                        icon = Icons.Default.GraphicEq,
                        brush = Brush.linearGradient(
                            listOf(
                                colors.primaryAccent.copy(alpha = 0.34f),
                                colors.secondaryAccent.copy(alpha = 0.24f)
                            )
                        ),
                        iconTint = colors.textPrimary,
                        modifier = Modifier.testTag("track_info_genre_card"),
                        onClick = { onOpenGenre(genreName) }
                    )
                }
            }
        }

        // Section 5: Additional available track details
        if (extraRows.isNotEmpty()) {
            item("track_info_more") {
                TrackInfoSectionHeading(
                    title = "More Information",
                    tag = "track_info_more_heading"
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(colors.cardBackgroundElevated)
                        .border(BorderStroke(1.dp, colors.cardBorder), RoundedCornerShape(20.dp))
                        .padding(horizontal = 18.dp, vertical = 10.dp)
                ) {
                    extraRows.forEachIndexed { idx, (label, value) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = label,
                                color = colors.textMuted,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(end = 12.dp)
                            )
                            Text(
                                text = value,
                                color = colors.textPrimary,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.End,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                        }
                        if (idx < extraRows.lastIndex) {
                            HorizontalDivider(color = colors.cardBorder.copy(alpha = 0.45f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackInfoSectionHeading(
    title: String,
    tag: String
) {
    val colors = LocalAppColors.current
    Text(
        text = title,
        color = colors.textPrimary,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp)
            .testTag(tag)
    )
}

@Composable
private fun RoundMetadataCard(
    label: String,
    icon: ImageVector,
    brush: Brush,
    iconTint: Color,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val colors = LocalAppColors.current
    Column(
        modifier = modifier
            .width(108.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(104.dp)
                .clip(CircleShape)
                .background(brush)
                .border(1.dp, colors.cardBorder, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = iconTint,
                modifier = Modifier.size(36.dp)
            )
        }
        Text(
            text = label,
            color = colors.textPrimary,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

@Composable
private fun TrackMetadataProgress(modifier: Modifier) {
    LinearProgressIndicator(
        modifier = modifier.accentContentMask(),
        color = Color.White,
        trackColor = Color.White.copy(alpha = 0.3f)
    )
}

private fun formatTrackDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format("%d:%02d", minutes, seconds)
}

/** Adaptive landscape-only Track Info layout: sticky artwork hero card + structured two-column metadata pane. */
@Composable
private fun LandscapeTrackInfoLayout(
    metadata: ResolvedTrackMetadata,
    artworkRequest: coil.request.ImageRequest,
    summaryLine: String,
    extraRows: List<Pair<String, String>>,
    resolveRemoteMetadata: Boolean,
    listState: LazyListState,
    onOpenArtist: (CatalogArtist) -> Unit,
    onOpenAlbum: (CatalogAlbum) -> Unit,
    onOpenAlbumByName: (String, String) -> Unit,
    onOpenGenre: (String) -> Unit
) {
    val colors = LocalAppColors.current

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.scaffoldBackground),
        contentAlignment = Alignment.TopCenter
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .landscapeContentBounds(true, maxWidthDp = 1280)
                .statusBarsPadding()
                .testTag("track_info_screen")
        ) {
            val twoPane = maxWidth >= 640.dp
            val isLarge = maxWidth >= 960.dp
            val isShort = maxHeight < 420.dp
            val horizontalPad = if (isLarge) 24.dp else 16.dp

            @Composable
            fun AlbumMetadataCard(album: CatalogAlbum, modifier: Modifier = Modifier) {
                Row(
                    modifier = modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(colors.cardBackgroundElevated)
                        .border(BorderStroke(1.dp, colors.cardBorder), RoundedCornerShape(18.dp))
                        .clickable {
                            if (album.id.isNotBlank()) onOpenAlbum(album)
                            else onOpenAlbumByName(album.title, metadata.primaryArtistName)
                        }
                        .padding(12.dp)
                        .testTag("track_info_album_card"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.cardBackground)
                            .border(1.dp, colors.cardBorder, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        val artUrl = album.image
                            .takeUnless { TrackMetadataResolver.isVideoThumbnailUrl(it) }
                            .orEmpty()
                            .ifBlank { metadata.coverUrl }
                        if (artUrl.isNotBlank()) {
                            AsyncImage(
                                model = rememberOptimizedImageRequest(artUrl, targetSize = 512),
                                contentDescription = album.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Album,
                                contentDescription = null,
                                tint = colors.primaryAccent,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = localizedCatalogText(album.title),
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = album.year.ifBlank { "Album" },
                            color = colors.textMuted,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
            }

            @Composable
            fun GenreMetadataCard(genreName: String, modifier: Modifier = Modifier) {
                val genreTheme = remember(genreName) { getGenreVisualTheme(genreName) }
                Row(
                    modifier = modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(colors.cardBackgroundElevated)
                        .border(BorderStroke(1.dp, colors.cardBorder), RoundedCornerShape(18.dp))
                        .clickable { onOpenGenre(genreName) }
                        .padding(12.dp)
                        .testTag("track_info_genre_card"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Brush.linearGradient(genreTheme.gradientColors)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = genreTheme.icon,
                            contentDescription = genreName,
                            tint = Color.White,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = genreName,
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = genreTheme.subtitle,
                            color = colors.textMuted,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
            }

            @Composable
            fun MetadataDetailsList(
                listModifier: Modifier,
                includeTopHeader: Boolean,
                sectionPad: androidx.compose.ui.unit.Dp
            ) {
                val artistAvatarSize = if (isLarge) 92.dp else 80.dp
                LazyColumn(
                    state = listState,
                    modifier = listModifier.bouncyOverscroll(),
                    contentPadding = PaddingValues(top = 6.dp, bottom = 140.dp)
                ) {
                    if (includeTopHeader) {
                        item("track_info_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = sectionPad, vertical = 10.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(colors.cardBackgroundElevated)
                                    .border(BorderStroke(1.dp, colors.cardBorder), RoundedCornerShape(20.dp))
                                    .padding(14.dp)
                                    .testTag("track_info_header"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AsyncImage(
                                    model = artworkRequest,
                                    contentDescription = metadata.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(104.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(colors.cardBackground)
                                        .testTag("track_info_artwork")
                                )
                                Spacer(Modifier.width(16.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("TRACK INFO", color = colors.textMuted, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    Text(
                                        text = metadata.title,
                                        color = colors.textPrimary,
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.ExtraBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("track_info_title")
                                    )
                                    if (summaryLine.isNotBlank()) {
                                        Text(summaryLine, style = accentTextStyle(colors.cardBackground, MaterialTheme.typography.labelMedium),
                                            fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
                                    }
                                    if (resolveRemoteMetadata && !metadata.isEnriched) {
                                        TrackMetadataProgress(
                                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(2.dp).clip(CircleShape)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (metadata.artists.isNotEmpty()) {
                        item("track_info_artists") {
                            Text(
                                text = "Artist Names",
                                color = colors.textPrimary,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .padding(start = sectionPad, end = sectionPad, top = 10.dp, bottom = 10.dp)
                                    .testTag("track_info_artists_heading")
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = sectionPad),
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                itemsIndexed(
                                    items = metadata.artists,
                                    key = { idx, artist ->
                                        val sig = TrackMetadataResolver.artistCreditSignature(listOf(artist)).first()
                                        "artist_${sig.id}_${sig.name}_${sig.verified}_$idx"
                                    }
                                ) { index, artist ->
                                    val landscapeIdentityRevision by com.example.data.repository.CanonicalArtistIdentity.updates.collectAsStateWithLifecycle()
                                    val verifiedArtist = remember(artist, landscapeIdentityRevision) {
                                        com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(artist)
                                    }
                                    val displayArtist = remember(artist, verifiedArtist, landscapeIdentityRevision) {
                                        if (verifiedArtist) com.example.data.repository.CanonicalArtistIdentity.canonicalize(artist) else artist
                                    }
                                    Column(
                                        modifier = Modifier
                                            .width(artistAvatarSize + 8.dp)
                                            .then(
                                                if (verifiedArtist) {
                                                    Modifier.clickable {
                                                        onOpenArtist(displayArtist)
                                                    }
                                                } else {
                                                    Modifier
                                                }
                                            )
                                            .testTag("track_info_artist_$index"),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        ArtistPortrait(
                                            artist = displayArtist,
                                            modifier = Modifier
                                                .size(artistAvatarSize)
                                                .clip(CircleShape)
                                                .border(1.dp, colors.cardBorder, CircleShape)
                                        )
                                        Text(
                                            text = localizedCatalogText(displayArtist.name),
                                            color = colors.textPrimary,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                            textAlign = TextAlign.Center,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = 6.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val album = metadata.album
                    val genreName = metadata.genre?.takeIf { it.isNotBlank() }
                    if (album != null || genreName != null) {
                        item("track_info_album_and_genre") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = sectionPad, end = sectionPad, top = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                if (album != null) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = "Album Name",
                                            color = colors.textPrimary,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(bottom = 8.dp).testTag("track_info_album_heading")
                                        )
                                        AlbumMetadataCard(album, Modifier.fillMaxWidth())
                                    }
                                }
                                if (genreName != null) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = "Genre",
                                            color = colors.textPrimary,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(bottom = 8.dp).testTag("track_info_genre_heading")
                                        )
                                        GenreMetadataCard(genreName, Modifier.fillMaxWidth())
                                    }
                                }
                                if (album == null || genreName == null) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }

                    if (metadata.composers.isNotEmpty()) {
                        item("track_info_composers") {
                            Text(
                                text = "Composer",
                                color = colors.textPrimary,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .padding(start = sectionPad, end = sectionPad, top = 16.dp, bottom = 10.dp)
                                    .testTag("track_info_composer_heading")
                            )
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = sectionPad),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                itemsIndexed(
                                    items = metadata.composers,
                                    key = { idx, name -> "composer_${name}_$idx" }
                                ) { index, composerName ->
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(colors.cardBackgroundElevated)
                                            .border(BorderStroke(1.dp, colors.cardBorder), RoundedCornerShape(16.dp))
                                            .padding(horizontal = 12.dp, vertical = 10.dp)
                                            .testTag("track_info_composer_$index"),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .background(colors.primaryAccent.copy(alpha = 0.20f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.MusicNote,
                                                contentDescription = composerName,
                                                tint = colors.primaryAccent,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        Text(
                                            text = composerName,
                                            color = colors.textPrimary,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (extraRows.isNotEmpty()) {
                        item("track_info_more") {
                            Text(
                                text = "More Information",
                                color = colors.textPrimary,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .padding(start = sectionPad, end = sectionPad, top = 16.dp, bottom = 10.dp)
                                    .testTag("track_info_more_heading")
                            )
                            val pairs = remember(extraRows) { extraRows.chunked(2) }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = sectionPad)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(colors.cardBackgroundElevated)
                                    .border(BorderStroke(1.dp, colors.cardBorder), RoundedCornerShape(20.dp))
                                    .padding(horizontal = 18.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                pairs.forEachIndexed { rowIdx, rowPairs ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                                    ) {
                                        rowPairs.forEach { (label, value) ->
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    text = label,
                                                    color = colors.textMuted,
                                                    style = MaterialTheme.typography.labelSmall
                                                )
                                                Text(
                                                    text = value,
                                                    color = colors.textPrimary,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.padding(top = 2.dp)
                                                )
                                            }
                                        }
                                        if (rowPairs.size == 1) {
                                            Spacer(Modifier.weight(1f))
                                        }
                                    }
                                    if (rowIdx < pairs.lastIndex) {
                                        HorizontalDivider(color = colors.cardBorder.copy(alpha = 0.45f))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (twoPane) {
                val leftPaneWidth = when {
                    maxWidth >= 1100.dp -> 336.dp
                    isLarge -> 304.dp
                    maxWidth >= 780.dp -> 268.dp
                    else -> 240.dp
                }
                val artworkSize = when {
                    isLarge -> 180.dp
                    isShort -> 114.dp
                    else -> 144.dp
                }
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = horizontalPad),
                    horizontalArrangement = Arrangement.spacedBy(if (isLarge) 24.dp else 18.dp)
                ) {
                    // Left sticky artwork + title card
                    Column(
                        modifier = Modifier
                            .width(leftPaneWidth)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(top = 10.dp, bottom = 140.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(24.dp))
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            colors.primaryAccent.copy(alpha = 0.14f),
                                            colors.cardBackgroundElevated,
                                            colors.cardBackgroundElevated
                                        )
                                    )
                                )
                                .border(BorderStroke(1.dp, colors.cardBorder), RoundedCornerShape(24.dp))
                                .padding(
                                    horizontal = if (isLarge) 20.dp else 14.dp,
                                    vertical = if (isShort) 14.dp else 20.dp
                                )
                                .testTag("track_info_header"),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            AsyncImage(
                                model = artworkRequest,
                                contentDescription = metadata.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(artworkSize)
                                    .shadow(
                                        elevation = 10.dp,
                                        shape = RoundedCornerShape(20.dp),
                                        spotColor = Color.Black.copy(alpha = 0.35f)
                                    )
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(colors.cardBackground)
                                    .testTag("track_info_artwork")
                            )
                            Spacer(Modifier.height(if (isShort) 10.dp else 14.dp))
                            Text(
                                text = "TRACK INFO",
                                color = colors.textMuted,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.2.sp
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = metadata.title,
                                color = colors.textPrimary,
                                style = if (isLarge) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.ExtraBold,
                                textAlign = TextAlign.Center,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("track_info_title")
                            )
                            if (summaryLine.isNotBlank()) {
                                Text(
                                    text = summaryLine,
                                    style = accentTextStyle(style = MaterialTheme.typography.labelMedium),
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(top = 6.dp)
                                )
                            }
                            if (resolveRemoteMetadata && !metadata.isEnriched) {
                                TrackMetadataProgress(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 10.dp)
                                        .height(2.dp)
                                        .clip(CircleShape)
                                )
                            }
                        }
                    }

                    // Right scrollable metadata pane
                    MetadataDetailsList(
                        listModifier = Modifier.weight(1f).fillMaxHeight(),
                        includeTopHeader = false,
                        sectionPad = 4.dp
                    )
                }
            } else {
                MetadataDetailsList(
                    listModifier = Modifier.fillMaxSize(),
                    includeTopHeader = true,
                    sectionPad = horizontalPad
                )
            }
        }
    }
}
