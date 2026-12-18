package com.example.speech.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Snapshot of the decoupled voice-conversation TTS session state.
 * Ready to bind to any future real STT / microphone pipeline without mocking recognition.
 */
data class VoiceConversationTtsState(
    val sessionId: String? = null,
    val isSessionActive: Boolean = false,
    val isStreamingReply: Boolean = false,
    val dispatchedSentenceCount: Int = 0,
    val lastBargeInAtMs: Long? = null,
    val lastCompletedAtMs: Long? = null
)

/**
 * Decoupled speech coordinator for voice-conversation sessions.
 *
 * Guarantees:
 * - **Sentence-chunked streaming:** Emits each completed sentence to [TTSManager] as soon as
 *   a sentence terminator arrives, without waiting for the entire LLM response.
 * - **Immediate barge-in stop:** [onUserBargeIn] cancels all active/queued voice-conversation
 *   speech immediately and drops any un-dispatched streaming buffer.
 * - **Session isolation:** [startNewSession] and [endSession] cancel pending speech from
 *   prior sessions and bump an epoch counter so stale callbacks are ignored safely.
 * - **Zero LLM / STT coupling:** Accepts plain text strings only; never alters LLM engines.
 */
class VoiceConversationTtsController(
    private val ttsManager: TTSManager,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val _state = MutableStateFlow(VoiceConversationTtsState())
    val state: StateFlow<VoiceConversationTtsState> = _state.asStateFlow()

    private var sessionEpoch: Long = 0L
    private var streamedPrefixLength: Int = 0
    private var pendingTail: String = ""
    private var insideThinkBlock: Boolean = false
    private var voiceId: String? = null
    private var languageTag: String? = null
    private var speechRate: Float = 1.0f
    private var pitch: Float = 1.0f
    private var styleHint: String? = null

    /**
     * Starts a fresh voice conversation session, cancelling any pending/active speech from prior sessions.
     */
    fun startNewSession(
        voiceId: String? = null,
        languageTag: String? = null,
        speechRate: Float = 1.0f,
        pitch: Float = 1.0f,
        styleHint: String? = null
    ): String {
        val newSessionId = synchronized(lock) {
            sessionEpoch++
            resetStreamBufferLocked()
            this.voiceId = voiceId
            this.languageTag = languageTag
            this.speechRate = speechRate.coerceIn(0.4f, 2.5f)
            this.pitch = pitch.coerceIn(0.5f, 2.0f)
            this.styleHint = styleHint
            val id = "vc_${UUID.randomUUID().toString().take(10)}"
            _state.value = VoiceConversationTtsState(
                sessionId = id,
                isSessionActive = true,
                isStreamingReply = false,
                dispatchedSentenceCount = 0
            )
            id
        }
        ttsManager.cancelSource(SpeechQueueItem.SOURCE_VOICE_CHAT)
        return newSessionId
    }

    /**
     * Ends the current voice session and cancels all queued/active voice-conversation audio.
     */
    fun endSession() {
        synchronized(lock) {
            sessionEpoch++
            resetStreamBufferLocked()
            _state.value = VoiceConversationTtsState(isSessionActive = false)
        }
        ttsManager.cancelSource(SpeechQueueItem.SOURCE_VOICE_CHAT)
    }

    /**
     * Speaks a complete AI response inside the active voice session (interrupting previous speech).
     */
    fun speakCompleteResponse(
        fullText: String,
        expectedSessionId: String? = null
    ): Int {
        val cleaned = SentenceChunker.sanitizeForSpeech(fullText)
        if (cleaned.isEmpty()) return 0

        val chunks = SentenceChunker.chunk(cleaned)
        if (chunks.isEmpty()) return 0

        val cfg = synchronized(lock) {
            if (!isSessionValidLocked(expectedSessionId)) return 0
            resetStreamBufferLocked()
            _state.update {
                it.copy(
                    isStreamingReply = false,
                    dispatchedSentenceCount = it.dispatchedSentenceCount + chunks.size,
                    lastCompletedAtMs = nowMs()
                )
            }
            VoiceParams(voiceId, languageTag, speechRate, pitch, styleHint)
        }

        ttsManager.cancelSource(SpeechQueueItem.SOURCE_VOICE_CHAT)
        chunks.forEach { sentence ->
            ttsManager.speak(
                text = sentence,
                sourceTag = SpeechQueueItem.SOURCE_VOICE_CHAT,
                voiceId = cfg.voiceId,
                languageTag = cfg.languageTag,
                speechRate = cfg.speechRate,
                pitch = cfg.pitch,
                styleHint = cfg.styleHint,
                replaceQueue = false
            )
        }
        return chunks.size
    }

    /**
     * Feeds the cumulative assistant text emitted so far during token streaming.
     * Immediately dispatches any newly completed sentences while buffering any incomplete tail.
     */
    fun onAssistantResponseProgress(
        cumulativeRawText: String,
        expectedSessionId: String? = null
    ): List<String> {
        val toSpeak = mutableListOf<String>()
        val cfg: VoiceParams

        synchronized(lock) {
            if (!isSessionValidLocked(expectedSessionId)) return emptyList()
            val sanitized = stripCompletedThinkBlocks(cumulativeRawText)
            if (sanitized.length < streamedPrefixLength) {
                // New turn restarted with shorter text; reset pointer cleanly
                streamedPrefixLength = 0
                pendingTail = ""
            }

            // If we're inside an unclosed <think> block, hold speech until </think> arrives
            if (insideThinkBlock) return emptyList()

            val newDelta = sanitized.substring(streamedPrefixLength)
            streamedPrefixLength = sanitized.length
            if (newDelta.isEmpty()) return emptyList()

            pendingTail += newDelta
            val (completed, remainder) = extractCompletedSentences(pendingTail)
            pendingTail = remainder

            completed.forEach { rawSentence ->
                val clean = SentenceChunker.sanitizeForSpeech(rawSentence)
                if (clean.isNotEmpty()) {
                    toSpeak.add(clean)
                }
            }

            _state.update {
                it.copy(
                    isStreamingReply = true,
                    dispatchedSentenceCount = it.dispatchedSentenceCount + toSpeak.size
                )
            }
            cfg = VoiceParams(voiceId, languageTag, speechRate, pitch, styleHint)
        }

        toSpeak.forEach { sentence ->
            ttsManager.speak(
                text = sentence,
                sourceTag = SpeechQueueItem.SOURCE_VOICE_CHAT,
                voiceId = cfg.voiceId,
                languageTag = cfg.languageTag,
                speechRate = cfg.speechRate,
                pitch = cfg.pitch,
                styleHint = cfg.styleHint,
                replaceQueue = false
            )
        }
        return toSpeak
    }

    /**
     * Flushes any trailing incomplete sentence once the LLM finishes streaming its reply.
     */
    fun onAssistantStreamCompleted(expectedSessionId: String? = null): String? {
        val tailToSpeak: String?
        val cfg: VoiceParams

        synchronized(lock) {
            if (!isSessionValidLocked(expectedSessionId)) return null
            val rawTail = pendingTail
            resetStreamBufferLocked()
            tailToSpeak = SentenceChunker.sanitizeForSpeech(rawTail).takeIf { it.isNotEmpty() }
            _state.update {
                it.copy(
                    isStreamingReply = false,
                    dispatchedSentenceCount = it.dispatchedSentenceCount + if (tailToSpeak != null) 1 else 0,
                    lastCompletedAtMs = nowMs()
                )
            }
            cfg = VoiceParams(voiceId, languageTag, speechRate, pitch, styleHint)
        }

        if (tailToSpeak != null) {
            ttsManager.speak(
                text = tailToSpeak,
                sourceTag = SpeechQueueItem.SOURCE_VOICE_CHAT,
                voiceId = cfg.voiceId,
                languageTag = cfg.languageTag,
                speechRate = cfg.speechRate,
                pitch = cfg.pitch,
                styleHint = cfg.styleHint,
                replaceQueue = false
            )
        }
        return tailToSpeak
    }

    /**
     * Immediately interrupts active speech and drops all queued voice-conversation sentences
     * when the user begins speaking (barge-in).
     */
    fun onUserBargeIn() {
        synchronized(lock) {
            sessionEpoch++
            resetStreamBufferLocked()
            _state.update {
                it.copy(
                    isStreamingReply = false,
                    lastBargeInAtMs = nowMs()
                )
            }
        }
        ttsManager.cancelSource(SpeechQueueItem.SOURCE_VOICE_CHAT)
    }

    fun updateSpeechParams(
        voiceId: String? = this.voiceId,
        languageTag: String? = this.languageTag,
        speechRate: Float = this.speechRate,
        pitch: Float = this.pitch,
        styleHint: String? = this.styleHint
    ) {
        synchronized(lock) {
            this.voiceId = voiceId
            this.languageTag = languageTag
            this.speechRate = speechRate.coerceIn(0.4f, 2.5f)
            this.pitch = pitch.coerceIn(0.5f, 2.0f)
            this.styleHint = styleHint
        }
    }

    private fun isSessionValidLocked(expectedSessionId: String?): Boolean {
        val current = _state.value
        if (!current.isSessionActive) return false
        return expectedSessionId == null || current.sessionId == expectedSessionId
    }

    private fun resetStreamBufferLocked() {
        streamedPrefixLength = 0
        pendingTail = ""
        insideThinkBlock = false
    }

    private fun stripCompletedThinkBlocks(raw: String): String {
        val withoutClosed = THINK_CLOSED_REGEX.replace(raw, " ")
        val openIdx = withoutClosed.indexOf("<think>", ignoreCase = true)
        return if (openIdx >= 0) {
            insideThinkBlock = true
            withoutClosed.substring(0, openIdx)
        } else {
            insideThinkBlock = false
            withoutClosed
        }
    }

    private fun extractCompletedSentences(buffer: String): Pair<List<String>, String> {
        val completed = mutableListOf<String>()
        var start = 0
        var i = 0
        while (i < buffer.length) {
            val ch = buffer[i]
            val isTerminator = ch == '.' || ch == '!' || ch == '?' || ch == '\n'
            if (isTerminator && i + 1 < buffer.length && buffer[i + 1].isWhitespace()) {
                val candidate = buffer.substring(start, i + 1).trim()
                if (candidate.isNotEmpty() && !isTrailingAbbreviationOrDecimal(buffer, i)) {
                    completed.add(candidate)
                    var nextStart = i + 1
                    while (nextStart < buffer.length && buffer[nextStart].isWhitespace()) {
                        nextStart++
                    }
                    start = nextStart
                    i = nextStart
                    continue
                }
            }
            i++
        }
        return completed to buffer.substring(start)
    }

    private fun isTrailingAbbreviationOrDecimal(text: String, periodIndex: Int): Boolean {
        if (text[periodIndex] != '.') return false
        val before = text.substring(0, periodIndex)
        val word = before.takeLastWhile { it.isLetterOrDigit() }.lowercase()
        return word in ABBREVIATIONS
    }

    private data class VoiceParams(
        val voiceId: String?,
        val languageTag: String?,
        val speechRate: Float,
        val pitch: Float,
        val styleHint: String?
    )

    companion object {
        private val THINK_CLOSED_REGEX = Regex("<think>.*?</think>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val ABBREVIATIONS = setOf("mr", "mrs", "ms", "dr", "prof", "st", "sr", "jr", "vs", "etc", "e.g", "i.e")
    }
}
