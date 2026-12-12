package com.example.assistant

import android.app.Application
import com.example.connections.AssistantConnection
import kotlinx.coroutines.CompletableDeferred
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
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GeminiClientTest {
    private val connection = AssistantConnection("example-test-key", "test-revision", enabled = true, verified = true)
    private val schema = jsonObject("value" to jsonString())
    private val primary = "gemini-4-hydrogen"
    private val secondary = "gemini-3.8-flash"
    private val finalModel = "gemini-3.5-flash-lite"

    @Test fun generateContentUsesTaskThinkingAndStructuredOutputForEveryModel() = runBlocking {
        assertEquals(listOf(primary, secondary, finalModel), GEMINI_MODELS)
        for (task in listOf(GeminiTask.RECOMMENDATION, GeminiTask.QUICK_RECOMMENDATION, GeminiTask.ADAPTIVE_SOUND,
            GeminiTask.LYRICS, GeminiTask.PULSE)) {
            val fixture = Fixture { model ->
                if (model == finalModel) answer("""{"value":"verified"}""", "gemini-3.5-flash-lite-001")
                else Reply(404)
            }
            val result = fixture.client.structured(connection, "Task", JSONObject().put("title", "Example"), schema, task)
            assertEquals("verified", result.output.getString("value"))
            assertEquals("gemini-3.5-flash-lite-001", result.model)
            assertEquals(GEMINI_MODELS, fixture.models())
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
        val valid = Fixture { answer("""{"ok":true}""", "models/gemini-4-hydrogen-001") }
        assertEquals("gemini-4-hydrogen-001", valid.client.validate(connection.key))
        val config = valid.requests.single().payload().getJSONObject("generationConfig")
        assertEquals("LOW", config.getJSONObject("thinkingConfig").getString("thinkingLevel"))
        val keySchema = config.getJSONObject("responseFormat").getJSONObject("text").getJSONObject("schema")
        assertEquals("boolean", keySchema.getJSONObject("properties").getJSONObject("ok").getString("type"))
        val fallback = Fixture { if (it == primary) Reply(404) else answer("""{"ok":true}""") }
        assertEquals(secondary, fallback.client.validate(connection.key))
        assertEquals(listOf(primary, secondary), fallback.models())
        for (reply in listOf(Reply(200), answer(""), answer("""{"ok":"true"}"""), answer("""{"ok":false}"""),
            answer("""{"ok":true}""", finish = "MAX_TOKENS"),
            Reply(200, """{"promptFeedback":{"blockReason":"SAFETY"}}"""))) {
            val fixture = Fixture { reply }
            assertEquals(AiFailure.RESPONSE, failure { fixture.client.validate(connection.key) }.reason)
            assertEquals(listOf(primary), fixture.models())
        }
        val neverCalled = Fixture { error("Malformed keys must be rejected before HTTP") }
        assertEquals(AiFailure.KEY, failure { neverCalled.client.validate("a key with a space") }.reason)
        assertTrue(neverCalled.requests.isEmpty())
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

    @Test fun transientServerFailuresAndMissingModelsAdvanceOnceAndExpireIndependently() = runBlocking {
        var now = 0L
        val fixture = Fixture({ now }) { model ->
            when {
                model == primary && now < 15_000L -> Reply(502)
                model == secondary -> Reply(404)
                else -> answer("""{"value":"ok"}""")
            }
        }
        assertEquals(finalModel, fixture.generate().model)
        assertEquals(GEMINI_MODELS, fixture.models())
        assertEquals(finalModel, fixture.generate().model)
        assertEquals(GEMINI_MODELS + finalModel, fixture.models())
        now = 15_000L
        assertEquals(primary, fixture.generate().model)
    }

    @Test fun modelQuotaSkipsOnlyTheNamedModelAndHonorsLongRetryDelays() = runBlocking {
        var now = 0L
        val fixture = Fixture({ now }) { model ->
            if (model == primary && now < 900_000L) Reply(429, quota(model, retryDelay = "60.9s"), "900")
            else answer("""{"value":"ok"}""")
        }
        assertEquals(secondary, fixture.generate().model)
        now = 899_999L
        assertFalse(fixture.client.isQuotaLimited(connection.key))
        assertEquals(secondary, fixture.generate(connection.copy(revision = "another-revision")).model)
        assertEquals(listOf(primary, secondary, secondary), fixture.models())
        now++
        assertEquals(primary, fixture.generate().model)
    }

    @Test fun unknownSharedOrMixedQuotaStopsTheWholeChain() = runBlocking {
        val replies = listOf(Reply(429, """{"error":{"message":"quota exceeded for gemini-4-hydrogen"}}""", "42"),
            Reply(429, quota(null), "42"), Reply(429, quota(primary, null), "42"),
            Reply(429, quota(secondary), "42"))
        for (reply in replies) {
            var now = 0L
            val fixture = Fixture({ now }) { if (now < 42_000L) reply else answer("""{"value":"ok"}""") }
            assertEquals(AiFailure.QUOTA, failure { fixture.generate() }.reason)
            assertTrue(fixture.client.isQuotaLimited(connection.key))
            assertFalse(fixture.client.isQuotaLimited("different-test-key"))
            assertEquals(AiFailure.QUOTA, failure { fixture.generate(connection.copy(revision = "new")) }.reason)
            assertEquals(AiFailure.QUOTA, failure { fixture.client.validate(connection.key) }.reason)
            assertEquals(listOf(primary), fixture.models())
            now = 42_000L
            assertFalse(fixture.client.isQuotaLimited(connection.key))
            assertEquals(primary, fixture.generate().model)
        }
    }

    @Test fun overloadWithRetryAfterStopsTheChainAndPlainBadRequestsNeverFallThrough() = runBlocking {
        val refused = listOf(
            AiFailure.KEY to Reply(400, """{"error":{"details":[{"reason":"API_KEY_INVALID"}]}}"""),
            AiFailure.REGION to Reply(403, """{"error":{"message":"User location is not supported"}}"""),
            AiFailure.MODEL to Reply(400, """{"error":{"status":"INVALID_ARGUMENT"}}"""),
            AiFailure.NETWORK to Reply(503, retryAfter = "0"),
            AiFailure.RESPONSE to answer("""{"unrequested":"value"}"""),
            AiFailure.RESPONSE to answer("""{"value":"ok"}""", finish = "SAFETY")
        )
        for ((reason, reply) in refused) {
            val fixture = Fixture { reply }
            assertEquals(reason, failure { fixture.generate() }.reason)
            assertEquals(listOf(primary), fixture.models())
        }
        val retry = Fixture({ 0L }) { Reply(503, retryAfter = "30") }
        repeat(2) { assertEquals(AiFailure.NETWORK, failure { retry.generate() }.reason) }
        assertEquals(listOf(primary), retry.models())
        val disconnected = Fixture { throw IOException() }
        assertEquals(AiFailure.NETWORK, failure { disconnected.generate() }.reason)
        assertEquals(listOf(primary), disconnected.models())
    }

    @Test fun retryInfoDatesAndDailyResetProvideConservativeExpiry() {
        val now = Instant.parse("2026-12-04T07:58:00Z")
        val modelRateError = JSONObject(quota("models/$primary", retryDelay = "12.4s"))
        val modelRate = geminiHttpFailure(429, modelRateError, primary, null, now)
        assertTrue(modelRate.modelScopedQuota)
        assertEquals(13L, modelRate.retryAfterSeconds)
        val date = geminiHttpFailure(429, modelRateError, primary, "Fri, 04 Dec 2026 07:58:30 GMT", now)
        assertEquals(30L, date.retryAfterSeconds)
        val daily = JSONObject(quota(primary, retryDelay = "7s", quotaId = "GenerateRequestsPerDayPerProjectPerModel-FreeTier"))
        assertEquals(120L, geminiHttpFailure(429, daily, primary, "5", now).retryAfterSeconds)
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

    @Test fun discoveryUsesOnlyCompatibleFreeTierModelsAndIsCachedPerCredential() = runBlocking {
        val fixture = Fixture(advertised = listOf("gemini-4-carbon", "gemini-3.6-flash")) { answer("""{"value":"ok"}""") }
        assertEquals("gemini-3.6-flash", fixture.generate().model)
        fixture.generate()
        assertEquals(1, fixture.listRequests.size)
        assertEquals(listOf("gemini-3.6-flash", "gemini-3.6-flash"), fixture.models())
        fixture.generate(connection.copy(key = "different-test-key"))
        assertEquals(2, fixture.listRequests.size)
    }

    @Test fun compatibilityPolicyAdmitsNewFreeModelsOnlyForTheirVerifiedCapabilities() = runBlocking<Unit> {
        val policy = GeminiCompatibilityPolicy.parse(JSONObject("""
            {"version":1,"models":[
                {"id":"gemini-future-flash","freeTierTextInputOutput":true,"structuredJson":true,
                 "tasks":["RECOMMENDATION"],"thinkingLevels":["LOW"]}
            ]}
        """.trimIndent()))
        assertEquals(listOf("gemini-future-flash"), policy.forTask(GeminiTask.RECOMMENDATION))
        assertTrue(policy.forTask(GeminiTask.PULSE).isEmpty())
        val fixture = Fixture(advertised = listOf("gemini-future-flash", "gemini-paid"), policy = policy) {
            answer("""{"value":"ok"}""", "gemini-future-flash-001")
        }
        assertEquals("gemini-future-flash-001", fixture.generate().model)
        assertEquals(listOf("gemini-future-flash"), fixture.models())
        assertEquals(AiFailure.MODEL, failure {
            fixture.client.structured(connection, "Pulse", JSONObject(), schema, GeminiTask.PULSE)
        }.reason)
        assertEquals(listOf("gemini-future-flash"), fixture.models())
        assertThrows(IllegalArgumentException::class.java) {
            GeminiCompatibilityPolicy.parse(JSONObject("""
                {"version":1,"models":[{"id":"gemini-paid","freeTierTextInputOutput":false,"structuredJson":true,
                 "tasks":["RECOMMENDATION"],"thinkingLevels":["LOW"]}]}
            """.trimIndent()))
        }
    }

    private inner class Fixture(now: () -> Long = { 0L }, advertised: List<String> = GEMINI_MODELS,
        policy: GeminiCompatibilityPolicy = GeminiCompatibilityPolicy.safeDefaults, reply: (String) -> Reply) {
        val requests = CopyOnWriteArrayList<Request>()
        val listRequests = CopyOnWriteArrayList<Request>()
        val client = GeminiClient(OkHttpClient.Builder().retryOnConnectionFailure(false).addInterceptor { chain ->
            val request = chain.request()
            val result = if (request.method == "GET") {
                listRequests.add(request)
                Reply(200, JSONObject().put("models", JSONArray(advertised.map {
                    JSONObject().put("name", "models/$it")
                        .put("supportedGenerationMethods", JSONArray(listOf("generateContent")))
                })).toString())
            } else {
                requests.add(request)
                reply(request.model())
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(result.status).message("fixture")
                .body(result.body.toResponseBody("application/json".toMediaType()))
                .apply { result.retryAfter?.let { header("Retry-After", it) } }.build()
        }.build(), GeminiCooldowns(now), compatibilityPolicy = { policy })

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
