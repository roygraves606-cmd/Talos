package com.example.speech.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * Main-thread lifecycle wrapper around Android's system [SpeechRecognizer] for hands-free
 * continuous voice-to-voice turn-taking ("user speak -> AI speak -> user speak").
 *
 * Never fabricates transcripts: delegates directly to Android's platform speech recognizer.
 */
class AndroidLiveSpeechListener(
    private val context: Context,
    private val onReady: () -> Unit,
    private val onSpeechStart: () -> Unit,
    private val onRmsNormalized: (Float) -> Unit,
    private val onTranscriptResult: (String) -> Unit,
    private val onSilenceOrRetryable: () -> Unit,
    private val onPermissionDenied: () -> Unit,
    private val onError: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var isDestroyed = false
    private var activeListening = false

    fun isAvailable(): Boolean = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)

    fun startListening(
        languageTag: String? = null,
        preferOffline: Boolean = false
    ) {
        runOnMain {
            if (isDestroyed) return@runOnMain
            if (!isAvailable()) {
                activeListening = false
                onError("On-device or system speech recognition service is unavailable on this device.")
                return@runOnMain
            }
            val instance = ensureRecognizer()
            if (instance == null) {
                activeListening = false
                onError("Unable to initialize Android SpeechRecognizer.")
                return@runOnMain
            }

            runCatching { instance.cancel() }
            activeListening = true

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                val resolvedTag = languageTag?.trim()?.takeIf { it.isNotEmpty() }
                    ?: Locale.getDefault().toLanguageTag()
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, resolvedTag)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                if (preferOffline) {
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                }
            }

            runCatching {
                instance.startListening(intent)
            }.onFailure { err ->
                activeListening = false
                onError(err.message ?: "Failed to start microphone speech recognition.")
            }
        }
    }

    fun stopListening() {
        runOnMain {
            activeListening = false
            runCatching { recognizer?.stopListening() }
        }
    }

    fun cancelListening() {
        runOnMain {
            activeListening = false
            onRmsNormalized(0f)
            runCatching { recognizer?.cancel() }
        }
    }

    fun destroy() {
        runOnMain {
            isDestroyed = true
            activeListening = false
            onRmsNormalized(0f)
            runCatching { recognizer?.cancel() }
            runCatching { recognizer?.destroy() }
            recognizer = null
        }
    }

    private fun ensureRecognizer(): SpeechRecognizer? {
        if (recognizer != null) return recognizer
        val created = runCatching {
            SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
        }.getOrNull() ?: return null

        created.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (!isDestroyed && activeListening) {
                    onReady()
                }
            }

            override fun onBeginningOfSpeech() {
                if (!isDestroyed && activeListening) {
                    onSpeechStart()
                }
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (!isDestroyed && activeListening) {
                    val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    onRmsNormalized(normalized)
                }
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                if (!isDestroyed) {
                    onRmsNormalized(0f)
                }
            }

            override fun onError(error: Int) {
                if (isDestroyed) return
                val wasListening = activeListening
                activeListening = false
                onRmsNormalized(0f)
                if (!wasListening) return

                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                        onSilenceOrRetryable()
                    }
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        onPermissionDenied()
                    }
                    SpeechRecognizer.ERROR_AUDIO -> {
                        onError("Microphone audio capture error.")
                    }
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> {
                        onError("Speech recognition needs an offline Android voice pack or internet connection.")
                    }
                    SpeechRecognizer.ERROR_CLIENT -> {
                        onSilenceOrRetryable()
                    }
                    else -> {
                        onError("Speech recognition error ($error).")
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                if (isDestroyed) return
                activeListening = false
                onRmsNormalized(0f)
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val spoken = matches?.firstOrNull()?.trim().orEmpty()
                if (spoken.isNotBlank()) {
                    onTranscriptResult(spoken)
                } else {
                    onSilenceOrRetryable()
                }
            }

            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        recognizer = created
        return created
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
