package com.example.ui.util

import android.net.Uri
import androidx.core.content.FileProvider
import com.example.data.importer.WAVTAPE_PLAYLIST_MIME

class WavTapeFileProvider : FileProvider() {
    override fun getType(uri: Uri): String? =
        if (uri.lastPathSegment?.endsWith(".wavtape", ignoreCase = true) == true) WAVTAPE_PLAYLIST_MIME
        else super.getType(uri)
}
