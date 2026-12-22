package com.example.assistant

import android.app.Application
import com.example.connections.AssistantConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GeminiClientTest {
    private val connection = AssistantConnection("example-test-key", "test-revision", enabled = true, verified = true)
    private val schema = jsonObject("value" to jsonString())
    private val hydrogen = "gemini-4-hydrogen"
    private val flash = "gemini-3.8-flash"
    private val flashLite = "gemini-3.5-flash-lite"

    @Test fun generateContentUsesTaskThinkingAndStructuredOutputAcrossFallbacks() = runBlocking {
        for (task in listOf(
            GeminiTask.RECOMMENDATION,
            GeminiTask.QUICK_RECOMMENDATION,
            GeminiTask.ADAPTIVE_SOUND,
            GeminiTask.LYRICS,
            GeminiTask.PULSE
        )) {
            val fixture = Fixture { model ->
                if (model == flash) answer("""{"value":"verified"}""", "gemini-3.8-flash-001")
                else Reply(404)
            }
            val result = fixture.client.structured(connection, "Task", JSONObject().put("title", "Example"), schema, task)
            assertEquals("verified", result.output.getString("value"))
            assertEquals("gemini-3.8-flash-001", result.model)
            assertTrue(fixture.models().contains(flash))
            for (request in fixture.requests) {
                val json = request.payload()
                val config = json.getJSONObject("generationConfig")
                val thinking = config.getJSONObject("thinkingConfig")
                val expected = if (task == GeminiTask.PULSE) "MEDIUM" else "LOW"
                assertEquals(expected, thinking.getString("thinkingLevel"))
                assertFalse(thinking.getBoolean("includeThoughts"))
                assertEquals(setOf("thinkingLevel", "includeThoughts"), thinking.keys().asSequence().toSet())
                val format = config.getJSONObject("responseFormat").getJSONObject("text")
                assertEquals("APPLICATION_JSON", format.getString("mimeType"))
                assertEquals(schema.toString(), format.getJSONObject("schema").toString())
                assertFalse(config.has("maxOutputTokens"))
                assertFalse(json.has("tools"))
                assertFalse(json.has("cachedContent"))
                assertEquals("https", request.url.scheme)
                assertEquals("generativelanguage.googleapis.com", request.url.host)
                assertTrue(request.url.encodedPath.startsWith("/v1beta/models/"))
                assertTrue(request.url.encodedPath.endsWith(":generateContent"))
                assertNull(request.url.query)
                assertEquals(connection.key, request.header("x-goog-api-key"))
                assertTrue(request.body!!.isOneShot())
            }
        }
    }

    @Test fun validationRequiresAnActualBooleanAnswerAndReportsServingVersion() = runBlocking {
        val valid = Fixture { answer("""{"ok":true}""", "models/gemini-3.5-flash-lite-001") }
        assertEquals("gemini-3.5-flash-lite-001", valid.client.validate(connection.key))
        val config = valid.requests.single().payload().getJSONObject("generationConfig")
        assertEquals("LOW", config.getJSONObject("thinkingConfig").getString("thinkingLevel"))
        val keySchema = config.getJSONObject("responseFormat").getJSONObject("text").getJSONObject("schema")
        assertEquals("boolean", keySchema.getJSONObject("properties").getJSONObject("ok").getString("type"))

        val fallback = Fixture { if (it == flashLite) Reply(404) else answer("""{"ok":true}""", "models/$hydrogen-001") }
        assertEquals("$hydrogen-001", fallback.client.validate(connection.key))
        assertEquals(listOf(flashLite, hydrogen), fallback.models())

        for (reply in listOf(
            Reply(200),
            answer(""),
            answer("""{"ok":"true"}"""),
            answer("""{"ok":false}"""),
            answer("""{"ok":true}""", finish = "MAX_TOKENS"),
            Reply(200, """{"promptFeedback":{"blockReason":"SAFETY"}}""")
        )) {
            val fixture = Fixture { reply }
            assertEquals(AiFailure.RESPONSE, failure { fixture.client.validate(connection.key) }.reason)
            assertEquals(listOf(flashLite), fixture.models())
        }

        val neverCalled = Fixture { error("Malformed keys must be rejected before HTTP") }
        assertEquals(AiFailure.KEY, failure { neverCalled.client.validate("a key with a space") }.reason)
        assertTrue(neverCalled.requests.isEmpty())
    }

    @Test fun unknownFutureCompatibleModelIsDiscoveredAndUsedInUnrestrictedModeOnly() = runBlocking {
        val futureModel = "gemini-7.5-flash"
        val unrestricted = Fixture(
            advertised = listOf("gemini-2.5-flash", futureModel, "gemini-4-carbon"),
            policy = GeminiCompatibilityPolicy.empty,
            selectionMode = GeminiModelSelectionMode.UNRESTRICTED
        ) { model ->
            if (model == futureModel) answer("""{"value":"future-ok"}""", "gemini-7.5-flash-001")
            else Reply(404)
        }
        val result = unrestricted.generate()
        assertEquals("gemini-7.5-flash-001", result.model)
        assertEquals("future-ok", result.output.getString("value"))
        assertEquals(listOf(futureModel), unrestricted.models())

        // In FREE_TIER_ONLY mode, unknown or paid-only models must never be selected.
        val restricted = Fixture(
            advertised = listOf("gemini-4-carbon", "gemini-4-neon", futureModel),
            policy = GeminiCompatibilityPolicy.safeDefaults,
            selectionMode = GeminiModelSelectionMode.FREE_TIER_ONLY
        ) { error("Must never call unverified or paid-only model") }
        val err = failure { restricted.generate() }
        assertEquals(AiFailure.MODEL, err.reason)
        assertEquals(AiErrorDetail.NO_ELIGIBLE_FREE_TIER_MODEL, err.detail)
        assertTrue(restricted.requests.isEmpty())
    }

    @Test fun freeTierOnlyModeNeverFallsBackToPaidOrUnknownWhenVerifiedModelFails() = runBlocking {
        val fixture = Fixture(
            advertised = listOf("gemini-4-hydrogen", "gemini-4-carbon", "gemini-unknown-flash"),
            policy = GeminiCompatibilityPolicy.safeDefaults,
            selectionMode = GeminiModelSelectionMode.FREE_TIER_ONLY
        ) { model ->
            if (model == "gemini-4-hydrogen") Reply(404)
            else error("Must not fall back to $model")
        }
        val err = failure { fixture.generate() }
        assertEquals(AiFailure.MODEL, err.reason)
        assertEquals(listOf("gemini-4-hydrogen"), fixture.models())

        // Unavailable/empty eligibility metadata also fails safely in FREE_TIER_ONLY mode.
        val noMetadata = Fixture(
            advertised = listOf("gemini-4-hydrogen"),
            policy = GeminiCompatibilityPolicy.empty,
            selectionMode = GeminiModelSelectionMode.FREE_TIER_ONLY
        ) { error("Must not call models when eligibility metadata is unavailable") }
        val noMetaErr = failure { noMetadata.generate() }
        assertEquals(AiFailure.MODEL, noMetaErr.reason)
        assertEquals(AiErrorDetail.NO_ELIGIBLE_FREE_TIER_MODEL, noMetaErr.detail)
        assertTrue(noMetadata.requests.isEmpty())
    }

    @Test fun incompatibleModelsAreSafelyExcludedDuringDiscovery() = runBlocking {
        val page = JSONObject().put(
            "models", JSONArray(
                listOf(
                    modelEntry("text-embedding-004", listOf("embedContent")),
                    modelEntry("embedding-001", listOf("generateContent")),
                    modelEntry("gemini-2.5-flash-image", listOf("generateContent")),
                    modelEntry("gemini-2.5-flash-preview-tts", listOf("generateContent")),
                    modelEntry("gemini-2.5-flash-native-audio-latest", listOf("generateContent")),
                    modelEntry("imagen-3.0-generate-002", listOf("predict")),
                    modelEntry("veo-2.0-generate-001", listOf("predictLongRunning")),
                    modelEntry("gemini-live-2.5-flash-preview", listOf("generateContent")),
                    modelEntry("gemini-zero-output", listOf("generateContent"), outputLimit = 0),
                    modelEntry("gemini-no-generate", listOf("countTokens")),
                    modelEntry("gemini-9.0-flash", listOf("generateContent"), inputLimit = 128_000, outputLimit = 8_192)
                )
            )
        )
        val discovery = GeminiModelDiscovery { 0L }
        val models = discovery.models("cred-1") { page }
        assertEquals(listOf("gemini-9.0-flash"), models.map { it.id })
    }

    @Test fun discoveryPaginatesAndIsCachedPerCredential() = runBlocking {
        val calls = mutableListOf<String?>()
        val discovery = GeminiModelDiscovery { 0L }
        val found = discovery.models("cred-a") { pageToken ->
            calls.add(pageToken)
            if (pageToken == null) {
                JSONObject()
                    .put("models", JSONArray().put(modelEntry("gemini-2.5-flash", listOf("generateContent"))))
                    .put("nextPageToken", "page-2")
            } else {
                JSONObject()
                    .put("models", JSONArray().put(modelEntry("gemini-3.0-flash", listOf("generateContent"))))
            }
        }
        assertEquals(listOf(null, "page-2"), calls)
        assertEquals(listOf("gemini-2.5-flash", "gemini-3.0-flash"), found.map { it.id })
        // Subsequent call reuses cache.
        discovery.models("cred-a") { error("Expected cached discovery") }
        // Different credential triggers fresh discovery.
        discovery.models("cred-b") {
            calls.add("cred-b")
            JSONObject().put("models", JSONArray().put(modelEntry("gemini-4.0-flash", listOf("generateContent"))))
        }
        assertEquals(listOf(null, "page-2", "cred-b"), calls)
    }

    @Test fun rankingMatchesTaskTierAndAdaptsToLatencyAndReliability() {
        val health = GeminiModelHealth { 0L }
        val discovered = listOf(
            DiscoveredGeminiModel("gemini-3.0-pro"),
            DiscoveredGeminiModel("gemini-3.0-flash"),
            DiscoveredGeminiModel("gemini-3.0-flash-lite")
        )
        val quick = health.rank("c", discovered, GeminiTask.QUICK_RECOMMENDATION, GeminiCompatibilityPolicy.empty, GeminiModelSelectionMode.UNRESTRICTED)
        assertEquals("gemini-3.0-flash-lite", quick.first().id)

        val pulse = health.rank("c", discovered, GeminiTask.PULSE, GeminiCompatibilityPolicy.empty, GeminiModelSelectionMode.UNRESTRICTED)
        assertEquals("gemini-3.0-pro", pulse.first().id)

        val rec = health.rank("c", discovered, GeminiTask.RECOMMENDATION, GeminiCompatibilityPolicy.empty, GeminiModelSelectionMode.UNRESTRICTED)
        assertEquals("gemini-3.0-flash", rec.first().id)

        // When flash-lite becomes slow/unreliable, healthy fast flash overtakes it for quick tasks.
        health.recordFailure("c", "gemini-3.0-flash-lite", AssistantApiException(AiFailure.NETWORK, httpStatus = 502))
        health.recordSuccess("c", "gemini-3.0-flash", 180L)
        val adapted = health.rank("c", discovered, GeminiTask.QUICK_RECOMMENDATION, GeminiCompatibilityPolicy.empty, GeminiModelSelectionMode.UNRESTRICTED)
        assertEquals("gemini-3.0-flash", adapted.first().id)
    }

    @Test fun capabilityAdaptationRetriesWithoutThinkingOrWithLegacySchemaFormat() = runBlocking {
        // 1. Unsupported thinkingConfig -> retry once without thinkingConfig and remember it.
        val thinkingCalls = AtomicInteger()
        val thinkingFixture = Fixture(advertised = listOf("gemini-2.0-flash"), selectionMode = GeminiModelSelectionMode.UNRESTRICTED) { _ ->
            if (thinkingCalls.incrementAndGet() == 1) {
                Reply(400, """{"error":{"status":"INVALID_ARGUMENT","message":"Unknown name thinkingConfig in generationConfig"}}""")
            } else {
                answer("""{"value":"no-thinking-ok"}""")
            }
        }
        assertEquals("no-thinking-ok", thinkingFixture.generate().output.getString("value"))
        assertEquals(2, thinkingFixture.requests.size)
        assertTrue(thinkingFixture.requests[0].payload().getJSONObject("generationConfig").has("thinkingConfig"))
        assertFalse(thinkingFixture.requests[1].payload().getJSONObject("generationConfig").has("thinkingConfig"))
        // Subsequent call skips thinkingConfig immediately.
        thinkingFixture.generate()
        assertFalse(thinkingFixture.requests[2].payload().getJSONObject("generationConfig").has("thinkingConfig"))

        // 2. Unsupported responseFormat -> retry once with responseMimeType + responseSchema.
        val schemaCalls = AtomicInteger()
        val schemaFixture = Fixture(advertised = listOf("gemini-2.5-flash"), selectionMode = GeminiModelSelectionMode.UNRESTRICTED) { _ ->
            if (schemaCalls.incrementAndGet() == 1) {
                Reply(400, """{"error":{"status":"INVALID_ARGUMENT","message":"Unknown name \"responseFormat\": Cannot find field."}}""")
            } else {
                answer("""{"value":"legacy-schema-ok"}""")
            }
        }
        assertEquals("legacy-schema-ok", schemaFixture.generate().output.getString("value"))
        val secondConfig = schemaFixture.requests[1].payload().getJSONObject("generationConfig")
        assertFalse(secondConfig.has("responseFormat"))
        assertEquals("application/json", secondConfig.getString("responseMimeType"))
        assertEquals(schema.toString(), secondConfig.getJSONObject("responseSchema").toString())

        // 3. Model rejecting structured output completely falls back to the next model.
        val fallbackFixture = Fixture(advertised = listOf("gemini-4.0-flash", "gemini-3.0-flash"), selectionMode = GeminiModelSelectionMode.UNRESTRICTED) { model ->
            if (model == "gemini-4.0-flash") {
                Reply(400, """{"error":{"status":"INVALID_ARGUMENT","message":"JSON mode is not enabled for this model"}}""")
            } else {
                answer("""{"value":"fallback-ok"}""")
            }
        }
        assertEquals("gemini-3.0-flash", fallbackFixture.generate().model)
        assertEquals(listOf("gemini-4.0-flash", "gemini-3.0-flash"), fallbackFixture.models())
    }

    @Test fun transientServerAndSocketFailuresRetryOnceThenAdvanceToFallback() = runBlocking {
        var now = 0L
        val sleeps = mutableListOf<Long>()
        val attemptsByModel = mutableMapOf<String, Int>()
        val fixture = Fixture(
            now = { now },
            advertised = listOf(hydrogen, flash, flashLite),
            sleep = { sleeps.add(it); now += it }
        ) { model ->
            val count = (attemptsByModel[model] ?: 0) + 1
            attemptsByModel[model] = count
            when {
                model == hydrogen -> Reply(502)
                model == flash && count == 1 -> throw SocketTimeoutException("read timed out")
                model == flash -> answer("""{"value":"recovered"}""")
                else -> error("Should recover on $flash")
            }
        }
        val result = fixture.generate()
        assertEquals(flash, result.model)
        assertEquals(listOf(hydrogen, hydrogen, flash, flash), fixture.models())
        assertEquals(2, sleeps.size)
        assertTrue(sleeps.all { it in 200L..350L })

        // Model-specific 404 advances immediately with no backoff sleep.
        val noSleep = mutableListOf<Long>()
        val missFixture = Fixture(
            advertised = listOf(hydrogen, flash),
            sleep = { noSleep.add(it) }
        ) { model -> if (model == hydrogen) Reply(404) else answer("""{"value":"ok"}""") }
        assertEquals(flash, missFixture.generate().model)
        assertTrue(noSleep.isEmpty())
    }

    @Test fun dnsRetriesOnceAndStopsWhileSslFailsImmediatelyAndSocketResetFallsBack() = runBlocking {
        val dnsSleeps = mutableListOf<Long>()
        val dnsFixture = Fixture(sleep = { dnsSleeps.add(it) }) { throw UnknownHostException("offline") }
        val dnsErr = failure { dnsFixture.generate() }
        assertEquals(AiFailure.NETWORK, dnsErr.reason)
        assertEquals(AiErrorDetail.DNS, dnsErr.detail)
        assertEquals(listOf(hydrogen, hydrogen), dnsFixture.models())
        assertEquals(1, dnsSleeps.size)

        val sslFixture = Fixture { throw SSLException("handshake failed") }
        val sslErr = failure { sslFixture.generate() }
        assertEquals(AiFailure.NETWORK, sslErr.reason)
        assertEquals(AiErrorDetail.TLS, sslErr.detail)
        assertEquals(listOf(hydrogen), sslFixture.models())

        val resetFixture = Fixture(advertised = listOf(hydrogen, flash)) { model ->
            if (model == hydrogen) throw SocketException("Connection reset")
            else answer("""{"value":"ok"}""")
        }
        assertEquals(flash, resetFixture.generate().model)
        assertEquals(listOf(hydrogen, hydrogen, flash), resetFixture.models())
    }

    @Test fun modelQuotaSkipsOnlyTheNamedModelAndHonorsLongRetryDelays() = runBlocking {
        var now = 0L
        var flashUnavailable = false
        val fixture = Fixture({ now }) { model ->
            when {
                model == hydrogen && now < 900_000L -> Reply(429, quota(model, retryDelay = "60.9s"), "900")
                model == flash && flashUnavailable -> Reply(404)
                else -> answer("""{"value":"ok"}""")
            }
        }
        assertEquals(flash, fixture.generate().model)
        now = 899_999L
        assertFalse(fixture.client.isQuotaLimited(connection.key))
        assertEquals(flash, fixture.generate(connection.copy(revision = "another-revision")).model)
        assertEquals(listOf(hydrogen, flash, flash), fixture.models())
        // While hydrogen is still cooling down (899_999ms), flash being unavailable cannot fall back to hydrogen.
        flashUnavailable = true
        assertEquals(flashLite, fixture.generate().model)
        // Once the 900s Retry-After expires, hydrogen is immediately eligible again (no longer gated).
        now = 900_000L
        assertEquals(hydrogen, fixture.generate().model)
    }

    @Test fun unknownSharedOrMixedQuotaStopsTheWholeChain() = runBlocking {
        val replies = listOf(
            Reply(429, """{"error":{"message":"quota exceeded for gemini-4-hydrogen"}}""", "42"),
            Reply(429, quota(null), "42"),
            Reply(429, quota(hydrogen, null), "42"),
            Reply(429, quota(flash), "42")
        )
        for (reply in replies) {
            var now = 0L
            val fixture = Fixture({ now }) { if (now < 42_000L) reply else answer("""{"value":"ok"}""") }
            assertEquals(AiFailure.QUOTA, failure { fixture.generate() }.reason)
            assertTrue(fixture.client.isQuotaLimited(connection.key))
            assertFalse(fixture.client.isQuotaLimited("different-test-key"))
            assertEquals(AiFailure.QUOTA, failure { fixture.generate(connection.copy(revision = "new")) }.reason)
            assertEquals(AiFailure.QUOTA, failure { fixture.client.validate(connection.key) }.reason)
            assertEquals(listOf(hydrogen), fixture.models())
            now = 42_000L
            assertFalse(fixture.client.isQuotaLimited(connection.key))
            assertEquals(hydrogen, fixture.generate().model)
        }
    }

    @Test fun permissionErrorsDifferentiateProjectScopeFromModelScope() = runBlocking {
        val projectDenied = Fixture {
            Reply(403, """{"error":{"status":"PERMISSION_DENIED","message":"Gemini API has not been used in project"}}""")
        }
        val err = failure { projectDenied.generate() }
        assertEquals(AiFailure.MODEL, err.reason)
        assertEquals(AiErrorDetail.PERMISSION, err.detail)
        assertEquals(listOf(hydrogen), projectDenied.models())

        val modelDenied = Fixture(advertised = listOf(hydrogen, flash)) { model ->
            if (model == hydrogen) {
                Reply(403, """{"error":{"status":"PERMISSION_DENIED","message":"Permission denied for model $hydrogen"}}""")
            } else {
                answer("""{"value":"ok"}""")
            }
        }
        assertEquals(flash, modelDenied.generate().model)
        assertEquals(listOf(hydrogen, flash), modelDenied.models())
    }

    @Test fun overloadWithRetryAfterStopsTheChainAndNeverExposesSecrets() = runBlocking {
        val refused = listOf(
            AiFailure.KEY to Reply(400, """{"error":{"details":[{"reason":"API_KEY_INVALID"}],"message":"bad key ${connection.key}"}}"""),
            AiFailure.REGION to Reply(403, """{"error":{"message":"User location is not supported"}}"""),
            AiFailure.MODEL to Reply(400, """{"error":{"status":"INVALID_ARGUMENT"}}"""),
            AiFailure.NETWORK to Reply(503, retryAfter = "0"),
            AiFailure.RESPONSE to answer("""{"unrequested":"value"}"""),
            AiFailure.RESPONSE to answer("""{"value":"ok"}""", finish = "SAFETY")
        )
        for ((reason, reply) in refused) {
            val fixture = Fixture { reply }
            val err = failure { fixture.generate() }
            assertEquals(reason, err.reason)
            assertFalse(err.message.orEmpty().contains(connection.key))
            assertEquals(listOf(hydrogen), fixture.models())
        }
        val retry = Fixture({ 0L }) { Reply(503, retryAfter = "30") }
        repeat(2) { assertEquals(AiFailure.NETWORK, failure { retry.generate() }.reason) }
        assertEquals(listOf(hydrogen), retry.models())
    }

    @Test fun failingRemotePolicyAndTransientDiscoveryFailureBehaveSafelyByMode() = runBlocking {
        val failingPolicyTransport = OkHttpClient.Builder().retryOnConnectionFailure(false).addInterceptor { chain ->
            val req = chain.request()
            val reply = if (req.method == "GET") {
                Reply(200, JSONObject().put("models", JSONArray().put(modelEntry("gemini-5.0-flash", listOf("generateContent")))).toString())
            } else {
                answer("""{"value":"ok"}""", "gemini-5.0-flash-001")
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(reply.status).message("ok")
                .body(reply.body.toResponseBody("application/json".toMediaType())).build()
        }.build()

        // FREE_TIER_ONLY refuses unverified models when eligibility policy throws unexpectedly.
        val restrictedFailingPolicy = GeminiClient(
            transport = failingPolicyTransport,
            compatibilityPolicy = { throw IOException("GitHub unreachable") },
            selectionMode = GeminiModelSelectionMode.FREE_TIER_ONLY
        )
        val restrictedErr = failure {
            restrictedFailingPolicy.structured(connection, "Recommend", JSONObject(), schema, GeminiTask.RECOMMENDATION)
        }
        assertEquals(AiFailure.MODEL, restrictedErr.reason)
        assertEquals(AiErrorDetail.NO_ELIGIBLE_FREE_TIER_MODEL, restrictedErr.detail)

        // UNRESTRICTED still uses live-discovered compatible models when policy fails.
        val unrestrictedFailingPolicy = GeminiClient(
            transport = failingPolicyTransport,
            compatibilityPolicy = { throw IOException("GitHub unreachable") },
            selectionMode = GeminiModelSelectionMode.UNRESTRICTED
        )
        val result = unrestrictedFailingPolicy.structured(connection, "Recommend", JSONObject(), schema, GeminiTask.RECOMMENDATION)
        assertEquals("gemini-5.0-flash-001", result.model)

        // Stale discovery cache recovers verified free-tier models when models.list fails transiently.
        var now = 0L
        val discovery = GeminiModelDiscovery { now }
        discovery.models(com.example.connections.ConnectionStore.digest(connection.key)) {
            JSONObject().put("models", JSONArray().put(modelEntry(flash, listOf("generateContent"))))
        }
        now = 2 * 60 * 60_000L // expire cache TTL
        val staleClient = GeminiClient(
            transport = OkHttpClient.Builder().retryOnConnectionFailure(false).addInterceptor { chain ->
                val req = chain.request()
                val reply = if (req.method == "GET") Reply(500) else answer("""{"value":"stale-ok"}""", flash)
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(reply.status).message("ok")
                    .body(reply.body.toResponseBody("application/json".toMediaType())).build()
            }.build(),
            discovery = discovery,
            now = { now }
        )
        val staleResult = staleClient.structured(connection, "Recommend", JSONObject(), schema, GeminiTask.RECOMMENDATION)
        assertEquals(flash, staleResult.model)
    }

    @Test fun backgroundRequestsCannotStarveForegroundRequests() = runBlocking {
        val scheduler = GeminiRequestScheduler(maxConcurrent = 2, maxBackground = 1)
        val bg1Started = CompletableDeferred<Unit>()
        val releaseBg1 = CompletableDeferred<Unit>()
        val bg2Started = CompletableDeferred<Unit>()
        val fgStarted = CompletableDeferred<Unit>()

        val bg1 = launch {
            scheduler.withPermit(GeminiPriority.BACKGROUND) {
                bg1Started.complete(Unit)
                releaseBg1.await()
            }
        }
        bg1Started.await()

        // Second background request must wait because maxBackground = 1 reserves capacity for foreground.
        val bg2 = launch {
            scheduler.withPermit(GeminiPriority.BACKGROUND) {
                bg2Started.complete(Unit)
            }
        }
        assertFalse(bg2Started.isCompleted)

        // Foreground request acquires the reserved slot immediately while background is still running!
        val fg = async {
            scheduler.withPermit(GeminiPriority.FOREGROUND) {
                fgStarted.complete(Unit)
                "foreground-done"
            }
        }
        fgStarted.await()
        assertEquals("foreground-done", fg.await())
        assertFalse(bg2Started.isCompleted)

        // Once bg1 finishes, bg2 runs.
        releaseBg1.complete(Unit)
        bg1.join()
        bg2Started.await()
        bg2.join()
    }

    @Test fun queuedForegroundRequestsRunBeforeBackgroundAndCancellationReleasesPermits() = runBlocking {
        val scheduler = GeminiRequestScheduler(maxConcurrent = 1, maxBackground = 1)
        val holderStarted = CompletableDeferred<Unit>()
        val releaseHolder = CompletableDeferred<Unit>()
        val order = CopyOnWriteArrayList<String>()

        val holder = launch {
            scheduler.withPermit(GeminiPriority.BACKGROUND) {
                holderStarted.complete(Unit)
                releaseHolder.await()
            }
        }
        holderStarted.await()

        val bgWaiter = launch { scheduler.withPermit(GeminiPriority.BACKGROUND) { order.add("bg") } }
        val cancelledFg = launch { scheduler.withPermit(GeminiPriority.FOREGROUND) { order.add("cancelled-fg") } }
        val fgWaiter = launch { scheduler.withPermit(GeminiPriority.FOREGROUND) { order.add("fg") } }

        // Allow waiters to enqueue deterministically.
        kotlinx.coroutines.yield()
        cancelledFg.cancelAndJoin()
        releaseHolder.complete(Unit)
        holder.join()
        fgWaiter.join()
        bgWaiter.join()

        assertEquals(listOf("fg", "bg"), order)
    }

    @Test fun lyricsKeepIndexedRowsAndLanguageThroughTheRestClient() = runBlocking {
        val fixture = Fixture { answer("""{"lines":[{"index":1,"text":"ਤੂੰ ਕਿੱਥੇ ਹੈਂ"},{"index":0,"text":"ਮੇਰਾ ਦਿਲ"}]}""") }
        val lyrics = translateAiLyrics(listOf("My heart", "Where are you"), "pa", "en") { input, schema ->
            fixture.client.structured(connection, "Translate lyrics", input, schema, GeminiTask.LYRICS).output
        }
        assertEquals(listOf("ਮੇਰਾ ਦਿਲ", "ਤੂੰ ਕਿੱਥੇ ਹੈਂ"), lyrics)
        val request = fixture.requests.single().payload()
        val text = request.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
        val input = JSONObject(text)
        assertEquals("Guru", input.getString("target_script_code"))
        assertEquals("English", input.getString("source_language_hint"))
        val config = request.getJSONObject("generationConfig")
        val rows = config.getJSONObject("responseFormat").getJSONObject("text")
            .getJSONObject("schema").getJSONObject("properties").getJSONObject("lines")
        assertEquals(2, rows.getInt("minItems"))
        assertEquals(2, rows.getInt("maxItems"))
    }

    @Test fun retryInfoDatesAndDailyResetProvideConservativeExpiry() {
        val now = Instant.parse("2026-12-04T07:58:00Z")
        val modelRateError = JSONObject(quota("models/$hydrogen", retryDelay = "12.4s"))
        val modelRate = geminiHttpFailure(429, modelRateError, hydrogen, null, now)
        assertTrue(modelRate.modelScopedQuota)
        assertEquals(13L, modelRate.retryAfterSeconds)
        val date = geminiHttpFailure(429, modelRateError, hydrogen, "Fri, 04 Dec 2026 07:58:30 GMT", now)
        assertEquals(30L, date.retryAfterSeconds)
        val daily = JSONObject(quota(hydrogen, retryDelay = "7s", quotaId = "GenerateRequestsPerDayPerProjectPerModel-FreeTier"))
        assertEquals(120L, geminiHttpFailure(429, daily, hydrogen, "5", now).retryAfterSeconds)
    }

    @Test fun cancellationReleasesTheRequestWithoutStartingFallback() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        var attempts = 0
        val transport = OkHttpClient()
        val client = GeminiClient(Call.Factory { request ->
            attempts++
            object : Call by transport.newCall(request) {
                override fun enqueue(responseCallback: Callback) { started.complete(Unit) }
                override fun cancel() { cancelled.complete(Unit) }
            }
        })
        val job = launch { client.structured(connection, "Recommend", JSONObject(), schema, GeminiTask.RECOMMENDATION) }
        started.await()
        job.cancelAndJoin()
        assertTrue(cancelled.isCompleted)
        assertEquals(1, attempts)
    }

    @Test fun theOperationDeadlineCancelsSlowGeneration() = runTest {
        val transport = OkHttpClient()
        val attempts = mutableListOf<Call>()
        val client = GeminiClient(Call.Factory { request ->
            val call = transport.newCall(request).also { if (request.method == "POST") attempts.add(it) }
            object : Call by call {
                override fun enqueue(responseCallback: Callback) = Unit
            }
        })
        val result = failure { client.structured(connection, "Summarize", JSONObject(), schema, GeminiTask.PULSE) }
        assertEquals(AiFailure.NETWORK, result.reason)
        assertTrue(attempts.single().isCanceled())
    }

    @Test fun compatibilityPolicyRestrictsProfiledModelsWhileAllowingNewUnknownModels() = runBlocking<Unit> {
        val policy = GeminiCompatibilityPolicy.parse(JSONObject("""
            {"version":1,"models":[
                {"id":"gemini-profiled-flash","freeTierTextInputOutput":true,"structuredJson":true,
                 "tasks":["RECOMMENDATION"],"thinkingLevels":["LOW"]}
            ]}
        """.trimIndent()))
        assertEquals(listOf("gemini-profiled-flash"), policy.forTask(GeminiTask.RECOMMENDATION))
        assertTrue(policy.forTask(GeminiTask.PULSE).isEmpty())

        // Profiled model is blocked from PULSE, while a newly discovered unknown model is allowed.
        val fixture = Fixture(
            advertised = listOf("gemini-profiled-flash"),
            policy = policy
        ) { answer("""{"value":"ok"}""", "gemini-profiled-flash-001") }
        assertEquals("gemini-profiled-flash-001", fixture.generate().model)
        assertEquals(AiFailure.MODEL, failure {
            fixture.client.structured(connection, "Pulse", JSONObject(), schema, GeminiTask.PULSE)
        }.reason)

        assertThrows(IllegalArgumentException::class.java) {
            GeminiCompatibilityPolicy.parse(JSONObject("""
                {"version":1,"models":[{"id":"gemini-paid","freeTierTextInputOutput":false,"structuredJson":true,
                 "tasks":["RECOMMENDATION"],"thinkingLevels":["LOW"]}]}
            """.trimIndent()))
        }
    }

    private fun modelEntry(
        id: String,
        methods: List<String>,
        inputLimit: Int? = null,
        outputLimit: Int? = null
    ): JSONObject = JSONObject()
        .put("name", "models/$id")
        .put("supportedGenerationMethods", JSONArray(methods))
        .apply {
            inputLimit?.let { put("inputTokenLimit", it) }
            outputLimit?.let { put("outputTokenLimit", it) }
        }

    private inner class Fixture(
        now: () -> Long = { 0L },
        advertised: List<String> = GEMINI_MODELS,
        policy: GeminiCompatibilityPolicy = GeminiCompatibilityPolicy.safeDefaults,
        selectionMode: GeminiModelSelectionMode = GeminiModelSelectionMode.FREE_TIER_ONLY,
        sleep: suspend (Long) -> Unit = {},
        reply: (String) -> Reply
    ) {
        val requests = CopyOnWriteArrayList<Request>()
        val listRequests = CopyOnWriteArrayList<Request>()
        val client = GeminiClient(
            transport = OkHttpClient.Builder().retryOnConnectionFailure(false).addInterceptor { chain ->
                val request = chain.request()
                val result = if (request.method == "GET") {
                    listRequests.add(request)
                    Reply(200, JSONObject().put("models", JSONArray(advertised.map {
                        modelEntry(it, listOf("generateContent"))
                    })).toString())
                } else {
                    requests.add(request)
                    reply(request.model())
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(result.status).message("fixture")
                    .body(result.body.toResponseBody("application/json".toMediaType()))
                    .apply { result.retryAfter?.let { header("Retry-After", it) } }.build()
            }.build(),
            cooldowns = GeminiCooldowns(now),
            compatibilityPolicy = { policy },
            selectionMode = selectionMode,
            now = now,
            sleep = sleep,
            randomUnit = { 0.5 }
        )

        fun models() = requests.map { it.model() }

        suspend fun generate(account: AssistantConnection = connection) =
            client.structured(account, "Recommend", JSONObject(), schema, GeminiTask.RECOMMENDATION)
    }

    private data class Reply(val status: Int, val body: String = "{}", val retryAfter: String? = null)

    private fun answer(text: String, version: String? = null, finish: String = "STOP") =
        Reply(200, envelope(JSONArray().put(JSONObject().put("text", text)), finish)
            .putOpt("modelVersion", version).toString())

    private fun envelope(parts: JSONArray, finish: String) = JSONObject().put("candidates", JSONArray().put(
        JSONObject().put("finishReason", finish).put("content", JSONObject().put("parts", parts))))

    private fun quota(vararg models: String?, retryDelay: String? = null, quotaId: String = "GenerateRequestsPerMinute") =
        JSONObject().put("error", JSONObject().put("status", "RESOURCE_EXHAUSTED").put("details", JSONArray()
            .put(JSONObject().put("@type", "type.googleapis.com/google.rpc.QuotaFailure")
                .put("violations", JSONArray(models.map { model ->
                    JSONObject().put("quotaId", quotaId).put("quotaDimensions", JSONObject().putOpt("model", model))
                })))
            .apply {
                retryDelay?.let { put(JSONObject().put("@type", "type.googleapis.com/google.rpc.RetryInfo").put("retryDelay", it)) }
            })).toString()

    private suspend fun failure(block: suspend () -> Any): AssistantApiException =
        runCatching { block() }.exceptionOrNull() as? AssistantApiException ?: error("Expected an API failure")

    private fun Request.model() = url.pathSegments.last().substringBefore(':')
    private fun Request.payload() = JSONObject(Buffer().apply { body!!.writeTo(this) }.readUtf8())
}
