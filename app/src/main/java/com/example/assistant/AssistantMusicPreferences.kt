package com.example.assistant

import com.example.data.cache.HomeCacheIdentity
import com.example.data.local.UserProfile
import com.example.data.model.LanguageData
import org.json.JSONArray
import org.json.JSONObject

/** Only these music preferences are passed to recommendation requests. */
@ConsistentCopyVisibility
internal data class AssistantMusicPreferences private constructor(
    val region: String,
    val catalogueLanguage: String,
    val musicLanguages: List<String>
) {
    val cacheKey: String get() = "$region|$catalogueLanguage|${musicLanguages.joinToString(",")}"

    fun putHints(input: JSONObject) {
        input.put("region", region)
        input.put("language", catalogueLanguage)
        input.put("preferred_music_languages", JSONArray(musicLanguages))
    }

    companion object {
        fun from(profile: UserProfile, catalogueLanguage: String): AssistantMusicPreferences {
            val languages = profile.languages.mapNotNull { saved ->
                val value = saved.trim()
                LanguageData.allLanguages.firstOrNull {
                    it.name.equals(value, true) || it.id.equals(value, true) || it.nativeScript == value
                }?.name
            }.distinct()
            return AssistantMusicPreferences(HomeCacheIdentity.region(profile), catalogueLanguage, languages)
        }
    }
}
