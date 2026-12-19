package com.example.speech

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.data.local.ChatMessageEntity
import com.example.inference.InferenceRuntimeState
import com.example.speech.audio.AudioPlaybackState
import com.example.speech.core.SpeechQueueItem
import com.example.speech.core.TtsManagerState
import com.example.speech.ui.ChatTtsButtonAction
import com.example.speech.ui.ChatTtsPlaybackState
import com.example.speech.ui.resolveChatTtsButtonAction
import com.example.ui.ChatUiState
import com.example.ui.screens.AiChatScreen
import com.example.ui.theme.LocalMindTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TtsPhase6ChatHooksTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `ChatTtsPlaybackState isolates chat source from preview playback`() {
        val previewState = ChatTtsPlaybackState.fromManagerState(
            managerState = TtsManagerState(
                activeSourceTag = SpeechQueueItem.SOURCE_PREVIEW,
                activeMessageId = 10L,
                playbackState = AudioPlaybackState.PLAYING
            ),
            autoSpeakEnabled = false
        )
        assertFalse(previewState.isChatPlaybackActive)
        assertNull(previewState.activeMessageId)
        assertFalse(previewState.isMessageActive(10L))

        val chatState = ChatTtsPlaybackState.fromManagerState(
            managerState = TtsManagerState(
                activeSourceTag = SpeechQueueItem.SOURCE_CHAT,
                activeMessageId = 42L,
                playbackState = AudioPlaybackState.PLAYING
            ),
            autoSpeakEnabled = true
        )
        assertTrue(chatState.isChatPlaybackActive)
        assertTrue(chatState.isMessageSpeaking(42L))
        assertEquals(ChatTtsButtonAction.PAUSE, resolveChatTtsButtonAction(chatState, 42L))
        assertEquals(ChatTtsButtonAction.SPEAK_MESSAGE, resolveChatTtsButtonAction(chatState, 99L))

        val paused = chatState.copy(isSpeaking = false, isPaused = true)
        assertEquals(ChatTtsButtonAction.RESUME, resolveChatTtsButtonAction(paused, 42L))
    }

    @Test
    fun `AiChatScreen per-message controls preempt cleanly without mutating displayed text`() {
        var spokenId: Long? = null
        var spokenText: String? = null
        var toggleCount = 0
        var stopCount = 0
        var autoSpokenId: Long? = null
        var ttsState by mutableStateOf(
            ChatTtsPlaybackState(
                activeMessageId = 1L,
                isSpeaking = true,
                isPaused = false,
                autoSpeakEnabled = false,
                isChatPlaybackActive = true
            )
        )

        val msg1 = ChatMessageEntity(
            id = 1L,
            conversationId = 10L,
            role = "assistant",
            content = "First **bold** reply."
        )
        val msg2 = ChatMessageEntity(
            id = 2L,
            conversationId = 10L,
            role = "assistant",
            content = "Second reply text."
        )

        composeRule.setContent {
            LocalMindTheme(darkTheme = true) {
                AiChatScreen(
                    chatState = ChatUiState(activeConversationId = 10L),
                    conversations = emptyList(),
                    messages = listOf(msg1, msg2),
                    downloadedModels = emptyList(),
                    inferenceState = InferenceRuntimeState(isGenerating = false),
                    onNewConversation = {},
                    onSelectConversation = {},
                    onLoadModel = { _, _ -> },
                    onUpdateSettings = { _, _, _, _, _ -> },
                    onSendMessage = {},
                    onStopGeneration = {},
                    onDismissError = {},
                    onGoToModels = {},
                    chatTtsState = ttsState,
                    onSpeakMessage = { id, text ->
                        spokenId = id
                        spokenText = text
                        ttsState = ttsState.copy(activeMessageId = id, isSpeaking = true, isPaused = false)
                    },
                    onTogglePauseResumeSpeech = { toggleCount++ },
                    onStopSpeech = { stopCount++ },
                    onAutoSpeakReplyCompleted = { id, _ -> autoSpokenId = id }
                )
            }
        }

        composeRule.waitForIdle()
        // Displayed text is untouched
        composeRule.onNodeWithText("First **bold** reply.").assertExists()
        composeRule.onNodeWithText("Second reply text.").assertExists()
        // Auto speak off -> not fired
        assertNull(autoSpokenId)

        // Message 1 is speaking -> tapping toggles pause and Stop button is visible
        composeRule.onNodeWithTag("tts_msg_play_pause_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("tts_msg_stop_1").performScrollTo().performClick()
        assertEquals(1, toggleCount)
        assertEquals(1, stopCount)

        // Tapping Speak on Message 2 preempts Message 1 cleanly
        composeRule.onNodeWithTag("tts_msg_play_pause_2").performClick()
        composeRule.waitForIdle()
        assertEquals(2L, spokenId)
        assertEquals("Second reply text.", spokenText)
    }

    @Test
    fun `AiChatScreen exposes TTS model picker, Auto-Speak toggle, AI Speech shortcut, and composer voice button`() {
        var autoSpeakToggles = 0
        var modelPickerClicks = 0
        var speechSettingsClicks = 0
        var voiceStoreClicks = 0

        composeRule.setContent {
            LocalMindTheme(darkTheme = true) {
                AiChatScreen(
                    chatState = ChatUiState(activeConversationId = 10L),
                    conversations = emptyList(),
                    messages = emptyList(),
                    downloadedModels = emptyList(),
                    inferenceState = InferenceRuntimeState(isGenerating = false),
                    onNewConversation = {},
                    onSelectConversation = {},
                    onLoadModel = { _, _ -> },
                    onUpdateSettings = { _, _, _, _, _ -> },
                    onSendMessage = {},
                    onStopGeneration = {},
                    onDismissError = {},
                    onGoToModels = {},
                    chatTtsState = ChatTtsPlaybackState(autoSpeakEnabled = false),
                    activeTtsModelName = "Android System Voices",
                    onToggleAutoSpeak = { autoSpeakToggles++ },
                    onOpenTtsModelPicker = { modelPickerClicks++ },
                    onOpenSpeechSettings = { speechSettingsClicks++ },
                    onOpenVoiceStore = { voiceStoreClicks++ }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tts_chat_quick_bar").assertExists()
        composeRule.onNodeWithTag("chat_tts_model_pill").performClick()
        composeRule.onNodeWithTag("chat_auto_speak_toggle").performClick()
        composeRule.onNodeWithTag("chat_speech_settings_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(1, modelPickerClicks)
        assertEquals(1, autoSpeakToggles)
        assertEquals(1, speechSettingsClicks)

        // Composer voice button opens Voice & AI Speech dialog with real TTS actions
        composeRule.onNodeWithTag("chat_composer_voice_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_voice_menu_dialog").assertExists()
        composeRule.onNodeWithTag("voice_menu_voice_store_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, voiceStoreClicks)
    }
}
