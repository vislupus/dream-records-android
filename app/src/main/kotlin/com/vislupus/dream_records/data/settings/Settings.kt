package com.vislupus.dream_records.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vislupus.dream_records.config.AppConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** User-changeable settings (persisted in the sandbox via DataStore). */
data class Settings(
    val languageCode: String = AppConfig.App.DEFAULT_LANGUAGE,
    val silenceTimeoutMin: Int = AppConfig.Recording.DEFAULT_SILENCE_TIMEOUT_MIN,
    val geminiApiKey: String = "",
    /**
     * Model IDs are free text, so a new provider version only needs a change in Settings.
     * Empty = the provider's DEFAULT_MODEL from AppConfig (see Provider.model()).
     */
    val geminiModel: String = "",
    val groqApiKey: String = "",
    val groqModel: String = "",
    val elevenLabsApiKey: String = "",
    val elevenLabsModel: String = "",
    /** ISO-639-1 code passed to the transcription models; empty = auto-detect. */
    val spokenLanguage: String = "",
)

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class SettingsStore(private val context: Context) {
    private object Keys {
        val LANGUAGE = stringPreferencesKey("language")
        val SILENCE_MIN = intPreferencesKey("silence_timeout_min")
        val GEMINI = stringPreferencesKey("gemini_api_key")
        val GEMINI_MODEL = stringPreferencesKey("gemini_model")
        val GROQ = stringPreferencesKey("groq_api_key")
        val GROQ_MODEL = stringPreferencesKey("groq_model")
        val ELEVEN = stringPreferencesKey("elevenlabs_api_key")
        val ELEVEN_MODEL = stringPreferencesKey("elevenlabs_model")
        val SPOKEN = stringPreferencesKey("spoken_language")
    }

    val settings: Flow<Settings> = context.dataStore.data.map { p ->
        Settings(
            languageCode = p[Keys.LANGUAGE] ?: AppConfig.App.DEFAULT_LANGUAGE,
            silenceTimeoutMin = p[Keys.SILENCE_MIN] ?: AppConfig.Recording.DEFAULT_SILENCE_TIMEOUT_MIN,
            geminiApiKey = p[Keys.GEMINI] ?: "",
            geminiModel = p[Keys.GEMINI_MODEL] ?: "",
            groqApiKey = p[Keys.GROQ] ?: "",
            groqModel = p[Keys.GROQ_MODEL] ?: "",
            elevenLabsApiKey = p[Keys.ELEVEN] ?: "",
            elevenLabsModel = p[Keys.ELEVEN_MODEL] ?: "",
            spokenLanguage = p[Keys.SPOKEN] ?: "",
        )
    }

    suspend fun setLanguage(code: String) = context.dataStore.edit { it[Keys.LANGUAGE] = code }
    suspend fun setSilenceTimeout(min: Int) = context.dataStore.edit { it[Keys.SILENCE_MIN] = min }
    suspend fun setGeminiKey(v: String) = context.dataStore.edit { it[Keys.GEMINI] = v.trim() }
    suspend fun setGroqKey(v: String) = context.dataStore.edit { it[Keys.GROQ] = v.trim() }
    suspend fun setElevenLabsKey(v: String) = context.dataStore.edit { it[Keys.ELEVEN] = v.trim() }
    suspend fun setGeminiModel(v: String) = setModel(Keys.GEMINI_MODEL, v)
    suspend fun setGroqModel(v: String) = setModel(Keys.GROQ_MODEL, v)
    suspend fun setElevenLabsModel(v: String) = setModel(Keys.ELEVEN_MODEL, v)
    suspend fun setSpokenLanguage(v: String) = context.dataStore.edit { it[Keys.SPOKEN] = v.trim().lowercase() }

    /** An empty model field means "use the default from AppConfig", so nothing is stored for it. */
    private suspend fun setModel(key: Preferences.Key<String>, v: String) = context.dataStore.edit {
        val id = v.trim()
        if (id.isEmpty()) it.remove(key) else it[key] = id
    }
}
