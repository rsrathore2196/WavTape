package com.example.connections

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

internal const val YOUTUBE_MUSIC_HOME = "https://music.youtube.com/"
private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")

/** Let YouTube establish the service session before Music loads its account configuration. */
internal fun youTubeSignInBridge(musicUrl: String = YOUTUBE_MUSIC_HOME): String =
    "https://www.youtube.com/signin?action_handle_signin=true&app=desktop&next=${encode(musicUrl)}"

internal fun youTubeSignInStart(manage: Boolean): String {
    val flow = if (manage) "AccountChooser" else "ServiceLogin"
    return "https://accounts.google.com/$flow?service=youtube&continue=${encode(youTubeSignInBridge())}"
}

internal class YouTubeSignInHandoff(initialMusicCookie: String, initialGoogleCookie: String = "") {
    private val initialMusic = signInToken(initialMusicCookie)
    private val initialGoogle = signInToken(initialGoogleCookie)
    private var triedBridge = false
    private var triedMusic = false

    // Google may complete authentication in place, or land on its account dashboard
    // without following the service continuation. Never interrupt an unfinished challenge.
    fun redirect(url: String?, musicCookie: String, googleCookie: String = ""): String? {
        if (url == null || !ConnectionHosts.allowed(url, "youtube") || isYouTubeMusicPage(url)) return null
        val uri = URI(url)
        val host = uri.host.lowercase(java.util.Locale.ROOT)
        if (host !in setOf("accounts.google.com", "myaccount.google.com", "www.youtube.com", "youtube.com")) return null
        val user = uri.path.substringAfter("/u/", "").substringBefore('/').toIntOrNull()
            ?: uri.rawQuery?.split('&')?.firstOrNull { it.startsWith("authuser=") }?.substringAfter('=')?.toIntOrNull()
        val music = if (user != null && user >= 0) "${YOUTUBE_MUSIC_HOME}?authuser=$user" else YOUTUBE_MUSIC_HOME
        val signIn = signInToken(musicCookie)
        if (!triedMusic && signIn != null && signIn != initialMusic) {
            triedMusic = true
            return music
        }
        val accountLanding = host == "myaccount.google.com" ||
            host == "accounts.google.com" && uri.path in setOf("", "/", "/ManageAccount") ||
            host in setOf("www.youtube.com", "youtube.com") && uri.path in setOf("", "/")
        val googleSignIn = signInToken(googleCookie)
        val googleFinished = host == "accounts.google.com" && googleSignIn != null && googleSignIn != initialGoogle
        if (!triedBridge && (accountLanding || googleFinished)) {
            triedBridge = true
            return youTubeSignInBridge(music)
        }
        return null
    }

    private fun signInToken(cookie: String): String? = ConnectionStore.youTubeSignInCookie(cookie)
        .takeIf { it.isNotBlank() && listOf("SID", "__Secure-3PSID", "__Secure-1PSID")
            .any { name -> ConnectionStore.cookieValue(cookie, name).isNotBlank() } }
}

internal fun isYouTubeMusicPage(url: String?): Boolean = url != null && runCatching {
    val uri = URI(url)
    uri.scheme == "https" && uri.host.equals("music.youtube.com", ignoreCase = true) &&
        uri.rawUserInfo == null && uri.port in setOf(-1, 443)
}.getOrDefault(false)

internal data class YouTubeWebSession(
    val name: String, val cookie: String, val visitor: String, val profile: String, val user: String,
    val pageUrl: String, val navigation: Int
) {
    override fun toString() = "YouTubeWebSession(ready)"
}

/** Navigation can finish before the web app initializes its identity or WebView commits its cookies. */
internal suspend fun awaitYouTubeWebSession(
    currentUrl: () -> String?, readIdentity: suspend () -> String?, readCookie: () -> String,
    timeoutMs: Long = 30_000L, currentNavigation: () -> Int = { 0 },
    verifiedProfileName: suspend (YouTubeWebSession) -> String? = { null }
): YouTubeWebSession? = withTimeoutOrNull(timeoutMs) {
    var session: YouTubeWebSession? = null
    while (session == null) {
        val pageUrl = currentUrl()
        val navigation = currentNavigation()
        if (pageUrl != null && isYouTubeMusicPage(pageUrl)) {
            // A navigation can also drop an individual JavaScript callback.
            val identity = withTimeoutOrNull(2_000L) { readIdentity() }?.let {
                try { JSONObject(it) } catch (_: JSONException) { null }
            }
            if (identity != null && identity.opt("loggedIn") != false &&
                pageUrl == currentUrl() && navigation == currentNavigation()) {
                val cookie = readCookie()
                if (ConnectionStore.youTubeSignInCookie(cookie).isNotBlank() &&
                    pageUrl == currentUrl() && navigation == currentNavigation()) {
                    val candidate = YouTubeWebSession(identity.optString("name"), cookie, identity.optString("visitor"),
                        identity.optString("page").ifBlank { identity.optString("sync").substringBefore("||") },
                        identity.optString("user").toIntOrNull()?.takeIf { it >= 0 }?.toString() ?: "0",
                        pageUrl, navigation)
                    if (identity.opt("loggedIn") == true) {
                        session = candidate
                    } else {
                        // A page without the login flag is not proof of sign-in.
                        val name = withTimeoutOrNull(6_000L) { verifiedProfileName(candidate) }
                        if (!name.isNullOrBlank() && pageUrl == currentUrl() && navigation == currentNavigation()) {
                            session = candidate.copy(name = name)
                        } else delay(1_500L)
                    }
                }
            }
        }
        if (session == null) delay(350L)
    }
    session
}
