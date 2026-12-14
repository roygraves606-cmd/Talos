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
import com.example.BuildConfig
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
    val maxAgentIterations: Int = 8,
    val requireCodeRunConfirmation: Boolean = true,
    val requireFileDeleteConfirmation: Boolean = true,
    val gmailOAuthClientId: String = "",
    val activeModelRepoId: String? = null
)

class PreferencesRepository(private val context: Context) {

    val preferencesFlow: Flow<WorkstationPreferences> = context.dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            val themeStr = prefs[KEY_THEME_MODE] ?: ThemeMode.DARK.name
            val theme = runCatching { ThemeMode.valueOf(themeStr) }.getOrDefault(ThemeMode.DARK)
            val buildClientId = runCatching { BuildConfig.GMAIL_OAUTH_CLIENT_ID }
                .getOrDefault("")
                .takeUnless { it == "YOUR_GOOGLE_OAUTH_CLIENT_ID" }
                .orEmpty()
            val savedClientId = prefs[KEY_GMAIL_CLIENT_ID].orEmpty()
            WorkstationPreferences(
                themeMode = theme,
                offlineMode = prefs[KEY_OFFLINE_MODE] ?: false,
                defaultTemperature = (prefs[KEY_TEMPERATURE] ?: 0.7).coerceIn(0.0, 1.5),
                defaultTopP = (prefs[KEY_TOP_P] ?: 0.95).coerceIn(0.05, 1.0),
                defaultTopK = (prefs[KEY_TOP_K] ?: 40).coerceIn(1, 100),
                defaultContextLength = (prefs[KEY_CONTEXT_LEN] ?: 2048).coerceIn(512, 8192),
                maxAgentIterations = prefs[KEY_MAX_AGENT_ITERS] ?: 8,
                requireCodeRunConfirmation = prefs[KEY_REQ_CODE_CONFIRM] ?: true,
                requireFileDeleteConfirmation = prefs[KEY_REQ_DELETE_CONFIRM] ?: true,
                gmailOAuthClientId = savedClientId.ifBlank { buildClientId },
                activeModelRepoId = prefs[KEY_ACTIVE_MODEL_REPO]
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

    suspend fun setMaxAgentIterations(iterations: Int) {
        context.dataStore.edit { it[KEY_MAX_AGENT_ITERS] = iterations.coerceIn(1, 20) }
    }

    suspend fun setSecurityToggles(requireCodeConfirm: Boolean, requireDeleteConfirm: Boolean) {
        context.dataStore.edit {
            it[KEY_REQ_CODE_CONFIRM] = requireCodeConfirm
            it[KEY_REQ_DELETE_CONFIRM] = requireDeleteConfirm
        }
    }

    suspend fun setGmailOAuthClientId(clientId: String) {
        context.dataStore.edit { it[KEY_GMAIL_CLIENT_ID] = clientId.trim() }
    }

    suspend fun setActiveModelRepoId(repoId: String?) {
        context.dataStore.edit {
            if (repoId == null) it.remove(KEY_ACTIVE_MODEL_REPO) else it[KEY_ACTIVE_MODEL_REPO] = repoId
        }
    }

    companion object {
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_OFFLINE_MODE = booleanPreferencesKey("offline_mode")
        private val KEY_TEMPERATURE = doublePreferencesKey("default_temperature")
        private val KEY_TOP_P = doublePreferencesKey("default_top_p")
        private val KEY_TOP_K = intPreferencesKey("default_top_k")
        private val KEY_CONTEXT_LEN = intPreferencesKey("default_context_length")
        private val KEY_MAX_AGENT_ITERS = intPreferencesKey("max_agent_iterations")
        private val KEY_REQ_CODE_CONFIRM = booleanPreferencesKey("require_code_confirm")
        private val KEY_REQ_DELETE_CONFIRM = booleanPreferencesKey("require_delete_confirm")
        private val KEY_GMAIL_CLIENT_ID = stringPreferencesKey("gmail_oauth_client_id")
        private val KEY_ACTIVE_MODEL_REPO = stringPreferencesKey("active_model_repo_id")
    }
}
