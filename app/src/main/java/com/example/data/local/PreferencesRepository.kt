package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.inference.InferenceSpeedMode
import com.example.ui.theme.RoleplayActionColorPreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "localmind_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    DARK("Dark"),
    LIGHT("Light")
}

data class WorkstationPreferences(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val offlineMode: Boolean = false,
    val defaultTemperature: Double = 0.7,
    val defaultTopP: Double = 0.95,
    val defaultTopK: Int = 40,
    val defaultContextLength: Int = 2048,
    val requireFileDeleteConfirmation: Boolean = true,
    val activeModelRepoId: String? = null,
    val roleplayActionColor: RoleplayActionColorPreset = RoleplayActionColorPreset.AMBER,
    val speedMode: InferenceSpeedMode = InferenceSpeedMode.FAST
)

class PreferencesRepository(private val context: Context) {

    val preferencesFlow: Flow<WorkstationPreferences> = context.dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            val themeStr = prefs[KEY_THEME_MODE] ?: ThemeMode.DARK.name
            val theme = runCatching { ThemeMode.valueOf(themeStr) }.getOrDefault(ThemeMode.DARK)
            val actionColorStr = prefs[KEY_ROLEPLAY_ACTION_COLOR] ?: RoleplayActionColorPreset.AMBER.name
            val actionColor = runCatching { RoleplayActionColorPreset.valueOf(actionColorStr) }
                .getOrDefault(RoleplayActionColorPreset.AMBER)
            val speedStr = prefs[KEY_SPEED_MODE] ?: InferenceSpeedMode.FAST.name
            val speedMode = runCatching { InferenceSpeedMode.valueOf(speedStr) }
                .getOrDefault(InferenceSpeedMode.FAST)
            WorkstationPreferences(
                themeMode = theme,
                offlineMode = prefs[KEY_OFFLINE_MODE] ?: false,
                defaultTemperature = (prefs[KEY_TEMPERATURE] ?: 0.7).coerceIn(0.0, 1.5),
                defaultTopP = (prefs[KEY_TOP_P] ?: 0.95).coerceIn(0.05, 1.0),
                defaultTopK = (prefs[KEY_TOP_K] ?: 40).coerceIn(1, 100),
                defaultContextLength = (prefs[KEY_CONTEXT_LEN] ?: 2048).coerceIn(512, 8192),
                requireFileDeleteConfirmation = prefs[KEY_REQ_DELETE_CONFIRM] ?: true,
                activeModelRepoId = prefs[KEY_ACTIVE_MODEL_REPO],
                roleplayActionColor = actionColor,
                speedMode = speedMode
            )
        }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[KEY_THEME_MODE] = mode.name }
    }

    suspend fun setOfflineMode(enabled: Boolean) {
        context.dataStore.edit { it[KEY_OFFLINE_MODE] = enabled }
    }

    suspend fun setSamplerConfig(temperature: Double, topP: Double, topK: Int, contextLength: Int) {
        context.dataStore.edit {
            it[KEY_TEMPERATURE] = temperature.coerceIn(0.0, 1.5)
            it[KEY_TOP_P] = topP.coerceIn(0.05, 1.0)
            it[KEY_TOP_K] = topK.coerceIn(1, 100)
            it[KEY_CONTEXT_LEN] = contextLength.coerceIn(512, 8192)
        }
    }

    suspend fun setRequireFileDeleteConfirmation(requireDeleteConfirm: Boolean) {
        context.dataStore.edit {
            it[KEY_REQ_DELETE_CONFIRM] = requireDeleteConfirm
        }
    }

    suspend fun setActiveModelRepoId(repoId: String?) {
        context.dataStore.edit {
            if (repoId == null) it.remove(KEY_ACTIVE_MODEL_REPO) else it[KEY_ACTIVE_MODEL_REPO] = repoId
        }
    }

    suspend fun setRoleplayActionColor(preset: RoleplayActionColorPreset) {
        context.dataStore.edit {
            it[KEY_ROLEPLAY_ACTION_COLOR] = preset.name
        }
    }

    suspend fun setSpeedMode(mode: InferenceSpeedMode) {
        context.dataStore.edit {
            it[KEY_SPEED_MODE] = mode.name
        }
    }

    companion object {
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_OFFLINE_MODE = booleanPreferencesKey("offline_mode")
        private val KEY_TEMPERATURE = doublePreferencesKey("default_temperature")
        private val KEY_TOP_P = doublePreferencesKey("default_top_p")
        private val KEY_TOP_K = intPreferencesKey("default_top_k")
        private val KEY_CONTEXT_LEN = intPreferencesKey("default_context_length")
        private val KEY_REQ_DELETE_CONFIRM = booleanPreferencesKey("require_delete_confirm")
        private val KEY_ACTIVE_MODEL_REPO = stringPreferencesKey("active_model_repo_id")
        private val KEY_ROLEPLAY_ACTION_COLOR = stringPreferencesKey("roleplay_action_color")
        private val KEY_SPEED_MODE = stringPreferencesKey("inference_speed_mode")
    }
}
