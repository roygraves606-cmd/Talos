package com.example.speech.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Current audio focus state owned by the TTS audio subsystem.
 */
enum class AudioFocusState(val duckMultiplier: Float) {
    NONE(1.0f),
    HELD(1.0f),
    DUCKED(0.2f),
    PAUSED_TRANSIENT(0.0f),
    LOST(0.0f)
}

/**
 * Listener notified by [AudioFocusManager] when Android requests ducking, pause, resume, or stop.
 */
interface AudioFocusCallbacks {
    fun onDuckFactorChanged(multiplier: Float)
    fun onTransientPause()
    fun onFocusRegained()
    fun onPermanentLoss()
}

/**
 * Manages Android audio focus for offline TTS playback (API 24+).
 * Uses [AudioFocusRequest] on Android O+ and legacy focus calls on API 24–25.
 */
class AudioFocusManager(
    context: Context,
    private val callbacks: AudioFocusCallbacks
) {
    private val audioManager: AudioManager? =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val _state = MutableStateFlow(AudioFocusState.NONE)
    val state: StateFlow<AudioFocusState> = _state.asStateFlow()

    @Volatile
    private var activeRequest: AudioFocusRequest? = null

    @Volatile
    private var hasFocus: Boolean = false

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        handleFocusChange(focusChange)
    }

    /**
     * Requests transient speech focus (ducking other media like music/podcasts when allowed).
     * Returns true if playback is permitted to start immediately.
     */
    @Synchronized
    fun requestFocus(): Boolean {
        val manager = audioManager ?: run {
            _state.value = AudioFocusState.HELD
            hasFocus = true
            return true
        }
        if (hasFocus && _state.value == AudioFocusState.HELD) return true

        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
            activeRequest = req
            runCatching { manager.requestAudioFocus(req) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                manager.requestAudioFocus(
                    focusChangeListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        }

        return if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            hasFocus = true
            _state.value = AudioFocusState.HELD
            callbacks.onDuckFactorChanged(AudioFocusState.HELD.duckMultiplier)
            true
        } else {
            hasFocus = false
            _state.value = AudioFocusState.NONE
            false
        }
    }

    /**
     * Releases any held audio focus back to Android.
     */
    @Synchronized
    fun abandonFocus() {
        val manager = audioManager
        if (manager != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeRequest?.let { req ->
                    runCatching { manager.abandonAudioFocusRequest(req) }
                }
                activeRequest = null
            } else {
                @Suppress("DEPRECATION")
                runCatching { manager.abandonAudioFocus(focusChangeListener) }
            }
        }
        hasFocus = false
        _state.value = AudioFocusState.NONE
        callbacks.onDuckFactorChanged(1.0f)
    }

    /**
     * Processes Android audio focus change constants. Exposed internally for deterministic unit tests.
     */
    fun handleFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                val prev = _state.value
                _state.value = AudioFocusState.HELD
                callbacks.onDuckFactorChanged(AudioFocusState.HELD.duckMultiplier)
                if (prev == AudioFocusState.PAUSED_TRANSIENT) {
                    callbacks.onFocusRegained()
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                _state.value = AudioFocusState.DUCKED
                callbacks.onDuckFactorChanged(AudioFocusState.DUCKED.duckMultiplier)
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                _state.value = AudioFocusState.PAUSED_TRANSIENT
                callbacks.onDuckFactorChanged(0.0f)
                callbacks.onTransientPause()
            }

            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                _state.value = AudioFocusState.LOST
                callbacks.onDuckFactorChanged(0.0f)
                callbacks.onPermanentLoss()
            }
        }
    }
}
