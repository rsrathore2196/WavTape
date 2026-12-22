package com.example.assistant

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GeminiPolicyFileTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun entry(revision: Int, name: String, now: Long) = CachedGeminiPolicy("""
      {"version":1,"revision":$revision,"models":[{"id":"$name","freeTierTextInputOutput":true,
       "structuredJson":true,"tasks":["RECOMMENDATION"],"thinkingLevels":["LOW"]}]}
    """.trimIndent(), now)

    @Test fun policySurvivesProcessStorageAndDetectsCorruptionAndStaleness() {
        val path = File(temporary.newFolder(), "policy.json")
        val now = 1_000_000L
        val expected = entry(9, "gemini-approved-flash", now)
        GeminiPolicyFile(path).write(expected)
        val recovered = requireNotNull(GeminiPolicyFile(path).read())
        assertEquals(expected, recovered)
        assertTrue(recovered.fresh(now + 86_400_000L))
        assertFalse(recovered.fresh(now + 8 * 86_400_000L))
        assertFalse(recovered.fresh(now - 1))
        path.writeText(path.readText().replace("approved-flash", "unapproved-flash"))
        assertNull(GeminiPolicyFile(path).read())
    }

    @Test fun revisionsCannotRollBackOrSilentlyChangeAuthorization() {
        val previous = entry(3, "gemini-approved-flash", 1_000)
        assertFalse(acceptGeminiPolicyUpdate(previous, entry(2, "gemini-approved-flash", 2_000)))
        assertFalse(acceptGeminiPolicyUpdate(previous, entry(3, "gemini-other-flash", 2_000)))
        assertTrue(acceptGeminiPolicyUpdate(previous, entry(4, "gemini-other-flash", 2_000)))
    }

    @Test fun staleOrMissingRemotePolicyNeverDisablesLiveDiscovery() {
        assertFalse(resolveActivePolicy(null, 1_000L).advisory)
        assertTrue(resolveActivePolicy(null, 1_000L).allows("gemini-brand-new-flash", GeminiTask.RECOMMENDATION))

        val saved = CachedGeminiPolicy("""
            {"version":1,"revision":5,
             "models":[{"id":"gemini-profiled-flash","freeTierTextInputOutput":true,
               "structuredJson":true,"tasks":["RECOMMENDATION"],"thinkingLevels":["LOW"]}],
             "retiredModels":["gemini-old-retired"]}
        """.trimIndent(), 1_000L)

        val fresh = resolveActivePolicy(saved, 2_000L)
        assertFalse(fresh.advisory)
        assertTrue(fresh.allows("gemini-profiled-flash", GeminiTask.RECOMMENDATION))
        assertFalse(fresh.allows("gemini-profiled-flash", GeminiTask.PULSE))
        assertFalse(fresh.allows("gemini-old-retired", GeminiTask.RECOMMENDATION))
        assertTrue(fresh.allows("gemini-future-unknown", GeminiTask.PULSE))

        val stale = resolveActivePolicy(saved, 1_000L + 10 * 24 * 60 * 60_000L)
        assertTrue(stale.advisory)
        assertTrue(stale.allows("gemini-profiled-flash", GeminiTask.RECOMMENDATION))
        assertFalse(stale.allows("gemini-old-retired", GeminiTask.RECOMMENDATION))
        assertTrue(stale.allows("gemini-future-unknown", GeminiTask.RECOMMENDATION))
    }

    @Test fun parseSupportsOptionalRetiredModelsAndRejectsInvalidIds() {
        val policy = GeminiCompatibilityPolicy.parse(JSONObject("""
            {"version":1,"models":[{"id":"gemini-2.5-flash","freeTierTextInputOutput":true,
              "structuredJson":true,"tasks":["RECOMMENDATION"],"thinkingLevels":["LOW"]}],
             "retiredModels":["gemini-1.0-pro"]}
        """.trimIndent()))
        assertTrue(policy.isRetired("gemini-1.0-pro"))
        assertFalse(policy.isRetired("gemini-2.5-flash"))
        assertThrows(IllegalArgumentException::class.java) {
            GeminiCompatibilityPolicy.parse(JSONObject("""
                {"version":1,"models":[{"id":"gemini-2.5-flash","freeTierTextInputOutput":true,
                  "structuredJson":true,"tasks":["RECOMMENDATION"],"thinkingLevels":["LOW"]}],
                 "retiredModels":["bad id with spaces"]}
            """.trimIndent()))
        }
    }
}
