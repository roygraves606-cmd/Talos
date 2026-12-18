package com.example.speech.providers

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.example.speech.core.AudioData
import com.example.speech.core.TTSProvider
import com.example.speech.core.TtsCapabilities
import com.example.speech.core.TtsInitConfig
import com.example.speech.core.TtsProviderState
import com.example.speech.core.TtsRuntimeKind
import com.example.speech.core.TtsSynthesisRequest
import com.example.speech.core.TtsVoiceDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Verified zero-download offline adapter backed by Android's platform [TextToSpeech].
 *
 * Uses [TextToSpeech.synthesizeToFile] into private cache storage so [com.example.speech.audio.AudioPlayer]
 * owns unified AudioTrack playback, pause/resume/stop, volume scaling, and AudioFocus handling.
 * Reports exact installed voice metadata and capabilities — never fabricating offline readiness
 * or claiming native emotion/streaming support.
 */
class AndroidTextToSpeechProvider(
    private val context: Context
) : TTSProvider {

    override val id: String = PROVIDER_ID
    override val displayName: String = "Android System Voices"
    override val runtimeKind: TtsRuntimeKind = TtsRuntimeKind.ANDROID_SYSTEM_TTS
    override val isHeavyNativeModel: Boolean = false

    private val _state = MutableStateFlow<TtsProviderState>(TtsProviderState.Uninitialized)
    override val state: StateFlow<TtsProviderState> = _state.asStateFlow()

    @Volatile
    private var currentCapabilities: TtsCapabilities = TtsCapabilities(
        supportsOfflineSynthesis = false,
        supportsStreaming = false,
        supportsPitch = true,
        supportsSpeechRate = true,
        supportsMultiSpeaker = false,
        supportsNativeEmotion = false,
        supportsFileSynthesis = true
    )

    override val capabilities: TtsCapabilities
        get() = currentCapabilities

    private val tempDir: File by lazy {
        File(context.applicationContext.cacheDir, "tts_synth_temp").apply { mkdirs() }
    }

    @Volatile
    private var tts: TextToSpeech? = null

    private val voiceMap = ConcurrentHashMap<String, Voice>()
    private val pendingUtterances = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    override suspend fun initialize(config: TtsInitConfig): Result<Unit> {
        releaseEngineOnly()
        _state.value = TtsProviderState.Initializing

        val initDeferred = CompletableDeferred<Int>()
        val created = try {
            withContext(Dispatchers.Main.immediate) {
                TextToSpeech(context.applicationContext) { status ->
                    if (!initDeferred.isCompleted) {
                        initDeferred.complete(status)
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val msg = t.message ?: "Android TextToSpeech could not be started on this device."
            _state.value = TtsProviderState.Error(msg)
            return Result.failure(t)
        }

        val status = withTimeoutOrNull(INIT_TIMEOUT_MS) { initDeferred.await() }
        if (status == null) {
            runCatching { created.shutdown() }
            val msg = "Android TextToSpeech initialization timed out."
            _state.value = TtsProviderState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }
        if (status != TextToSpeech.SUCCESS) {
            runCatching { created.shutdown() }
            val msg = "Android TextToSpeech unavailable (status code $status). Install or enable a system TTS engine."
            _state.value = TtsProviderState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }

        created.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                if (utteranceId != null) {
                    pendingUtterances.remove(utteranceId)?.complete(Unit)
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId != null) {
                    pendingUtterances.remove(utteranceId)?.completeExceptionally(
                        IllegalStateException("Android TTS failed to synthesize audio.")
                    )
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId != null) {
                    pendingUtterances.remove(utteranceId)?.completeExceptionally(
                        IllegalStateException("Android TTS synthesis error (code $errorCode).")
                    )
                }
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId != null) {
                    pendingUtterances.remove(utteranceId)?.cancel(
                        CancellationException("Android TTS synthesis stopped.")
                    )
                }
            }
        })

        tts = created

        // Query real voices installed on the device
        val rawVoices = runCatching { created.voices.orEmpty() }.getOrDefault(emptySet())
        voiceMap.clear()
        rawVoices.forEach { v -> voiceMap[v.name] = v }

        val offlineVoices = rawVoices.filter { !it.isNetworkConnectionRequired }
        val langResult = resolveDefaultLocale(created, config.defaultLanguageTag)
        val hasLocaleOffline = langResult != TextToSpeech.LANG_MISSING_DATA &&
            langResult != TextToSpeech.LANG_NOT_SUPPORTED
        val isOfflineReady = offlineVoices.isNotEmpty() || hasLocaleOffline

        val supportedLanguages = offlineVoices
            .mapNotNull { it.locale?.toLanguageTag()?.takeIf { tag -> tag.isNotBlank() } }
            .distinct()
            .sorted()

        currentCapabilities = TtsCapabilities(
            supportsOfflineSynthesis = isOfflineReady,
            supportsStreaming = false,
            supportsPitch = true,
            supportsSpeechRate = true,
            supportsMultiSpeaker = offlineVoices.size > 1,
            supportsNativeEmotion = false,
            supportsFileSynthesis = true,
            supportedLanguages = supportedLanguages
        )

        if (!config.preferredVoiceId.isNullOrBlank()) {
            applyVoiceOrLocale(created, config.preferredVoiceId, config.defaultLanguageTag)
        }

        val label = if (offlineVoices.isNotEmpty()) {
            "Android System TTS (${offlineVoices.size} offline)"
        } else if (hasLocaleOffline) {
            "Android System TTS"
        } else {
            "Android System TTS (no offline voice data)"
        }

        _state.value = TtsProviderState.Ready(
            loadedModelLabel = label,
            offlineReady = isOfflineReady,
            voiceCount = offlineVoices.size
        )
        return Result.success(Unit)
    }

    override fun generate(request: TtsSynthesisRequest): Flow<AudioData> = flow {
        val engine = tts ?: throw IllegalStateException("Android TextToSpeech is not initialized.")
        if (request.text.isBlank()) return@flow

        val prevState = _state.value
        _state.value = TtsProviderState.Synthesizing

        val tempWav = File(tempDir, "utt_${request.utteranceId.replace(Regex("[^a-zA-Z0-9_-]"), "_")}.wav")
        val done = CompletableDeferred<Unit>()
        pendingUtterances[request.utteranceId] = done

        try {
            applyVoiceOrLocale(engine, request.voiceId, request.languageTag)
            engine.setSpeechRate(request.speechRate.coerceIn(0.4f, 2.5f))
            engine.setPitch(request.pitch.coerceIn(0.5f, 2.0f))

            val params = Bundle()
            val enqueueStatus = engine.synthesizeToFile(request.text, params, tempWav, request.utteranceId)
            if (enqueueStatus != TextToSpeech.SUCCESS) {
                throw IllegalStateException("Android TTS rejected synthesis request (status $enqueueStatus).")
            }

            val completed = withTimeoutOrNull(SYNTH_TIMEOUT_MS) {
                done.await()
                true
            }
            if (completed != true) {
                runCatching { engine.stop() }
                throw IllegalStateException("Android TTS synthesis timed out.")
            }

            if (!tempWav.exists() || tempWav.length() < 44L) {
                throw IllegalStateException("Android TTS produced empty audio (check offline voice data in system settings).")
            }

            val parsed = AudioData.parseWavFile(
                file = tempWav,
                chunkIndex = request.chunkIndex,
                isFinalChunk = request.isFinalChunk
            ).getOrThrow()

            emit(parsed)
        } finally {
            pendingUtterances.remove(request.utteranceId)
            runCatching { if (tempWav.exists()) tempWav.delete() }
            if (_state.value is TtsProviderState.Synthesizing) {
                _state.value = prevState
            }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun getAvailableVoices(): List<TtsVoiceDescriptor> = withContext(Dispatchers.IO) {
        val engine = tts ?: return@withContext emptyList()
        val rawVoices = runCatching { engine.voices.orEmpty() }.getOrDefault(emptySet())
        rawVoices
            .sortedWith(compareBy<Voice>({ it.isNetworkConnectionRequired }, { it.locale?.toLanguageTag().orEmpty() }, { it.name }))
            .map { voice ->
                TtsVoiceDescriptor(
                    id = voice.name,
                    displayName = formatVoiceName(voice),
                    languageTag = voice.locale?.toLanguageTag() ?: "und",
                    accentOrRegion = voice.locale?.displayCountry?.takeIf { it.isNotBlank() },
                    requiresNetwork = voice.isNetworkConnectionRequired,
                    qualityLabel = qualityLabel(voice.quality)
                )
            }
    }

    override fun stop() {
        runCatching { tts?.stop() }
        val entries = pendingUtterances.values.toList()
        pendingUtterances.clear()
        entries.forEach { it.cancel(CancellationException("TTS stopped.")) }
    }

    override fun release() {
        stop()
        releaseEngineOnly()
        runCatching { tempDir.listFiles()?.forEach { it.delete() } }
        _state.value = TtsProviderState.Released
    }

    private fun releaseEngineOnly() {
        voiceMap.clear()
        tts?.let { engine ->
            runCatching {
                engine.stop()
                engine.shutdown()
            }
        }
        tts = null
    }

    private fun resolveDefaultLocale(engine: TextToSpeech, languageTag: String?): Int {
        val locale = if (!languageTag.isNullOrBlank()) {
            Locale.forLanguageTag(languageTag)
        } else {
            Locale.getDefault()
        }
        return runCatching { engine.setLanguage(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
    }

    private fun applyVoiceOrLocale(engine: TextToSpeech, voiceId: String?, languageTag: String?) {
        if (!voiceId.isNullOrBlank()) {
            val voice = voiceMap[voiceId] ?: runCatching { engine.voices?.firstOrNull { it.name == voiceId } }.getOrNull()
            if (voice != null && !voice.isNetworkConnectionRequired) {
                runCatching { engine.voice = voice }
                return
            }
        }
        if (!languageTag.isNullOrBlank()) {
            runCatching { engine.setLanguage(Locale.forLanguageTag(languageTag)) }
        }
    }

    private fun formatVoiceName(voice: Voice): String {
        val langDisplay = voice.locale?.getDisplayName(Locale.getDefault())?.takeIf { it.isNotBlank() }
            ?: voice.locale?.toLanguageTag()
            ?: voice.name
        val shortCode = voice.name.substringAfterLast('#').substringAfterLast('-').uppercase(Locale.US).take(6)
        return if (shortCode.isNotBlank() && !langDisplay.contains(shortCode, ignoreCase = true)) {
            "$langDisplay ($shortCode)"
        } else {
            langDisplay
        }
    }

    private fun qualityLabel(quality: Int): String = when {
        quality >= Voice.QUALITY_VERY_HIGH -> "Very High"
        quality >= Voice.QUALITY_HIGH -> "High"
        quality >= Voice.QUALITY_NORMAL -> "Normal"
        quality >= Voice.QUALITY_LOW -> "Low"
        else -> "Standard"
    }

    companion object {
        const val PROVIDER_ID = "android_system_tts"
        private const val INIT_TIMEOUT_MS = 10_000L
        private const val SYNTH_TIMEOUT_MS = 30_000L
    }
}
