package com.example.assistant

import com.example.data.cache.HomeCacheIdentity
import com.example.data.local.UserProfile
import com.example.data.model.LanguageData
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal enum class AssistantProfileField { NAME, REGION, MUSIC_LANGUAGES }

/** Only these music preferences are passed to the recommendation and mood requests. */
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

internal class AssistantProfile(profile: UserProfile, catalogueLanguage: String) {
    private val name = profile.name.replace(Regex("[\\p{Z}\\s]+"), " ").filterNot(Char::isISOControl).trim().take(120)
    val firstName: String = name.substringBefore(' ').take(32)
    val music = AssistantMusicPreferences.from(profile, catalogueLanguage)

    fun answer(field: AssistantProfileField, locale: Locale): SpokenAssistantReply {
        val text = when (field) {
            AssistantProfileField.NAME -> if (name.isBlank()) "You haven't set a display name yet."
                else "Your display name is $name."
            AssistantProfileField.REGION -> {
                val region = Locale.Builder().setRegion(music.region).build().getDisplayCountry(locale)
                "Your music region is $region."
            }
            AssistantProfileField.MUSIC_LANGUAGES -> if (music.musicLanguages.isEmpty())
                "You haven't selected any recommendation languages yet."
                else "Your preferred music languages are ${music.musicLanguages.joinToString(", ")}."
        }
        return SpokenAssistantReply(text)
    }
}
