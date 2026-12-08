package com.example.data.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.tts.AndroidSystemTtsProvider
import com.example.domain.model.SrtExportMode
import com.example.domain.model.TranslationApiEngine
import com.example.domain.model.TranslationMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.vietDubDataStore: DataStore<Preferences> by preferencesDataStore(name = "vietdub_settings")

data class UserSettings(
    val sourceLang: String = "auto",
    val targetLang: String = "vi",
    val selectedVoiceId: String = AndroidSystemTtsProvider.DEFAULT_ANDROID_VOICE_ID,
    val defaultExportMode: SrtExportMode = SrtExportMode.VIETNAMESE_ONLY,
    val preferYoutubeDlForYouTube: Boolean = false,
    val translationMode: TranslationMode = TranslationMode.MULTI_API_FAST,
    val enabledTranslationEngines: Set<String> = TranslationApiEngine.defaultEnabledIds,
    val useDictionaryBeforeApi: Boolean = true,
    val customLibreTranslateUrl: String = "",
)

class SettingsRepository(private val appContext: Context) {

    private object Keys {
        val SOURCE_LANG = stringPreferencesKey("source_lang")
        val TARGET_LANG = stringPreferencesKey("target_lang")
        val SELECTED_VOICE_ID = stringPreferencesKey("selected_voice_id")
        val DEFAULT_EXPORT_MODE = stringPreferencesKey("default_export_mode")
        val PREFER_YTDLP_FOR_YOUTUBE = booleanPreferencesKey("prefer_ytdlp_for_youtube")
        val TRANSLATION_MODE = stringPreferencesKey("translation_mode")
        val ENABLED_TRANSLATION_ENGINES = stringSetPreferencesKey("enabled_translation_engines")
        val USE_DICTIONARY_BEFORE_API = booleanPreferencesKey("use_dictionary_before_api")
        val CUSTOM_LIBRE_TRANSLATE_URL = stringPreferencesKey("custom_libre_translate_url")
    }

    val settingsFlow: Flow<UserSettings> = appContext.vietDubDataStore.data.map { prefs ->
        val exportModeName = prefs[Keys.DEFAULT_EXPORT_MODE]
        val exportMode = runCatching {
            if (exportModeName != null) SrtExportMode.valueOf(exportModeName) else SrtExportMode.VIETNAMESE_ONLY
        }.getOrDefault(SrtExportMode.VIETNAMESE_ONLY)

        val translationModeName = prefs[Keys.TRANSLATION_MODE]
        val translationMode = runCatching {
            if (translationModeName != null) TranslationMode.valueOf(translationModeName) else TranslationMode.MULTI_API_FAST
        }.getOrDefault(TranslationMode.MULTI_API_FAST)

        val savedEngines = prefs[Keys.ENABLED_TRANSLATION_ENGINES]
            ?.takeIf { it.isNotEmpty() }
            ?: TranslationApiEngine.defaultEnabledIds

        UserSettings(
            sourceLang = prefs[Keys.SOURCE_LANG] ?: "auto",
            targetLang = prefs[Keys.TARGET_LANG] ?: "vi",
            selectedVoiceId = prefs[Keys.SELECTED_VOICE_ID] ?: AndroidSystemTtsProvider.DEFAULT_ANDROID_VOICE_ID,
            defaultExportMode = exportMode,
            preferYoutubeDlForYouTube = prefs[Keys.PREFER_YTDLP_FOR_YOUTUBE] ?: false,
            translationMode = translationMode,
            enabledTranslationEngines = savedEngines,
            useDictionaryBeforeApi = prefs[Keys.USE_DICTIONARY_BEFORE_API] ?: true,
            customLibreTranslateUrl = prefs[Keys.CUSTOM_LIBRE_TRANSLATE_URL] ?: "",
        )
    }

    suspend fun setSourceLang(lang: String) {
        appContext.vietDubDataStore.edit { it[Keys.SOURCE_LANG] = lang }
    }

    suspend fun setTargetLang(lang: String) {
        appContext.vietDubDataStore.edit { it[Keys.TARGET_LANG] = lang }
    }

    suspend fun setSelectedVoiceId(voiceId: String) {
        appContext.vietDubDataStore.edit { it[Keys.SELECTED_VOICE_ID] = voiceId }
    }

    suspend fun setDefaultExportMode(mode: SrtExportMode) {
        appContext.vietDubDataStore.edit { it[Keys.DEFAULT_EXPORT_MODE] = mode.name }
    }

    suspend fun setPreferYoutubeDlForYouTube(prefer: Boolean) {
        appContext.vietDubDataStore.edit { it[Keys.PREFER_YTDLP_FOR_YOUTUBE] = prefer }
    }

    suspend fun setTranslationMode(mode: TranslationMode) {
        appContext.vietDubDataStore.edit { it[Keys.TRANSLATION_MODE] = mode.name }
    }

    suspend fun setTranslationEngineEnabled(engineId: String, enabled: Boolean) {
        appContext.vietDubDataStore.edit { prefs ->
            val current = (prefs[Keys.ENABLED_TRANSLATION_ENGINES] ?: TranslationApiEngine.defaultEnabledIds).toMutableSet()
            if (enabled) {
                current.add(engineId)
            } else if (current.size > 1) {
                current.remove(engineId)
            }
            prefs[Keys.ENABLED_TRANSLATION_ENGINES] = current
        }
    }

    suspend fun setUseDictionaryBeforeApi(enabled: Boolean) {
        appContext.vietDubDataStore.edit { it[Keys.USE_DICTIONARY_BEFORE_API] = enabled }
    }

    suspend fun setCustomLibreTranslateUrl(url: String) {
        appContext.vietDubDataStore.edit { it[Keys.CUSTOM_LIBRE_TRANSLATE_URL] = url.trim() }
    }
}
