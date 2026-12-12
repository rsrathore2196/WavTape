package com.example.assistant

import android.app.Application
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
}
