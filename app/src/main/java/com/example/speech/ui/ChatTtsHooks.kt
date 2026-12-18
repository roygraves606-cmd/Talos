package com.example.speech.ui

import com.example.speech.core.SpeechQueueItem
import com.example.speech.core.TtsManagerState

/**
 * Minimal read-only projection of TTS playback state passed to AI Chat.
 * Keeps `AiChatScreen` decoupled from `TTSManager`, providers, and LLM engines.
 */
data class ChatTtsPlaybackState(
    val activeMessageId: Long? = null,
    val isSpeaking: Boolean = false,
    val isPaused: Boolean = false,
    val autoSpeakEnabled: Boolean = false,
    val isChatPlaybackActive: Boolean = false
) {
    fun isMessageActive(messageId: Long): Boolean =
        isChatPlaybackActive && activeMessageId == messageId && (isSpeaking || isPaused)

    fun isMessageSpeaking(messageId: Long): Boolean =
        isChatPlaybackActive && activeMessageId == messageId && isSpeaking

    fun isMessagePaused(messageId: Long): Boolean =
        isChatPlaybackActive && activeMessageId == messageId && isPaused

    companion object {
        fun fromManagerState(
            managerState: TtsManagerState,
            autoSpeakEnabled: Boolean
        ): ChatTtsPlaybackState {
            val isChat = managerState.activeSourceTag == SpeechQueueItem.SOURCE_CHAT
            return ChatTtsPlaybackState(
                activeMessageId = if (isChat) managerState.activeMessageId else null,
                isSpeaking = managerState.isSpeaking,
                isPaused = managerState.isPaused,
                autoSpeakEnabled = autoSpeakEnabled,
                isChatPlaybackActive = isChat
            )
        }
    }
}

enum class ChatTtsButtonAction {
    SPEAK_MESSAGE,
    PAUSE,
    RESUME
}

/**
 * Resolves the exact action for a per-message Play/Pause/Resume icon tap:
 * - Same message actively speaking -> Pause
 * - Same message paused -> Resume
 * - Any other message (or idle) -> Preempt queue and Speak this message
 */
fun resolveChatTtsButtonAction(
    state: ChatTtsPlaybackState,
    messageId: Long
): ChatTtsButtonAction = when {
    state.isMessageSpeaking(messageId) -> ChatTtsButtonAction.PAUSE
    state.isMessagePaused(messageId) -> ChatTtsButtonAction.RESUME
    else -> ChatTtsButtonAction.SPEAK_MESSAGE
}
