package com.example.connections

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LastFmAuthTest {
    private val credentials = LastFmAppCredentials("app-key", "app-secret")

    private fun client(
        body: String,
        status: Int = 200,
        inspect: (Map<String, String>) -> Unit = {}
    ) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        assertEquals("https://ws.audioscrobbler.com/2.0/", request.url.toString())
        assertEquals("POST", request.method)
        assertNull(request.header("Cookie"))
        val form = request.body as FormBody
        inspect((0 until form.size).associate { form.name(it) to form.value(it) })
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .message("fixture")
            .code(status)
            .body(body.toResponseBody())
            .build()
    }.build()

    @Test fun authUrlUsesOfficialEndpointAndRejectsInvalidParameters() {
        assertEquals(
            "https://www.last.fm/api/auth/?api_key=app-key&token=tok_123-abc",
            LastFmClient.authUrl("app-key", "tok_123-abc")
        )
        assertThrows(IllegalArgumentException::class.java) { LastFmClient.authUrl("", "tok_123") }
        assertThrows(IllegalArgumentException::class.java) { LastFmClient.authUrl("app-key", "") }
        assertThrows(IllegalArgumentException::class.java) { LastFmClient.authUrl("app-key", "bad token") }
    }

    @Test fun requestAuthTokenSignsRequestAndDoesNotLeakSecrets() = runBlocking {
        val previous = LastFmConnection(enabled = false, nowPlaying = false, thresholdPercent = 75)
        val http = client("""{"token":"auth-token-xyz"}""") { form ->
            assertEquals("auth.getToken", form["method"])
            assertEquals("app-key", form["api_key"])
            assertEquals("json", form["format"])
            assertEquals(lastFmSignature(mapOf("api_key" to "app-key", "method" to "auth.getToken"), "app-secret"), form["api_sig"])
            assertFalse(form.containsKey("sk"))
            assertFalse(form.containsValue("app-secret"))
        }
        val request = LastFmClient.requestAuthToken(previous, credentials, http)
        assertEquals("auth-token-xyz", request.token)
        assertEquals("https://www.last.fm/api/auth/?api_key=app-key&token=auth-token-xyz", request.authUrl)
        assertEquals("app-key", request.connection.apiKey)
        assertEquals("app-secret", request.connection.secret)
        assertFalse(request.connection.enabled)
        assertFalse(request.toString().contains("auth-token-xyz"))
        assertFalse(request.toString().contains("app-secret"))
    }

    @Test fun missingBuildConfigurationFailsWithoutNetworkCallAndSavedCredentialsStillWork() = runBlocking {
        val calls = AtomicInteger()
        try {
            LastFmClient.requestAuthToken(LastFmConnection(), LastFmAppCredentials("", ""), client("{}") { calls.incrementAndGet() })
            fail("Expected LastFmConfigurationException")
        } catch (_: LastFmConfigurationException) { }
        assertEquals(0, calls.get())

        val existing = LastFmConnection("legacy-key", "legacy-secret", "old-session", "Listener")
        val request = LastFmClient.requestAuthToken(
            existing,
            LastFmAppCredentials("", ""),
            client("""{"token":"legacy-tok"}""") { assertEquals("legacy-key", it["api_key"]) }
        )
        assertEquals("legacy-tok", request.token)
        assertEquals("legacy-key", request.connection.apiKey)
        assertEquals("legacy-secret", request.connection.secret)
    }

    @Test fun invalidOrMissingTokenResponsesAreRejected() = runBlocking {
        for (body in listOf("{}", """{"token":""}""", """{"token":"has space"}""", """{"token":123}""")) {
            try {
                LastFmClient.requestAuthToken(LastFmConnection(), credentials, client(body))
                fail("Expected IOException for $body")
            } catch (_: IOException) { }
        }
    }

    @Test fun getSessionSignsRequestPreservesPreferencesAndClearsPendingToken() = runBlocking {
        val previous = LastFmConnection(enabled = false, nowPlaying = false, thresholdPercent = 75, pendingToken = "tok-1")
        val http = client("""{"session":{"key":"session-key-123","name":"Listener"}}""") { form ->
            assertEquals("auth.getSession", form["method"])
            assertEquals("tok-1", form["token"])
            assertEquals("app-key", form["api_key"])
            assertEquals("json", form["format"])
            assertEquals(
                lastFmSignature(mapOf("api_key" to "app-key", "method" to "auth.getSession", "token" to "tok-1"), "app-secret"),
                form["api_sig"]
            )
            assertFalse(form.containsKey("sk"))
            assertFalse(form.containsValue("app-secret"))
        }
        val connected = LastFmClient.getSession(" tok-1 ", previous, credentials, http)
        assertEquals(
            previous.copy(
                apiKey = "app-key",
                secret = "app-secret",
                session = "session-key-123",
                username = "Listener",
                pendingToken = ""
            ),
            connected
        )
        assertFalse(connected.toString().contains("session-key-123"))
        assertFalse(connected.toString().contains("app-secret"))
    }

    @Test fun getSessionParsesLastFmErrorCodeFromHttp403AndPreservesHttp4xxCodes() = runBlocking {
        val http403 = client("""{"error":14,"message":"Unauthorized Token"}""", status = 403)
        try {
            LastFmClient.getSession("tok-unapproved", LastFmConnection(), credentials, http403)
            fail("Expected LastFmException(14)")
        } catch (err: LastFmException) {
            assertEquals(LastFmClient.ERROR_TOKEN_UNAUTHORIZED, err.code)
        }

        for (status in listOf(400, 401, 403, 404, 429)) {
            try {
                LastFmClient.getSession("tok-1", LastFmConnection(), credentials, client("<html>err</html>", status = status))
                fail("Expected LastFmException($status)")
            } catch (err: LastFmException) {
                assertEquals(status, err.code)
                assertFalse(LastFmClient.isAwaitingApproval(err))
            }
        }

        for (body in listOf(
            "",
            "not-json",
            "{}",
            """{"session":{"name":"Listener"}}""",
            """{"session":{"key":"token"}}""",
            """{"session":{"key":123,"name":"Listener"}}""",
            """{"session":{"key":"token","name":""}}""",
            """{"session":{"key":"bad\nkey","name":"Listener"}}"""
        )) {
            try {
                LastFmClient.getSession("tok-1", LastFmConnection(), credentials, client(body))
                fail("Expected IOException for $body")
            } catch (err: IOException) {
                assertFalse("Malformed response must not be retried: $body", LastFmClient.isAwaitingApproval(err))
            }
        }
    }

    @Test fun awaitSessionPollsThroughUnauthorizedAndRecoverableNetworkErrors() = runTest {
        var asked = 0
        val expected = LastFmConnection("app-key", "app-secret", "sk-final", "Listener")
        val connected = LastFmClient.awaitSession("tok-1", LastFmConnection(), pollMs = 1, maxTransientRetries = 3) {
            asked++
            when (asked) {
                1 -> throw LastFmException(LastFmClient.ERROR_TOKEN_UNAUTHORIZED)
                2 -> throw SocketTimeoutException("read timeout")
                3 -> throw ConnectException("connection refused")
                4 -> throw LastFmException(503)
                5 -> throw LastFmException(LastFmClient.ERROR_TOKEN_UNAUTHORIZED)
                6 -> throw UnknownHostException("dns blip")
                else -> expected
            }
        }
        assertEquals(7, asked)
        assertEquals(expected, connected)
    }

    @Test fun awaitSessionStopsAfterBoundedTransientRetries() = runTest {
        var asked = 0
        try {
            LastFmClient.awaitSession("tok-1", LastFmConnection(), pollMs = 1, maxTransientRetries = 2) {
                asked++
                throw SocketException("connection reset")
            }
            fail("Expected SocketException after maxTransientRetries")
        } catch (_: SocketException) {
            assertEquals(3, asked)
        }
    }

    @Test fun awaitSessionStopsImmediatelyOnPermanentErrorsAndMalformedResponses() = runTest {
        val permanentFailures = listOf<Throwable>(
            LastFmException(LastFmClient.ERROR_TOKEN_EXPIRED),
            LastFmException(4),
            LastFmException(6),
            LastFmException(9),
            LastFmException(10),
            LastFmException(13),
            LastFmException(26),
            LastFmException(29),
            LastFmException(400),
            LastFmException(403),
            LastFmException(404),
            LastFmException(429),
            SSLException("tls failure"),
            IOException("Empty Last.fm response"),
            IOException("Missing Last.fm session"),
            LastFmConfigurationException()
        )
        for (error in permanentFailures) {
            var asked = 0
            try {
                LastFmClient.awaitSession("tok-1", LastFmConnection(), pollMs = 1) {
                    asked++
                    throw error
                }
                fail("Expected immediate failure for $error")
            } catch (caught: Throwable) {
                assertSame(error, caught)
                assertEquals("Must not retry $error", 1, asked)
            }
        }
    }

    @Test fun awaitSessionTimesOutAsExpired() = runTest {
        var now = 0L
        try {
            LastFmClient.awaitSession("tok-1", LastFmConnection(), pollMs = 5, timeoutMs = 12, now = { now }) {
                now += 5
                throw LastFmException(LastFmClient.ERROR_TOKEN_UNAUTHORIZED)
            }
            fail("Expected timeout as expired token")
        } catch (err: LastFmException) {
            assertEquals(LastFmClient.ERROR_TOKEN_EXPIRED, err.code)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun awaitSessionPropagatesCancellationCleanly() = runTest {
        var cancelled = false
        val job = async {
            try {
                LastFmClient.awaitSession("tok-1", LastFmConnection(), pollMs = 5_000) {
                    throw LastFmException(LastFmClient.ERROR_TOKEN_UNAUTHORIZED)
                }
            } catch (err: CancellationException) {
                cancelled = true
                throw err
            }
        }
        testScheduler.advanceTimeBy(100)
        job.cancelAndJoin()
        assertTrue(cancelled)
    }

    @Test fun isAwaitingApprovalClassifiesRetryableVsPermanentAccurately() {
        assertTrue(LastFmClient.isAwaitingApproval(LastFmException(14)))
        assertTrue(LastFmClient.isAwaitingApproval(LastFmException(8)))
        assertTrue(LastFmClient.isAwaitingApproval(LastFmException(11)))
        assertTrue(LastFmClient.isAwaitingApproval(LastFmException(16)))
        assertTrue(LastFmClient.isAwaitingApproval(LastFmException(500)))
        assertTrue(LastFmClient.isAwaitingApproval(LastFmException(502)))
        assertTrue(LastFmClient.isAwaitingApproval(LastFmException(503)))
        assertTrue(LastFmClient.isAwaitingApproval(LastFmException(504)))
        assertTrue(LastFmClient.isAwaitingApproval(SocketTimeoutException("timeout")))
        assertTrue(LastFmClient.isAwaitingApproval(ConnectException("connect")))
        assertTrue(LastFmClient.isAwaitingApproval(SocketException("reset")))
        assertTrue(LastFmClient.isAwaitingApproval(UnknownHostException("dns")))
        assertTrue(LastFmClient.isAwaitingApproval(EOFException("eof")))

        assertFalse(LastFmClient.isAwaitingApproval(IOException("generic parse failure")))
        assertFalse(LastFmClient.isAwaitingApproval(SSLException("cert invalid")))
        assertFalse(LastFmClient.isAwaitingApproval(LastFmException(4)))
        assertFalse(LastFmClient.isAwaitingApproval(LastFmException(10)))
        assertFalse(LastFmClient.isAwaitingApproval(LastFmException(13)))
        assertFalse(LastFmClient.isAwaitingApproval(LastFmException(15)))
        assertFalse(LastFmClient.isAwaitingApproval(LastFmException(26)))
        assertFalse(LastFmClient.isAwaitingApproval(LastFmException(29)))
        assertFalse(LastFmClient.isAwaitingApproval(LastFmException(400)))
        assertFalse(LastFmClient.isAwaitingApproval(LastFmException(401)))
        assertFalse(LastFmClient.isAwaitingApproval(LastFmException(403)))
        assertFalse(LastFmClient.isAwaitingApproval(LastFmException(404)))
        assertFalse(LastFmClient.isAwaitingApproval(LastFmException(429)))
        assertFalse(LastFmClient.isAwaitingApproval(CancellationException()))
        assertFalse(LastFmClient.isAwaitingApproval(null))
    }

    @Test fun webAuthSessionWorksWithNowPlayingAndScrobbling() = runBlocking {
        val session = LastFmClient.getSession(
            "tok-1",
            LastFmConnection(),
            credentials,
            client("""{"session":{"key":"web-session-key","name":"Listener"}}""")
        )
        val seenMethods = mutableListOf<String>()
        val http = client("""{"scrobbles":{"@attr":{"accepted":1}}}""") { form ->
            seenMethods += form["method"].orEmpty()
            assertEquals("web-session-key", form["sk"])
            assertEquals("app-key", form["api_key"])
            assertFalse(form.containsValue("app-secret"))
        }
        LastFmClient.call(session, "track.updateNowPlaying", mapOf("artist" to "Artist", "track" to "Song"), http)
        LastFmClient.call(
            session,
            "track.scrobble",
            mapOf("artist" to "Artist", "track" to "Song", "timestamp" to "1700000000"),
            http
        )
        assertEquals(listOf("track.updateNowPlaying", "track.scrobble"), seenMethods)
    }
}
