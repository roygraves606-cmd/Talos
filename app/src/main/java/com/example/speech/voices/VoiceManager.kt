package com.example.speech.voices

import com.example.speech.core.SpeechQueueItem
import com.example.speech.core.TTSManager
import com.example.speech.core.TTSProvider
import com.example.speech.models.InstalledTtsModelEntity
import com.example.speech.models.TTSModelCatalog
import com.example.speech.providers.AndroidTextToSpeechProvider
import com.example.speech.providers.OnnxModelConfigParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Coordinates real voice/speaker discovery, per-model selected voice ID, and offline previews
 * without touching any LLM engine or mutating stored model files.
 */
class VoiceManager(
    private val ttsManager: TTSManager,
    private val androidTtsProvider: AndroidTextToSpeechProvider
) {
    private val _selectedVoicesByModel = MutableStateFlow<Map<String, String>>(emptyMap())
    val selectedVoicesByModel: StateFlow<Map<String, String>> = _selectedVoicesByModel.asStateFlow()

    fun getSelectedVoiceId(modelId: String): String? = _selectedVoicesByModel.value[modelId]

    fun selectVoice(modelId: String, voiceId: String) {
        _selectedVoicesByModel.value = _selectedVoicesByModel.value + (modelId to voiceId)
    }

    /**
     * Lists real voices for a model:
     * - For built-in Android Voices: queries `AndroidTextToSpeechProvider.getAvailableVoices()`.
     * - For installed ONNX/Sherpa packs: parses actual `speaker_id_map`, `voices/` files, or `speakers.json`.
     * - Never fabricates speaker entries for unverified/uninstalled models.
     */
    suspend fun listVoicesForModel(
        modelId: String,
        installedEntity: InstalledTtsModelEntity? = null,
        activeProvider: TTSProvider? = null
    ): List<VoiceMetadata> = withContext(Dispatchers.IO) {
        when {
            modelId == TTSModelCatalog.ID_ANDROID_SYSTEM -> {
                androidTtsProvider.getAvailableVoices()
                    .map { VoiceMetadata.fromDescriptor(modelId, it) }
            }
            activeProvider != null && activeProvider.id == modelId -> {
                activeProvider.getAvailableVoices()
                    .map { VoiceMetadata.fromDescriptor(modelId, it) }
            }
            installedEntity != null -> {
                OnnxModelConfigParser.parseDirectory(File(installedEntity.installDirPath))
                    .speakers
                    .map { VoiceMetadata.fromDescriptor(modelId, it) }
            }
            else -> emptyList()
        }
    }

    /**
     * Triggers an offline voice preview via [TTSManager] once the model's provider is active & ready.
     */
    fun previewVoice(voice: VoiceMetadata, sampleText: String = DEFAULT_PREVIEW_TEXT) {
        ttsManager.speak(
            text = sampleText,
            sourceTag = SpeechQueueItem.SOURCE_PREVIEW,
            voiceId = voice.id,
            languageTag = voice.languageTag.takeUnless { it == "und" }
        )
    }

    fun stopPreview() {
        ttsManager.stop()
    }

    companion object {
        const val DEFAULT_PREVIEW_TEXT = "This is an offline preview of the selected voice."
    }
}
