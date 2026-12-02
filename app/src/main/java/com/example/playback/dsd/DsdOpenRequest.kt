package com.example.playback.dsd

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.OpenableColumns
import com.example.data.model.MusicTrack
import java.security.MessageDigest
import java.util.Locale

/** Accept a DSD document explicitly shared by a file picker or file manager. */
internal object DsdOpenRequest {
    private val types = setOf("audio/dsf", "audio/x-dsf", "audio/dff", "audio/x-dff", "audio/dsd", "audio/x-dsd")

    fun uri(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_VIEW ||
            intent.type?.lowercase(Locale.ROOT) !in types ||
            intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return null
        return intent.data?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT && !it.authority.isNullOrEmpty() }
    }

    /** Called off the UI thread. The extractor performs full validation during playback. */
    fun track(context: Context, uri: Uri, allowPersist: Boolean): MusicTrack? {
        if (context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) !=
            PackageManager.PERMISSION_GRANTED) return null
        return runCatching {
            val resolver = context.contentResolver
            val header = resolver.openInputStream(uri)?.use { input ->
                ByteArray(16) { input.read().takeIf { it >= 0 }?.toByte() ?: return null }
            } ?: return null
            val format = format(header) ?: return null
            val fallback = "$format audio"
            val title = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { rows ->
                    if (rows.moveToFirst()) rows.getString(0)?.take(240)?.filterNot(Char::isISOControl)?.trim() else null
                }
            }.getOrNull()?.takeIf(String::isNotBlank) ?: fallback
            if (allowPersist) runCatching {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val key = MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray())
                .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
            MusicTrack(id = "local-dsd-$key", title = title, artist = "", album = "",
                durationMs = 0L, coverUrl = "", audioUrl = uri.toString(), source = "LOCAL",
                bitrateKbps = 0, qualityBadge = format)
        }.getOrNull()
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
