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

    @Test fun eligibilityStatesDistinguishVerifiedIneligibleAndUnknownConservatively() {
        val defaultPolicy = resolveActivePolicy(null, 1_000L)
        assertEquals(GeminiFreeTierEligibility.VERIFIED_ELIGIBLE, defaultPolicy.freeTierEligibility("gemini-4-hydrogen"))
        assertEquals(GeminiFreeTierEligibility.INELIGIBLE, defaultPolicy.freeTierEligibility("gemini-4-carbon"))
        assertEquals(GeminiFreeTierEligibility.INELIGIBLE, defaultPolicy.freeTierEligibility("gemini-4-neon"))
        assertEquals(GeminiFreeTierEligibility.INELIGIBLE, defaultPolicy.freeTierEligibility("gemini-omni-flash"))
        assertEquals(GeminiFreeTierEligibility.INELIGIBLE, defaultPolicy.freeTierEligibility("gemini-4-argon"))
        assertEquals(GeminiFreeTierEligibility.UNKNOWN, defaultPolicy.freeTierEligibility("gemini-brand-new-flash"))

        // FREE_TIER_ONLY never treats UNKNOWN or INELIGIBLE models as eligible.
        assertTrue(defaultPolicy.allows("gemini-4-hydrogen", GeminiTask.RECOMMENDATION, GeminiModelSelectionMode.FREE_TIER_ONLY))
        assertFalse(defaultPolicy.allows("gemini-4-carbon", GeminiTask.RECOMMENDATION, GeminiModelSelectionMode.FREE_TIER_ONLY))
        assertFalse(defaultPolicy.allows("gemini-brand-new-flash", GeminiTask.RECOMMENDATION, GeminiModelSelectionMode.FREE_TIER_ONLY))

        // UNRESTRICTED allows unlisted live-discovered models while still excluding retired models.
        assertTrue(defaultPolicy.allows("gemini-brand-new-flash", GeminiTask.RECOMMENDATION, GeminiModelSelectionMode.UNRESTRICTED))
        assertFalse(defaultPolicy.allows("gemini-4-argon", GeminiTask.RECOMMENDATION, GeminiModelSelectionMode.UNRESTRICTED))

        // Unavailable/empty eligibility metadata treats everything as UNKNOWN (never free).
        assertEquals(GeminiFreeTierEligibility.UNKNOWN, GeminiCompatibilityPolicy.empty.freeTierEligibility("gemini-4-hydrogen"))
        assertFalse(
            GeminiCompatibilityPolicy.empty.allows("gemini-4-hydrogen", GeminiTask.RECOMMENDATION, GeminiModelSelectionMode.FREE_TIER_ONLY)
        )
    }

    @Test fun staleCachedPolicyRetainsVerifiedEntriesAndExclusionsWithoutAllowingUnknownModels() {
        val saved = CachedGeminiPolicy("""
            {"version":1,"revision":5,
             "models":[{"id":"gemini-profiled-flash","freeTierTextInputOutput":true,
               "structuredJson":true,"tasks":["RECOMMENDATION"],"thinkingLevels":["LOW"]}],
             "paidOnlyModels":["gemini-paid-model"],
             "retiredModels":["gemini-old-retired"]}
        """.trimIndent(), 1_000L)

        val fresh = resolveActivePolicy(saved, 2_000L)
        assertFalse(fresh.advisory)
        assertTrue(fresh.allows("gemini-profiled-flash", GeminiTask.RECOMMENDATION, GeminiModelSelectionMode.FREE_TIER_ONLY))
        assertFalse(fresh.allows("gemini-profiled-flash", GeminiTask.PULSE, GeminiModelSelectionMode.FREE_TIER_ONLY))
        assertFalse(fresh.allows("gemini-paid-model", GeminiTask.RECOMMENDATION, GeminiModelSelectionMode.FREE_TIER_ONLY))
        assertFalse(fresh.allows("gemini-old-retired", GeminiTask.RECOMMENDATION, GeminiModelSelectionMode.FREE_TIER_ONLY))
        assertFalse(fresh.allows("gemini-future-unknown", GeminiTask.RECOMMENDATION, GeminiModelSelectionMode.FREE_TIER_ONLY))
        assertTrue(fresh.allows("gemini-future-unknown", GeminiTask.PULSE, GeminiModelSelectionMode.UNRESTRICTED))

        val stale = resolveActivePolicy(saved, 1_000L + 10 * 24 * 60 * 60_000L)
        assertTrue(stale.advisory)
        assertTrue(stale.allows("gemini-profiled-flash", GeminiTask.RECOMMENDATION, GeminiModelSelectionMode.FREE_TIER_ONLY))
        assertFalse(stale.allows("gemini-paid-model", GeminiTask.RECOMMENDATION, GeminiModelSelectionMode.FREE_TIER_ONLY))
        assertFalse(stale.allows("gemini-old-retired", GeminiTask.RECOMMENDATION, GeminiModelSelectionMode.FREE_TIER_ONLY))
        assertFalse(stale.allows("gemini-future-unknown", GeminiTask.RECOMMENDATION, GeminiModelSelectionMode.FREE_TIER_ONLY))
    }

    @Test fun parseSupportsOptionalRetiredAndPaidOnlyListsAndRejectsContradictions() {
        val policy = GeminiCompatibilityPolicy.parse(JSONObject("""
            {"version":1,"models":[{"id":"gemini-2.5-flash","freeTierTextInputOutput":true,
              "structuredJson":true,"tasks":["RECOMMENDATION"],"thinkingLevels":["LOW"]}],
             "paidOnlyModels":["gemini-4-carbon"],
             "retiredModels":["gemini-1.0-pro"]}
        """.trimIndent()))
        assertTrue(policy.isRetired("gemini-1.0-pro"))
        assertEquals(GeminiFreeTierEligibility.INELIGIBLE, policy.freeTierEligibility("gemini-4-carbon"))
        assertFalse(policy.isRetired("gemini-2.5-flash"))

        assertThrows(IllegalArgumentException::class.java) {
            GeminiCompatibilityPolicy.parse(JSONObject("""
                {"version":1,"models":[{"id":"gemini-2.5-flash","freeTierTextInputOutput":true,
                  "structuredJson":true,"tasks":["RECOMMENDATION"],"thinkingLevels":["LOW"]}],
                 "paidOnlyModels":["gemini-2.5-flash"]}
            """.trimIndent()))
        }

        assertThrows(IllegalArgumentException::class.java) {
            GeminiCompatibilityPolicy.parse(JSONObject("""
                {"version":1,"models":[{"id":"gemini-2.5-flash","freeTierTextInputOutput":true,
                  "structuredJson":true,"tasks":["RECOMMENDATION"],"thinkingLevels":["LOW"]}],
                 "retiredModels":["bad id with spaces"]}
            """.trimIndent()))
        }
    }
}
