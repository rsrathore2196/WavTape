package com.example.connections

import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

internal const val YOUTUBE_MUSIC_HOME = "https://music.youtube.com/"
internal const val GOOGLE_ACCOUNTS = "https://accounts.google.com/"

internal fun youTubeSignInStart(manage: Boolean): String {
    val flow = if (manage) "AccountChooser" else "ServiceLogin"
    return "$GOOGLE_ACCOUNTS$flow?service=youtube&continue=${URLEncoder.encode(YOUTUBE_MUSIC_HOME, "UTF-8")}"
}

internal enum class YouTubeSignInPage(val interactive: Boolean = false) {
    GoogleSignIn(true), Consent(true), CookieExchange, Landing, MusicHome, Blocked
}

internal fun youTubeSignInPage(url: String?): YouTubeSignInPage {
    if (url == null || !ConnectionHosts.allowed(url, "youtube")) return YouTubeSignInPage.Blocked
    val uri = URI(url)
    return when (val host = uri.host.lowercase(Locale.ROOT)) {
        "accounts.google.com" -> if (uri.path in setOf("", "/", "/ManageAccount")) YouTubeSignInPage.Landing
            else YouTubeSignInPage.GoogleSignIn
        "consent.google.com", "consent.youtube.com" -> YouTubeSignInPage.Consent
        "accounts.youtube.com" -> YouTubeSignInPage.CookieExchange
        "myaccount.google.com" -> YouTubeSignInPage.Landing
        "music.youtube.com" -> if (uri.path in setOf("", "/", "/home")) YouTubeSignInPage.MusicHome else YouTubeSignInPage.Landing
        else -> if (host == "youtube.com" || host.endsWith(".youtube.com")) YouTubeSignInPage.Landing
            else YouTubeSignInPage.Blocked
    }
}

/** Only Google sign-in and consent screens are ever shown interactively; YouTube Music itself stays covered. */
internal fun shouldShowYouTubeWebView(
    pageUrl: String?,
    pageRevealed: Boolean,
    saving: Boolean,
    completed: Boolean,
    loadFailed: Boolean
): Boolean = pageRevealed && !saving && !completed && !loadFailed && youTubeSignInPage(pageUrl).interactive

/** Once redirected to YouTube Music home, block browsing/playback routes while keeping auth handoffs working. */
internal fun shouldBlockYouTubeMainFrameNavigation(
    targetUrl: String,
    currentPageUrl: String?,
    completed: Boolean
): Boolean {
    if (completed) return true
    val targetPage = youTubeSignInPage(targetUrl)
    if (targetPage == YouTubeSignInPage.Blocked) return true
    if (youTubeSignInPage(currentPageUrl) == YouTubeSignInPage.MusicHome &&
        isYouTubeMusicPage(targetUrl) && targetPage != YouTubeSignInPage.MusicHome) {
        return true
    }
    return false
}

internal fun youTubeAuthUserFromUrl(url: String?): Int? = url?.let {
    runCatching {
        val uri = URI(it)
        val fromQuery = uri.rawQuery?.split('&')?.firstOrNull { param -> param.startsWith("authuser=") }
            ?.substringAfter('=')?.toIntOrNull()?.takeIf { index -> index >= 0 }
        fromQuery ?: uri.path.substringAfter("/u/", "").substringBefore('/')
            .toIntOrNull()?.takeIf { index -> index >= 0 }
    }.getOrNull()
}

/** Allow YouTube Music SPA history normalization (e.g. dropping ?authuser=0) without crossing profiles. */
internal fun isSameYouTubeMusicSessionUrl(sessionUrl: String, currentUrl: String?): Boolean {
    if (currentUrl == null || !isYouTubeMusicPage(sessionUrl) || !isYouTubeMusicPage(currentUrl)) return false
    if (sessionUrl == currentUrl) return true
    val sessionUser = youTubeAuthUserFromUrl(sessionUrl)
    val currentUser = youTubeAuthUserFromUrl(currentUrl)
    return currentUser == null || sessionUser == null || sessionUser == currentUser
}

/** Return to Music in the same browser, including when a first-party landing fails. */
internal class YouTubeSignInHandoff(
    initialMusicCookie: String,
    initialGoogleCookie: String = "",
    private val nowMs: () -> Long = android.os.SystemClock::elapsedRealtime
) {
    private val initialMusic = signInToken(initialMusicCookie)
    private val initialGoogle = signInToken(initialGoogleCookie)
    private var forcedHome = false
    private var forcedWithMusicSession = false
    private var retriedHome = false
    private var googleReadyAt: Long? = null
    private var guestHomeAt: Long? = null

    fun redirect(url: String, musicCookie: String, googleCookie: String): String? {
        val page = youTubeSignInPage(url)
        if (page in setOf(YouTubeSignInPage.MusicHome, YouTubeSignInPage.Consent, YouTubeSignInPage.Blocked)) return null
        val freshMusic = signInToken(musicCookie)?.let { it != initialMusic } == true
        if (forcedHome && (!freshMusic || forcedWithMusicSession)) return null
        val freshGoogle = signInToken(googleCookie)?.let { it != initialGoogle } == true
        // A push challenge can finish in place. Give Google's own navigation a
        // chance to commit the YouTube cookies before taking over the redirect.
        val stalledAfterGoogleSignIn = if (freshGoogle) {
            val since = googleReadyAt ?: nowMs().also { googleReadyAt = it }
            nowMs() - since >= 2_000L
        } else {
            googleReadyAt = null
            false
        }
        if (page != YouTubeSignInPage.Landing && !freshMusic && !stalledAfterGoogleSignIn) return null
        forcedHome = true
        forcedWithMusicSession = freshMusic
        guestHomeAt = null
        return musicHomeFor(url)
    }

    /** An early Music page can hydrate as a guest before WebView commits the session. */
    fun retryMusicHome(url: String, failed: Boolean = false): String? {
        if (retriedHome || youTubeSignInPage(url) != YouTubeSignInPage.MusicHome) return null
        val since = guestHomeAt ?: nowMs().also { guestHomeAt = it }
        if (!failed && nowMs() - since < 1_500L) return null
        retriedHome = true
        return musicHomeFor(url)
    }

    private fun musicHomeFor(url: String): String {
        val user = youTubeAuthUserFromUrl(url)
        return if (user != null && user >= 0) "$YOUTUBE_MUSIC_HOME?authuser=$user" else YOUTUBE_MUSIC_HOME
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
    verifiedProfileName: suspend (YouTubeWebSession) -> String? = { null },
    onSignedOut: (String) -> Unit = {}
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
            if (identity != null && pageUrl == currentUrl() && navigation == currentNavigation()) {
                if (identity.opt("loggedIn") == false) {
                    onSignedOut(pageUrl)
                    delay(350L)
                    continue
                }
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
