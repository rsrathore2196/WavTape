package com.example

import android.app.Application
import com.example.data.local.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartPlaylistRulesTest {
    private fun track(id: String, artist: String, likes: Boolean, plays: Long, downloaded: Boolean = false) =
        SmartCandidate(TrackEntity(id, id, artist, "Album", 120_000, "", "", isLiked = likes,
            lastPlayedAt = 1000, addedAt = 3000), plays, downloaded, false)

    @Test fun conditionsRoundTripAndLimitUsesStableOrdering() {
        val rules = SmartRules(listOf(SmartCondition(SmartField.ARTIST, SmartOperator.CONTAINS, "Aria"),
            SmartCondition(SmartField.LIKED, SmartOperator.IS, "true")), sort = SmartSort.MOST_PLAYED, limit = 2)
        val decoded = requireNotNull(SmartRules.decode(rules.encode()))
        assertEquals(rules, decoded)
        val matcher = SmartRuleMatcher(decoded, 4_000L)
        listOf(track("low", "Aria", true, 2), track("b", "Aria", true, 4), track("a", "Aria", true, 4),
            track("other", "Another", true, 99), track("unliked", "Aria", false, 99)).forEach(matcher::consider)
        assertEquals(listOf("a", "b"), matcher.tracks().map { it.id })
    }

    @Test fun anyRuleMatchesDownloadOrLikedAndInvalidRulesAreRejected() {
        val rules = SmartRules(listOf(SmartCondition(SmartField.DOWNLOADED, SmartOperator.IS, "true"),
            SmartCondition(SmartField.LIKED, SmartOperator.IS, "true")), any = true)
        val matcher = SmartRuleMatcher(rules, 8_000)
        listOf(track("downloaded", "A", false, 0, true), track("liked", "B", true, 0), track("unmatched", "A", false, 0))
            .forEach(matcher::consider)
        assertEquals(listOf("downloaded", "liked"), matcher.tracks().map { it.id })
        assertNull(SmartRules.decode(rules.copy(limit = 0).encode()))
    }

    @Test fun deduplicatesVerifiedSameRecordingsWithoutFoldingLiveOrRemasteredVersions() {
        val rules = SmartRules(listOf(SmartCondition(SmartField.LIKED, SmartOperator.IS, "true")), limit = 4)
        val matcher = SmartRuleMatcher(rules, 10_000L)
        fun catalog(id: String, title: String, album: String) =
            SmartCandidate(TrackEntity(id, title, "Aria", album, 175_000, "", "", isLiked = true,
                isrc = "USABC2300042"), 0, false, false)
        matcher.consider(catalog("yt_b", "Night Sky", "Stars"))
        matcher.consider(catalog("online_a", "Night Sky", "Stars"))
        matcher.consider(catalog("yt_remaster", "Night Sky", "Stars (2024 Remaster)"))
        matcher.consider(catalog("yt_live", "Night Sky (Live)", "Stars"))
        assertEquals(setOf("online_a", "yt_remaster", "yt_live"), matcher.tracks().map { it.id }.toSet())
    }

    @Test fun onlyExtractedAudioPropertiesCanQualifyAsHiRes() {
        assertEquals(SmartAudioEvidence.None, SmartAudioEvidence.observed("audio/mp4a-latm", 192_000, 32))
        assertEquals(SmartAudioEvidence(false, false), SmartAudioEvidence.observed("FLAC", 192_000, 24))
        assertEquals(SmartAudioEvidence(true, false), SmartAudioEvidence.observed("audio/flac", 96_000, 0))
        assertEquals(SmartAudioEvidence(true, true), SmartAudioEvidence.observed("audio/flac", 96_000, 24))
    }
    @get:org.junit.Rule val temporary = org.junit.rules.TemporaryFolder()

    @Test fun persistentEvidenceRequiresTheSameRepresentationAndExpires() {
        val directory = temporary.newFolder()
        var now = 1_000_000L
        val facts = VerifiedSmartFormat("audio/flac", 96_000, 24, now)
        SmartEvidenceCache(directory) { now }.put("track:representation-v1", facts)
        val restored = SmartEvidenceCache(directory) { now }
        assertEquals(SmartAudioEvidence(true, true), restored.get("track:representation-v1"))
        assertNull(restored.get("track:representation-v2"))
        now += 7 * 86_400_000L
        assertNull(restored.get("track:representation-v1"))
    }
}
