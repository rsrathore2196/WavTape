package com.example.ui.util

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.example.data.model.MusicTrack
import com.example.data.model.isLocalAudioFile
import com.example.data.remote.OnlineMusicApiService
import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.remote.YouTubeMusicApiService
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

internal sealed interface PublicTrackLink {
    data class YouTube(val videoId: String) : PublicTrackLink
    data class Saavn(val token: String) : PublicTrackLink

    companion object {
        private val saavnToken = Regex("[a-zA-Z0-9_-]{6,64}")
        private val saavnHosts = setOf("www.jiosaavn.com", "jiosaavn.com")

        fun parse(address: String, ownedHost: String = com.example.BuildConfig.WAVTAPE_APP_LINK_HOST): PublicTrackLink? {
            val url = address.takeIf { it.length <= 2_048 }?.toHttpUrlOrNull() ?: return null
            if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
            if (ownedHost.isNotBlank() && url.host == ownedHost) {
                if (url.query != null || url.fragment != null || url.pathSegments.size != 3 ||
                    url.pathSegments.first() != "track") return null
                val id = url.pathSegments[2]
                return when (url.pathSegments[1]) {
                    "youtube" -> id.takeIf(YouTubeAudioStreamService::isVideoId)?.let(::YouTube)
                    "jiosaavn" -> id.takeIf(saavnToken::matches)?.let(::Saavn)
                    else -> null
                }
            }
            if (url.host == "music.youtube.com" && url.encodedPath == "/watch") {
                return url.queryParameterValues("v").singleOrNull()
                    ?.takeIf(YouTubeAudioStreamService::isVideoId)?.let(::YouTube)
            }
            if (url.host !in saavnHosts || url.pathSegments.size != 3 || url.pathSegments.first() != "song") return null
            return url.pathSegments.last().takeIf(saavnToken::matches)?.let(::Saavn)
        }

        fun forTrack(track: MusicTrack): String? = track.takeUnless(MusicTrack::isLocalAudioFile)?.id
            ?.takeIf { it.startsWith("yt_") }?.removePrefix("yt_")?.takeIf(YouTubeAudioStreamService::isVideoId)
            ?.let { "https://music.youtube.com/watch?v=$it" }

        fun shareAddress(providerUrl: String, ownedHost: String = com.example.BuildConfig.WAVTAPE_APP_LINK_HOST): String {
            if (ownedHost.isBlank()) return providerUrl
            val (provider, id) = when (val link = parse(providerUrl)) {
                is YouTube -> "youtube" to link.videoId
                is Saavn -> "jiosaavn" to link.token
                null -> return providerUrl
            }
            return HttpUrl.Builder().scheme("https").host(ownedHost).addPathSegment("track")
                .addPathSegment(provider).addPathSegment(id).build().toString()
        }

        fun canonicalSaavn(address: String): String? {
            if (parse(address) !is Saavn) return null
            val original = address.toHttpUrlOrNull() ?: return null
            return HttpUrl.Builder().scheme("https").host("www.jiosaavn.com").encodedPath(original.encodedPath).build().toString()
        }
    }

    suspend fun resolve(context: Context): MusicTrack? = when (this) {
        is YouTube -> YouTubeMusicApiService.fetchRecordingMetadata(videoId, context)?.let { details ->
            details.title.takeIf(String::isNotBlank)?.let { title ->
                MusicTrack("yt_$videoId", title, details.artistCredits.joinToString(", ") { it.name },
                    details.album, details.durationMs, details.coverUrl, "", source = "YouTube Music",
                    artistCredits = details.artistCredits)
            }
        }
        is Saavn -> OnlineMusicApiService.songFromPublicToken(token)
    }
}

internal const val WAVTAPE_DOWNLOAD = "https://wavtape.pages.dev/"

internal fun buildTrackShareText(track: MusicTrack, publicUrl: String? = PublicTrackLink.forTrack(track)): String {
    fun line(text: String) = text.filterNot(Char::isISOControl).trim()
    val url = PublicTrackLink.forTrack(track) ?: publicUrl?.let(PublicTrackLink::canonicalSaavn)
        ?.takeUnless { track.isLocalAudioFile() }
    val title = line(track.fullTitle)
    val album = line(track.album).takeIf {
        it.isNotEmpty() && !it.equals("Unknown", ignoreCase = true) &&
            !it.equals("Unknown Album", ignoreCase = true) && !it.equals(title, ignoreCase = true)
    }
    val identity = listOfNotNull(title, line(track.artist), album).joinToString("\n").trimEnd()
    return listOfNotNull(identity, url?.let { PublicTrackLink.shareAddress(it) }, "Download WavTape:\n$WAVTAPE_DOWNLOAD").joinToString("\n\n")
}

internal fun shareTrack(context: Context, track: MusicTrack) {
    val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<Activity>().firstOrNull()
    fun send(url: String?, art: File?) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, track.fullTitle)
            putExtra(Intent.EXTRA_TEXT, buildTrackShareText(track, url))
            art?.let {
                val uri = FileProvider.getUriForFile(context, context.packageName + ".provider", it)
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(context.contentResolver, "Album artwork", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        context.startActivity(Intent.createChooser(intent, "Share Track").apply {
            if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
    val scope = (activity as? LifecycleOwner)?.lifecycleScope
    if (scope == null) {
        send(PublicTrackLink.forTrack(track), null)
        return
    }
    scope.launch {
        val link = PublicTrackLink.forTrack(track) ?: track.id.takeIf { !track.isLocalAudioFile() && it.startsWith("online_") }
            ?.removePrefix("online_")?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,64}")) }
            ?.let { id -> withTimeoutOrNull(3_000L) { OnlineMusicApiService.publicSongUrl(id) } }
        val cover = track.coverUrl.toHttpUrlOrNull()?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() &&
            it.host in setOf("i.ytimg.com", "lh3.googleusercontent.com", "c.saavncdn.com", "img.saavncdn.com") }
        val art = if (cover == null || track.isLocalAudioFile()) null else try {
            withContext(AppDispatchers.Io) {
                val bitmap = withTimeoutOrNull(1_500L) { loadListeningArtwork(context, cover.toString(), 512) }
                    ?: return@withContext null
                val storage = File(context.cacheDir, "shared-track-art").apply { mkdirs() }
                storage.listFiles()?.sortedByDescending(File::lastModified)?.drop(15)?.forEach(File::delete)
                File.createTempFile("cover-", ".jpg", storage).let { file ->
                    if (file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }) file
                    else { file.delete(); null }
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        send(link, art)
    }
}
