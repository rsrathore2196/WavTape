package com.example

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.connections.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class LastFmDirectLoginTest {
    private val credentials = LastFmAppCredentials("app-key", "app-secret")

    private fun client(body: String, status: Int = 200, inspect: (Map<String, String>) -> Unit = {}) =
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("https://ws.audioscrobbler.com/2.0/", request.url.toString())
            assertEquals("POST", request.method)
            assertNull(request.header("Cookie"))
            val form = request.body as FormBody
            inspect((0 until form.size).associate { form.name(it) to form.value(it) })
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture").code(status)
                .body(body.toResponseBody()).build()
        }.build()

    @Test fun webAuthSignsTokenAndSessionRequestsAndPreservesScrobblePreferences() = runBlocking(Dispatchers.IO) {
        val previous = LastFmConnection(enabled = false, nowPlaying = false, thresholdPercent = 75, pendingToken = "old-token")
        val tokenHttp = client("""{"token":"tok-abc"}""") { form ->
            assertEquals("auth.getToken", form["method"])
            assertEquals("app-key", form["api_key"])
            assertEquals("json", form["format"])
            assertFalse(form.containsKey("sk"))
            assertFalse(form.containsValue("app-secret"))
        }
        val auth = LastFmClient.requestAuthToken(previous, credentials, tokenHttp)
        assertEquals("https://www.last.fm/api/auth/?api_key=app-key&token=tok-abc", auth.authUrl)

        val sessionHttp = client("""{"session":{"key":"session-token","name":"Listener"}}""") { form ->
            assertEquals("auth.getSession", form["method"])
            assertEquals("tok-abc", form["token"])
            assertEquals("app-key", form["api_key"])
            assertEquals("json", form["format"])
            assertEquals(
                lastFmSignature(mapOf("api_key" to "app-key", "method" to "auth.getSession", "token" to "tok-abc"), "app-secret"),
                form["api_sig"]
            )
            assertFalse(form.containsKey("sk"))
            assertFalse(form.containsValue("app-secret"))
        }
        val connected = LastFmClient.getSession(auth.token, auth.connection, credentials, sessionHttp)
        assertEquals(
            previous.copy(
                apiKey = "app-key",
                secret = "app-secret",
                session = "session-token",
                username = "Listener",
                pendingToken = ""
            ),
            connected
        )
        assertFalse(connected.toString().contains("session-token"))
        assertFalse(credentials.toString().contains("app-secret"))
    }

    @Test fun missingBuildConfigurationFailsWithoutNetworkCall() = runBlocking(Dispatchers.IO) {
        var calls = 0
        try {
            LastFmClient.requestAuthToken(LastFmConnection(), LastFmAppCredentials("", ""), client("{}") { calls++ })
            fail("Expected a configuration error")
        } catch (_: LastFmConfigurationException) { }
        assertEquals(0, calls)
    }

    @Test fun savedCredentialsStillAllowExistingAccountsToReconnect() = runBlocking(Dispatchers.IO) {
        val old = LastFmConnection("legacy-key", "legacy-secret", "old-session", "Listener")
        val connected = LastFmClient.getSession(
            "tok-legacy",
            old,
            LastFmAppCredentials("", ""),
            client("""{"session":{"key":"new-session","name":"Listener"}}""") {
                assertEquals("legacy-key", it["api_key"])
            }
        )
        assertEquals("new-session", connected.session)
        assertEquals("legacy-secret", connected.secret)
    }

    @Test fun unapprovedAndIncompleteSessionsNeverProduceAConnection() = runBlocking(Dispatchers.IO) {
        try {
            LastFmClient.getSession("tok-1", LastFmConnection(), credentials, client("""{"error":14}""", status = 403))
            fail("Expected unauthorized token error")
        } catch (failure: LastFmException) {
            assertEquals(LastFmClient.ERROR_TOKEN_UNAUTHORIZED, failure.code)
        }
        for (body in listOf(
            "{}",
            """{"session":{"name":"Listener"}}""",
            """{"session":{"key":"token"}}""",
            """{"session":{"key":123,"name":"Listener"}}""",
            """{"session":{"key":"token","name":null}}"""
        )) {
            try {
                LastFmClient.getSession("tok-1", LastFmConnection(), credentials, client(body))
                fail("Expected an invalid session failure")
            } catch (_: IOException) { }
        }
    }
}
