package com.example.speech.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.speechSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "localmind_speech_settings"
)

/**
 * Isolated DataStore repository for TTS preferences (`localmind_speech_settings`).
 * Never touches `PreferencesRepository` (`localmind_settings`).
 */
class SpeechPreferencesRepository(private val context: Context) {

    private object Keys {
        val SELECTED_MODEL_ID = stringPreferencesKey("selected_model_id")
        val SELECTED_VOICE_ID = stringPreferencesKey("selected_voice_id")
        val LANGUAGE_TAG = stringPreferencesKey("language_tag")
        val ACCENT_TAG = stringPreferencesKey("accent_tag")
        val SPEECH_RATE = floatPreferencesKey("speech_rate")
        val PITCH = floatPreferencesKey("pitch")
        val VOLUME = floatPreferencesKey("volume")
        val AUTO_SPEAK = booleanPreferencesKey("auto_speak")
        val STREAMING_ENABLED = booleanPreferencesKey("streaming_enabled")
        val READ_ENTIRE_RESPONSE = booleanPreferencesKey("read_entire_response")
        val SLANG_PREPROCESSING = booleanPreferencesKey("slang_preprocessing")
        val SPEECH_STYLE = stringPreferencesKey("speech_style")
    }

    val preferencesFlow: Flow<SpeechPreferences> = context.speechSettingsDataStore.data
        .catch { err ->
            if (err is IOException) emit(emptyPreferences()) else throw err
        }
        .map { prefs ->
            SpeechPreferences(
                selectedModelId = prefs[Keys.SELECTED_MODEL_ID]?.takeIf { it.isNotBlank() },
                selectedVoiceId = prefs[Keys.SELECTED_VOICE_ID]?.takeIf { it.isNotBlank() },
                languageTag = prefs[Keys.LANGUAGE_TAG]?.takeIf { it.isNotBlank() } ?: "en-US",
                accentTag = prefs[Keys.ACCENT_TAG].orEmpty(),
                speechRate = (prefs[Keys.SPEECH_RATE] ?: 1.0f).coerceIn(SpeechPreferences.MIN_RATE, SpeechPreferences.MAX_RATE),
                pitch = (prefs[Keys.PITCH] ?: 1.0f).coerceIn(SpeechPreferences.MIN_PITCH, SpeechPreferences.MAX_PITCH),
                volume = (prefs[Keys.VOLUME] ?: 1.0f).coerceIn(0f, 1f),
                autoSpeak = prefs[Keys.AUTO_SPEAK] ?: false,
                streamingEnabled = prefs[Keys.STREAMING_ENABLED] ?: true,
                readEntireResponse = prefs[Keys.READ_ENTIRE_RESPONSE] ?: true,
                slangPreprocessingEnabled = prefs[Keys.SLANG_PREPROCESSING] ?: false,
                speechStyle = prefs[Keys.SPEECH_STYLE]
                    ?.let { name -> runCatching { SpeechStyle.valueOf(name) }.getOrNull() }
                    ?: SpeechStyle.NORMAL
            )
        }

    suspend fun updateSelectedModel(modelId: String?) {
        context.speechSettingsDataStore.edit { prefs ->
            if (modelId.isNullOrBlank()) prefs.remove(Keys.SELECTED_MODEL_ID)
            else prefs[Keys.SELECTED_MODEL_ID] = modelId
        }
    }

    suspend fun updateSelectedVoice(voiceId: String?) {
        context.speechSettingsDataStore.edit { prefs ->
            if (voiceId.isNullOrBlank()) prefs.remove(Keys.SELECTED_VOICE_ID)
            else prefs[Keys.SELECTED_VOICE_ID] = voiceId
        }
    }

    suspend fun updateLanguage(languageTag: String) {
        context.speechSettingsDataStore.edit { it[Keys.LANGUAGE_TAG] = languageTag.trim().ifBlank { "en-US" } }
    }

    suspend fun updateAccent(accentTag: String) {
        context.speechSettingsDataStore.edit { it[Keys.ACCENT_TAG] = accentTag.trim() }
    }

    suspend fun updateSpeechRate(rate: Float) {
        context.speechSettingsDataStore.edit {
            it[Keys.SPEECH_RATE] = rate.coerceIn(SpeechPreferences.MIN_RATE, SpeechPreferences.MAX_RATE)
        }
    }

    suspend fun updatePitch(pitch: Float) {
        context.speechSettingsDataStore.edit {
            it[Keys.PITCH] = pitch.coerceIn(SpeechPreferences.MIN_PITCH, SpeechPreferences.MAX_PITCH)
        }
    }

    suspend fun updateVolume(volume: Float) {
        context.speechSettingsDataStore.edit { it[Keys.VOLUME] = volume.coerceIn(0f, 1f) }
    }

    suspend fun updateAutoSpeak(enabled: Boolean) {
        context.speechSettingsDataStore.edit { it[Keys.AUTO_SPEAK] = enabled }
    }

    suspend fun updateStreamingEnabled(enabled: Boolean) {
        context.speechSettingsDataStore.edit { it[Keys.STREAMING_ENABLED] = enabled }
    }

    suspend fun updateReadEntireResponse(enabled: Boolean) {
        context.speechSettingsDataStore.edit { it[Keys.READ_ENTIRE_RESPONSE] = enabled }
    }

    suspend fun updateSlangPreprocessing(enabled: Boolean) {
        context.speechSettingsDataStore.edit { it[Keys.SLANG_PREPROCESSING] = enabled }
    }

    suspend fun updateSpeechStyle(style: SpeechStyle) {
        context.speechSettingsDataStore.edit { it[Keys.SPEECH_STYLE] = style.name }
    }

    suspend fun resetToDefaults() {
        context.speechSettingsDataStore.edit { it.clear() }
    }
}
