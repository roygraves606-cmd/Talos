package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.character.RoleplayCharacterDraft
import com.example.data.local.RoleplayCharacterEntity
import com.example.inference.InferenceRuntimeState
import com.example.speech.core.TtsManagerState
import com.example.speech.core.VoiceConversationTtsState
import com.example.speech.ui.SpeakModeScreen
import com.example.ui.CharacterStudioUiState
import com.example.ui.ChatUiState
import com.example.ui.screens.AiChatScreen
import com.example.ui.screens.CharactersScreen
import com.example.ui.theme.LocalMindTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SpeakModeAndCharacterCallTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `CharactersScreen renders Call button on cards and invokes onCallCharacter`() {
        val sampleChar = RoleplayCharacterEntity(
            id = 42L,
            displayName = "Aria",
            realName = "Aria",
            gender = "Female",
            rating = "Safe",
            introduction = "Calm orbital navigator.",
            description = "Helpful guide.",
            personality = "Warm and steady.",
            scenario = "On the bridge.",
            firstMessage = "Hello!",
            systemPrompt = "Stay in character as Aria.",
            createdAtMs = 1L,
            updatedAtMs = 1L
        )
        var calledCharId: Long? = null

        composeRule.setContent {
            LocalMindTheme {
                CharactersScreen(
                    characters = listOf(sampleChar),
                    studioState = CharacterStudioUiState(),
                    downloadedModels = emptyList(),
                    inferenceState = InferenceRuntimeState(),
                    onOpenNewStudio = {},
                    onEditCharacter = {},
                    onDeleteCharacter = {},
                    onStartRoleplayChat = {},
                    onCallCharacter = { calledCharId = it.id },
                    onCloseStudio = {},
                    onSetStep = {},
                    onUpdateDraft = {},
                    onClearDraft = {},
                    onSaveCharacter = {},
                    onOpenGenerateModal = {},
                    onDismissGenerateModal = {},
                    onAutoGenerateWithAi = { _, _, _, _ -> },
                    onPickMedia = { _, _ -> },
                    onPickGalleryMedia = {},
                    onRemoveGalleryImage = {},
                    onImportLorebook = {},
                    onImportCharacterPng = {},
                    onConfirmImportCharacterPng = {},
                    onDismissImportCharacterPng = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("call_character_btn_42").assertIsDisplayed().performClick()
        assertEquals(42L, calledCharId)
    }

    @Test
    fun `AiChatScreen shows Live Speak Mode triggers and invokes callback`() {
        var speakClicks = 0

        composeRule.setContent {
            LocalMindTheme {
                AiChatScreen(
                    chatState = ChatUiState(),
                    conversations = emptyList(),
                    messages = emptyList(),
                    downloadedModels = emptyList(),
                    inferenceState = InferenceRuntimeState(),
                    onNewConversation = {},
                    onSelectConversation = {},
                    onLoadModel = { _, _ -> },
                    onUpdateSettings = { _, _, _, _, _ -> },
                    onSendMessage = {},
                    onStopGeneration = {},
                    onDismissError = {},
                    onGoToModels = {},
                    onOpenSpeakMode = { speakClicks++ }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("chat_speak_mode_pill").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("chat_speak_mode_btn").assertIsDisplayed().performClick()
        assertEquals(2, speakClicks)
    }

    @Test
    fun `SpeakModeScreen renders zero visual transcript and handles character call controls cleanly`() {
        val draft = RoleplayCharacterDraft(
            id = 7L,
            displayName = "Nova",
            realName = "Nova",
            gender = "Female",
            introduction = "Space explorer",
            description = "Curious",
            personality = "Friendly",
            scenario = "Orbit",
            firstMessage = "Signal online.",
            systemPrompt = "You are Nova."
        )
        var ended = false

        composeRule.setContent {
            LocalMindTheme {
                SpeakModeScreen(
                    characterId = 7L,
                    activeCharacter = draft,
                    inferenceState = InferenceRuntimeState(isReady = true),
                    downloadedModels = emptyList(),
                    ttsState = TtsManagerState(),
                    voiceConversationState = VoiceConversationTtsState(),
                    speechLanguageTag = "en-US",
                    preferOfflineSpeech = false,
                    activeTtsModelName = "Android Voices",
                    onPrepareCallBackend = { draft },
                    onPrepareTtsVoiceSession = { Result.success("vc_test") },
                    onSubmitVoiceTurn = { _, _, _, _ -> },
                    onVoiceStreamProgress = { _, _ -> },
                    onVoiceStreamComplete = {},
                    onVoiceBargeIn = {},
                    onStopGeneration = {},
                    onEndVoiceSession = {},
                    onOpenTtsModelPicker = {},
                    onOpenSpeechSettings = {},
                    onGoToModels = {},
                    onClose = { ended = true }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("character_call_screen").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("Nova").fetchSemanticsNodes().isNotEmpty())
        composeRule.onNodeWithTag("speak_mode_controls_dock").assertIsDisplayed()
        composeRule.onNodeWithTag("speak_mode_pause_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("speak_mode_mic_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("speak_mode_end_btn").assertIsDisplayed()
        // Never renders character's chat transcript or message box
        assertEquals(0, composeRule.onAllNodesWithText("Signal online.").fetchSemanticsNodes().size)

        composeRule.onNodeWithTag("speak_mode_end_btn").performClick()
        assertTrue(ended)
    }
}
