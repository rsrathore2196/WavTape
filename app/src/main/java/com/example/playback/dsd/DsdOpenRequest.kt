package com.example.playback.dsd

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.example.data.local.LocalAudioMetadata
import com.example.data.model.MusicTrack
import java.util.Locale

/** Accept a DSD document explicitly shared by a file picker or file manager. */
internal object DsdOpenRequest {
    val types = setOf("audio/dsf", "audio/x-dsf", "audio/dff", "audio/x-dff", "audio/dsd", "audio/x-dsd", "audio/dst", "audio/x-dst")
    private val documentTypes = types + setOf("application/octet-stream", "audio/*", "*/*")

    fun uri(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_VIEW ||
            intent.type?.lowercase(Locale.ROOT) !in documentTypes ||
            intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return null
        return intent.data?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT && !it.authority.isNullOrEmpty() }
    }

    /** Called off the UI thread. The extractor performs full validation during playback. */
    fun track(context: Context, uri: Uri, allowPersist: Boolean): MusicTrack? {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrEmpty()) return null
        if (uri.authority != MediaStore.AUTHORITY &&
            context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) !=
            PackageManager.PERMISSION_GRANTED) return null
        val resolver = context.contentResolver
        val candidate = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (!it.moveToFirst()) null else LocalAudioMetadata.Candidate(uri, it.getString(0).orEmpty(), "Documents", it.getLong(1), 0)
            }
        }.getOrNull() ?: LocalAudioMetadata.Candidate(uri, "", "Documents", 0, 0)
        val entry = LocalAudioMetadata.read(context, candidate, 0)?.takeIf { it.id.startsWith("local-dsd-") }
        if (allowPersist && entry != null) runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return entry?.track()
    }

    fun format(header: ByteArray): String? {
        if (header.size < 16) return null
        return when {
            header.decodeToString(0, 4) == "DSD " &&
                header[4] == 28.toByte() && (5..11).all { header[it] == 0.toByte() } -> "DSF"
            header.decodeToString(0, 4) == "FRM8" && header.decodeToString(12, 16) == "DSD " -> "DFF"
            else -> null
        }
    }
}
