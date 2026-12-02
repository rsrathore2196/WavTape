package com.example.playback.dsd

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogNames
import com.example.performance.AppDispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Search only recordings the app can already open. Container metadata is authoritative. */
internal object LocalDsdCatalog {
    private val extensions = arrayOf("dsf", "dff", "dsd", "dst")
    private const val maxCandidates = 24

    suspend fun search(context: Context, query: String): List<MusicTrack> = withContext(AppDispatchers.Io) {
        val resolver = context.contentResolver
        val persisted = runCatching {
            resolver.persistedUriPermissions.asSequence().filter { it.isReadPermission }.map { it.uri }
                .take(maxCandidates / 2).toList()
        }.getOrDefault(emptyList())
        val candidates = (persisted + mediaFiles(context, query)).distinct().take(maxCandidates)
        buildList {
            for (uri in candidates) {
                currentCoroutineContext().ensureActive()
                val track = DsdOpenRequest.track(context, uri, allowPersist = false, validateContainer = true) ?: continue
                if (CatalogNames.score(query, track.title, listOf(track.artist, track.album)) > 0 &&
                    none { it.id == track.id }) add(track)
                if (size == 8) break
            }
        }
    }

    private fun mediaFiles(context: Context, query: String): List<Uri> = runCatching {
        val resolver = context.contentResolver
        val name = MediaStore.MediaColumns.DISPLAY_NAME
        val mime = MediaStore.MediaColumns.MIME_TYPE
        val id = MediaStore.MediaColumns._ID
        val types = DsdOpenRequest.types.toTypedArray()
        val selectable = extensions.joinToString(" OR ") { "$name LIKE ?" } +
            " OR $mime IN (${types.joinToString(",") { "?" }})"
        val args = extensions.map { "%.$it" }.toTypedArray() + types
        val mounted = if (Build.VERSION.SDK_INT >= 29) MediaStore.getExternalVolumeNames(context).sorted()
            else emptyList()
        val volumes = mounted.ifEmpty { listOf("external") }
        val text = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        buildList {
            for (matchingName in listOf(true, false)) {
                for (volume in volumes) {
                    val root = MediaStore.Files.getContentUri(volume)
                    val selection = if (matchingName) "($selectable) AND $name LIKE ? ESCAPE '\\'" else selectable
                    val values = if (matchingName) args + "%$text%" else args
                    val request = Bundle().apply {
                        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, values)
                        putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "$id DESC")
                        putInt(ContentResolver.QUERY_ARG_LIMIT, maxCandidates)
                    }
                    val cursor = if (Build.VERSION.SDK_INT >= 26) {
                        resolver.query(root, arrayOf(id), request, null)
                    } else resolver.query(root, arrayOf(id), selection, values, "$id DESC")
                    cursor?.use { rows ->
                        while (size < maxCandidates && rows.moveToNext()) {
                            val uri = ContentUris.withAppendedId(root, rows.getLong(0))
                            if (uri !in this) add(uri)
                        }
                    }
                    if (size >= maxCandidates) return@buildList
                }
            }
        }
    }.getOrDefault(emptyList())
}
