package com.example.connections

import android.app.Application
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class YouTubeWebSignInTest {
    private val music = "https://music.youtube.com/"
    private val identity = """{"loggedIn":true,"name":"Music profile","sync":"profile||account","user":"2"}"""

    @Test fun googleFlowReturnsDirectlyToMusicForSignInAndProfileSelection() {
        for (manage in listOf(false, true)) {
            val start = android.net.Uri.parse(youTubeSignInStart(manage))
            assertEquals("accounts.google.com", start.host)
            assertEquals(if (manage) "/AccountChooser" else "/ServiceLogin", start.path)
            assertEquals(music, start.getQueryParameter("continue"))
        }
    }

    @Test fun secondFactorWaitsForNewAuthenticationAndFinishesInTheSameBrowser() {
        val oldCookie = "SAPISID=old; SID=old"
        var now = 1_000L
        val handoff = YouTubeSignInHandoff(oldCookie, oldCookie) { now }
        val challenge = "https://accounts.google.com/v3/signin/challenge/dp?authuser=2"
        assertNull(handoff.redirect(challenge, oldCookie, oldCookie))
        assertNull(handoff.redirect(challenge, "SAPISID=partial", oldCookie))
        val newGoogleCookie = "SAPISID=google; SID=google"
        val newMusicCookie = "__Secure-3PAPISID=music; __Secure-3PSID=music"
        assertNull(handoff.redirect(challenge, oldCookie, newGoogleCookie))
        now += 2_000
        assertEquals("${music}?authuser=2", handoff.redirect(challenge, oldCookie, newGoogleCookie))
        assertNull(handoff.redirect(challenge, oldCookie, newGoogleCookie))
        assertEquals("${music}?authuser=2", handoff.redirect(challenge, newMusicCookie, newGoogleCookie))
        assertNull(handoff.redirect(challenge, newMusicCookie, newGoogleCookie))
    }

    @Test fun googleDashboardCanResumeButUntrustedPagesCannotTriggerAHandoff() {
        val handoff = YouTubeSignInHandoff("")
        val cookie = "SAPISID=new; SID=new"
        assertNull(handoff.redirect("https://accounts.google.com.evil.test/", cookie, ""))
        assertNull(handoff.redirect("https://lh3.googleusercontent.com/", cookie, ""))
        val dashboard = "https://myaccount.google.com/u/1/"
        assertEquals("${music}?authuser=1", handoff.redirect(dashboard, "", ""))
        assertNull(handoff.redirect(dashboard, "", ""))
        assertNull(handoff.redirect(music, cookie, ""))
    }

    @Test fun onlySignInAndConsentPagesCanBeUsedInteractively() {
        assertTrue(youTubeSignInPage("https://accounts.google.com/v3/signin/challenge/dp").interactive)
        assertTrue(youTubeSignInPage("https://consent.youtube.com/m").interactive)
        val exchange = "https://accounts.youtube.com/accounts/SetSID"
        assertEquals(YouTubeSignInPage.CookieExchange, youTubeSignInPage(exchange))
        assertNull(YouTubeSignInHandoff("").redirect(exchange, "", ""))
        for (url in listOf(music, "${music}watch?v=somevideo", "https://m.youtube.com/oops",
            "https://www.youtube.com/signin", exchange, "https://myaccount.google.com/")) {
            assertFalse(youTubeSignInPage(url).interactive)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun unsuccessfulRegularYouTubeReturnAndGuestMusicPageRecoverInTheSameAttempt() = runTest {
        val handoff = YouTubeSignInHandoff("", nowMs = { testScheduler.currentTime })
        val failedReturn = "https://www.youtube.com/error?authuser=2&next=https://untrusted.test/"
        var url = requireNotNull(handoff.redirect(failedReturn, "", ""))
        assertEquals("${music}?authuser=2", url)
        assertNull(handoff.redirect(failedReturn, "", ""))
        var navigation = 1
        val session = awaitYouTubeWebSession({ url },
            readIdentity = { if (navigation == 1) """{"loggedIn":false}""" else identity },
            readCookie = {
                assertEquals("Cookies on a guest page cannot complete the connection", 2, navigation)
                "SAPISID=fixture"
            },
            currentNavigation = { navigation },
            onSignedOut = { guestUrl ->
                handoff.retryMusicHome(guestUrl)?.let { retry ->
                    url = retry
                    navigation++
                }
            })
        assertEquals(2, navigation)
        assertEquals("Music profile", session?.name)
        assertEquals("2", session?.user)
        assertNull(handoff.retryMusicHome(url, failed = true))
    }

    @Test fun aMusicLoadFailureCanRetryOnlyOnceAndKeepsTheChosenProfile() {
        val handoff = YouTubeSignInHandoff("")
        assertNull(handoff.retryMusicHome("https://www.youtube.com/oops", failed = true))
        val selected = "${music}?authuser=4"
        assertEquals(selected, handoff.retryMusicHome("$selected&other=ignored", failed = true))
        assertNull(handoff.retryMusicHome(selected, failed = true))
    }

    @Test fun firstConnectionWaitsForThePageAndCookiesWithoutReopening() = runTest {
        var evaluations = 0
        val session = awaitYouTubeWebSession(
            currentUrl = { music },
            readIdentity = { if (++evaluations == 1) "null" else identity },
            readCookie = { if (evaluations == 2) "PREF=anonymous" else "__Secure-3PAPISID=fixture" }
        )
        assertEquals(3, evaluations)
        assertEquals("Music profile", session?.name)
        assertEquals("profile", session?.profile)
        assertEquals("2", session?.user)
        assertFalse(session.toString().contains("fixture"))
    }

    @Test fun discardsAReplyAfterNavigationLeavesTheMusicOrigin() = runTest {
        var url = music
        val session = awaitYouTubeWebSession({ url }, readIdentity = {
            url = "https://accounts.google.com/ServiceLogin"
            identity
        }, readCookie = { error("Cookies must only be read on YouTube Music") }, timeoutMs = 1_000L)
        assertNull(session)
    }

    @Test fun doesNotPairThePreviousProfilesIdentityWithCookiesAfterSameOriginNavigation() = runTest {
        var url = "${music}?authuser=1"
        var evaluations = 0
        val session = awaitYouTubeWebSession({ url }, readIdentity = {
            if (++evaluations == 1) {
                url = "${music}?authuser=2"
                """{"loggedIn":true,"name":"Previous profile","user":"1"}"""
            } else identity
        }, readCookie = {
            assertEquals(2, evaluations)
            "SAPISID=fixture"
        })
        assertEquals("2", session?.user)
        assertEquals(url, session?.pageUrl)
    }

    @Test fun retriesAfterTheDocumentReloadsAtTheSameUrl() = runTest {
        var navigation = 5
        var evaluations = 0
        val session = awaitYouTubeWebSession({ music }, readIdentity = {
            if (++evaluations == 1) navigation++
            identity
        }, readCookie = {
            assertEquals(2, evaluations)
            "SAPISID=fixture"
        }, currentNavigation = { navigation })
        assertEquals(6, session?.navigation)
    }

    @Test fun disconnectCleanupContinuesWhenTheSettingsPageCloses() = runTest {
        val credentialsRemoved = CompletableDeferred<Unit>()
        val completeRemoval = CompletableDeferred<Unit>()
        val browserCleared = CompletableDeferred<String>()
        val disconnect = launch {
            disconnectBrowserAccount("youtube", clearBrowserData = { browserCleared.complete(it) }) {
                credentialsRemoved.complete(Unit)
                completeRemoval.await()
            }
        }
        credentialsRemoved.await()
        disconnect.cancel()
        completeRemoval.complete(Unit)
        disconnect.join()
        assertTrue(browserCleared.isCompleted)
        assertEquals("youtube", browserCleared.await())
    }

    @Test fun aStalledScriptCallbackTimesOutAndLeavesThePageRetryable() = runTest {
        assertNull(awaitYouTubeWebSession({ music }, { awaitCancellation() }, { error("No identity") }, timeoutMs = 700))
        assertNotNull(awaitYouTubeWebSession({ music }, { identity }, { "SAPISID=fixture" }))
    }

    @Test fun aDroppedJavascriptReplyCanRecoverDuringTheFirstConnection() = runTest {
        var evaluations = 0
        val session = awaitYouTubeWebSession({ music }, {
            if (++evaluations == 1) awaitCancellation() else identity
        }, { "SAPISID=fixture" })
        assertEquals(2, evaluations)
        assertNotNull(session)
    }

    @Test fun anAnonymousPageDoesNotReuseAnOldCookie() = runTest {
        assertNull(awaitYouTubeWebSession({ music }, { """{"loggedIn":false}""" },
            { error("A signed-out page must never use a previous session") }, timeoutMs = 700))
    }

    @Test fun firstPartyCookieCompletesSignInWithoutWaitingForASecondLogin() = runTest {
        val session = awaitYouTubeWebSession({ music }, { identity }, { "__Secure-1PAPISID=fixture" })
        assertEquals("Music profile", session?.name)
        assertEquals("2", session?.user)
    }

    @Test fun missingWebLoginFlagRequiresAnAuthenticatedProfileReply() = runTest {
        val configuration = """{"name":"YouTube Music","visitor":"visitor","user":"1"}"""
        var attempts = 0
        val session = awaitYouTubeWebSession({ music }, { configuration }, { "SAPISID=fixture" },
            verifiedProfileName = { candidate ->
                assertEquals("1", candidate.user)
                if (++attempts == 1) null else "Verified profile"
            })
        assertEquals(2, attempts)
        assertEquals("Verified profile", session?.name)
    }

    @Test fun aVerifiedReplyIsDiscardedIfTheBrowserNavigatedWhileItWasLoading() = runTest {
        var url = music
        val session = awaitYouTubeWebSession({ url }, { """{"loggedIn":null}""" }, { "SAPISID=fixture" },
            timeoutMs = 2_000L, verifiedProfileName = {
                url = "https://accounts.google.com/AccountChooser"
                "Previous profile"
            })
        assertNull(session)
    }

    @Test fun youtubeMusicHomeAndSubpathsAreNeverShownInteractively() {
        assertEquals(YouTubeSignInPage.MusicHome, youTubeSignInPage(music))
        assertEquals(YouTubeSignInPage.MusicHome, youTubeSignInPage("${music}home"))
        assertFalse(youTubeSignInPage("${music}home").interactive)
        assertTrue(shouldShowYouTubeWebView("https://accounts.google.com/v3/signin/identifier", pageRevealed = true, saving = false, completed = false, loadFailed = false))
        assertTrue(shouldShowYouTubeWebView("https://consent.youtube.com/m", pageRevealed = true, saving = false, completed = false, loadFailed = false))
        assertFalse(shouldShowYouTubeWebView("https://accounts.google.com/v3/signin/identifier", pageRevealed = false, saving = false, completed = false, loadFailed = false))
        assertFalse(shouldShowYouTubeWebView("https://accounts.google.com/v3/signin/identifier", pageRevealed = true, saving = true, completed = false, loadFailed = false))
        assertFalse(shouldShowYouTubeWebView("https://accounts.google.com/v3/signin/identifier", pageRevealed = true, saving = false, completed = true, loadFailed = false))
        assertFalse(shouldShowYouTubeWebView("https://accounts.google.com/v3/signin/identifier", pageRevealed = true, saving = false, completed = false, loadFailed = true))
        for (nonInteractive in listOf(
            music,
            "${music}home",
            "${music}watch?v=dQw4w9WgXcQ",
            "${music}explore",
            "https://accounts.youtube.com/accounts/SetSID",
            "https://myaccount.google.com/",
            "https://www.youtube.com/"
        )) {
            assertFalse(nonInteractive, shouldShowYouTubeWebView(nonInteractive, pageRevealed = true, saving = false, completed = false, loadFailed = false))
        }
    }

    @Test fun browsingRoutesOnYouTubeMusicAreBlockedWhileAuthRedirectsRemainAllowed() {
        for (browseUrl in listOf(
            "${music}watch?v=dQw4w9WgXcQ",
            "${music}playlist?list=LM",
            "${music}explore",
            "${music}library",
            "${music}search?q=test",
            "${music}channel/UC123"
        )) {
            assertTrue(browseUrl, shouldBlockYouTubeMainFrameNavigation(browseUrl, currentPageUrl = music, completed = false))
        }
        assertFalse(shouldBlockYouTubeMainFrameNavigation("${music}?authuser=1", currentPageUrl = music, completed = false))
        assertFalse(shouldBlockYouTubeMainFrameNavigation("${music}home", currentPageUrl = music, completed = false))
        assertFalse(shouldBlockYouTubeMainFrameNavigation("https://accounts.google.com/ServiceLogin?passive=true", currentPageUrl = music, completed = false))
        assertFalse(shouldBlockYouTubeMainFrameNavigation("https://accounts.youtube.com/accounts/SetSID", currentPageUrl = music, completed = false))
        assertFalse(shouldBlockYouTubeMainFrameNavigation("https://consent.youtube.com/m", currentPageUrl = music, completed = false))
        assertTrue(shouldBlockYouTubeMainFrameNavigation(music, currentPageUrl = music, completed = true))
        assertTrue(shouldBlockYouTubeMainFrameNavigation("https://accounts.google.com/ServiceLogin", currentPageUrl = music, completed = true))
    }

    @Test fun sameSessionUrlAllowsMusicSpaNormalizationWithoutCrossingProfiles() {
        assertTrue(isSameYouTubeMusicSessionUrl("${music}?authuser=0", music))
        assertTrue(isSameYouTubeMusicSessionUrl("${music}?authuser=2", "${music}home"))
        assertTrue(isSameYouTubeMusicSessionUrl(music, "${music}?authuser=1"))
        assertTrue(isSameYouTubeMusicSessionUrl("${music}?authuser=2", "${music}?authuser=2&hl=en"))
        assertFalse(isSameYouTubeMusicSessionUrl("${music}?authuser=1", "${music}?authuser=2"))
        assertFalse(isSameYouTubeMusicSessionUrl(music, "https://accounts.google.com/ServiceLogin"))
        assertFalse(isSameYouTubeMusicSessionUrl(music, null))
    }

    @Test fun postLoginRedirectToMusicHomeConfirmsSavesAndReturnsAutomaticallyWithoutExposure() = runTest {
        var now = 1_000L
        val handoff = YouTubeSignInHandoff("", "", nowMs = { now })
        val postSignInLanding = "https://myaccount.google.com/u/1/"
        assertFalse(shouldShowYouTubeWebView(postSignInLanding, pageRevealed = true, saving = false, completed = false, loadFailed = false))
        val redirectedHome = requireNotNull(handoff.redirect(postSignInLanding, "", ""))
        assertEquals("${music}?authuser=1", redirectedHome)
        assertFalse(shouldShowYouTubeWebView(redirectedHome, pageRevealed = true, saving = false, completed = false, loadFailed = false))

        var currentUrl = redirectedHome
        val session = awaitYouTubeWebSession(
            currentUrl = { currentUrl },
            readIdentity = { """{"loggedIn":true,"name":"Listener","sync":"channel||account","user":"1"}""" },
            readCookie = { "SAPISID=fixture; SID=fixture" },
            currentNavigation = { 3 }
        )
        assertNotNull(session)
        // Simulate YouTube Music SPA stripping ?authuser=1 right after session verification.
        currentUrl = music
        assertTrue(isSameYouTubeMusicSessionUrl(session!!.pageUrl, currentUrl))
        assertEquals("Listener", session.name)
        assertEquals("1", session.user)
        assertTrue(shouldBlockYouTubeMainFrameNavigation("${music}watch?v=abc", currentUrl, completed = true))
    }
}
