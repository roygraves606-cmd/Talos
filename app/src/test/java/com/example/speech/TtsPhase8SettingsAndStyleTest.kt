package com.example.speech

import android.content.Context
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.speech.core.TtsCapabilities
import com.example.speech.settings.SpeechPreferences
import com.example.speech.settings.SpeechPreferencesRepository
import com.example.speech.settings.SpeechStyle
import com.example.speech.ui.SpeechSettingsScreen
import com.example.speech.voices.SpeechStyleProcessor
import com.example.speech.voices.StyleProcessingMode
import com.example.ui.theme.LocalMindTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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
class TtsPhase8SettingsAndStyleTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `SpeechStyleProcessor never fakes native emotion and labels fallback honestly`() {
        val prefs = SpeechPreferences(
            speechRate = 1.0f,
            pitch = 1.0f,
            speechStyle = SpeechStyle.EXCITED,
            slangPreprocessingEnabled = true
        )

        val fallback = SpeechStyleProcessor.process(
            rawText = "tbh that is awesome! btw check it out rn.",
            preferences = prefs,
            capabilities = TtsCapabilities(supportsPitch = true, supportsNativeEmotion = false)
        )
        assertEquals(StyleProcessingMode.TEXT_PROSODY_FALLBACK, fallback.mode)
        assertNull(fallback.nativeStyleHint)
        assertTrue(fallback.textForSpeech.contains("to be honest"))
        assertTrue(fallback.textForSpeech.contains("by the way"))
        assertTrue(fallback.textForSpeech.contains("right now"))
        assertTrue(fallback.effectiveRate > 1.0f)
        assertTrue(fallback.effectivePitch > 1.0f)
        assertTrue(fallback.modeExplanation.contains("fallback", ignoreCase = true))

        val native = SpeechStyleProcessor.process(
            rawText = "Hello there!",
            preferences = prefs,
            capabilities = TtsCapabilities(supportsPitch = false, supportsNativeEmotion = true)
        )
        assertEquals(StyleProcessingMode.NATIVE, native.mode)
        assertEquals("excited", native.nativeStyleHint)
        assertEquals(1.0f, native.effectivePitch, 0.001f)
    }

    @Test
    fun `SpeechStyleProcessor respects readEntireResponse false without mutating input`() {
        val longText = "First clear sentence about local AI. " + "More detail follows here. ".repeat(15)
        val processed = SpeechStyleProcessor.process(
            rawText = longText,
            preferences = SpeechPreferences(readEntireResponse = false),
            capabilities = TtsCapabilities()
        )
        assertTrue(processed.textForSpeech.length <= SpeechPreferences.MAX_PREVIEW_SENTENCE_CHARS)
        assertTrue(longText.length > 300)
    }

    @Test
    fun `SpeechPreferencesRepository persists isolated settings and resets cleanly`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = SpeechPreferencesRepository(context)
        repo.resetToDefaults()

        repo.updateSelectedModel("android_system_tts")
        repo.updateSelectedVoice("en-US-voice-1")
        repo.updateSpeechRate(1.35f)
        repo.updatePitch(0.85f)
        repo.updateVolume(0.7f)
        repo.updateAutoSpeak(true)
        repo.updateSlangPreprocessing(true)
        repo.updateSpeechStyle(SpeechStyle.PROFESSIONAL)

        val saved = repo.preferencesFlow.first()
        assertEquals("android_system_tts", saved.selectedModelId)
        assertEquals("en-US-voice-1", saved.selectedVoiceId)
        assertEquals(1.35f, saved.speechRate, 0.001f)
        assertEquals(0.85f, saved.pitch, 0.001f)
        assertEquals(0.7f, saved.volume, 0.001f)
        assertTrue(saved.autoSpeak)
        assertTrue(saved.slangPreprocessingEnabled)
        assertEquals(SpeechStyle.PROFESSIONAL, saved.speechStyle)

        repo.resetToDefaults()
        val reset = repo.preferencesFlow.first()
        assertFalse(reset.autoSpeak)
        assertEquals(SpeechStyle.NORMAL, reset.speechStyle)
        assertEquals(1.0f, reset.speechRate, 0.001f)
    }

    @Test
    fun `SpeechSettingsScreen displays honest fallback badge and gates pitch slider on engine capability`() {
        var pickedStyle: SpeechStyle? = null
        var autoSpeakVal: Boolean? = null
        var resetClicked = false

        composeRule.setContent {
            LocalMindTheme(darkTheme = true) {
                SpeechSettingsScreen(
                    preferences = SpeechPreferences(speechStyle = SpeechStyle.FRIENDLY),
                    activeModelName = "Android Voices",
                    activeVoiceName = "Default",
                    capabilities = TtsCapabilities(supportsPitch = false, supportsNativeEmotion = false),
                    isSpeaking = false,
                    onSpeechStyleChange = { pickedStyle = it },
                    onAutoSpeakChange = { autoSpeakVal = it },
                    onResetDefaults = { resetClicked = true }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("speech_settings_screen").assertExists()

        // Scroll to pitch row and verify honest unsupported label
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("speech_settings_pitch_slider"))
        composeRule.onNodeWithText("Not supported by engine").assertExists()

        // Scroll to style card and verify fallback badge + selection callback
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("speech_settings_style_mode_badge"))
        composeRule.onNodeWithText("Text / Prosody Fallback (No Native Emotion)").assertExists()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("speech_style_serious"))
        composeRule.onNodeWithTag("speech_style_serious").performClick()
        assertEquals(SpeechStyle.SERIOUS, pickedStyle)

        // Auto Speak switch & Reset button
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("speech_settings_auto_speak_switch"))
        composeRule.onNodeWithTag("speech_settings_auto_speak_switch").performClick()
        assertEquals(true, autoSpeakVal)

        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("speech_settings_reset_btn"))
        composeRule.onNodeWithTag("speech_settings_reset_btn").performClick()
        assertTrue(resetClicked)
    }

    @Test
    fun `SpeechSettingsScreen surfaces runtime errors and TtsModelPickerDialog selects only built-in or installed packs`() {
        var dismissed = false
        var pickedModelId: String? = null
        val models = com.example.speech.models.TTSModelCatalog.initialEntries() +
            com.example.speech.models.TTSModelMetadata(
                id = "hf_test_kokoro",
                repoId = "onnx-community/kokoro-test",
                displayName = "Kokoro Test Installed",
                category = com.example.speech.models.TtsModelCategory.KOKORO,
                runtimeKind = com.example.speech.core.TtsRuntimeKind.ONNX_RUNTIME,
                description = "Installed test model.",
                verificationStatus = com.example.speech.models.TtsMetadataVerificationStatus.HF_VERIFIED,
                installState = com.example.speech.models.TtsModelInstallState.INSTALLED_READY,
                compatibilityStatus = com.example.speech.models.TtsCompatibilityStatus.COMPATIBLE,
                verifiedSizeBytes = 12_000_000L,
                voiceCount = 4,
                sha256Verified = true
            )

        composeRule.setContent {
            LocalMindTheme(darkTheme = true) {
                SpeechSettingsScreen(
                    preferences = SpeechPreferences(),
                    activeModelName = "Android System Voices",
                    activeVoiceName = "Default",
                    capabilities = TtsCapabilities(),
                    isSpeaking = false,
                    errorMessage = "Audio preview engine unavailable.",
                    onDismissError = { dismissed = true }
                )
                com.example.speech.ui.TtsModelPickerDialog(
                    models = models,
                    activeModelId = com.example.speech.models.TTSModelCatalog.ID_ANDROID_SYSTEM,
                    onSelectModel = { pickedModelId = it.id },
                    onDismiss = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tts_model_picker_dialog").assertExists()
        composeRule.onNodeWithTag("tts_picker_item_hf_test_kokoro").performClick()
        composeRule.waitForIdle()
        assertEquals("hf_test_kokoro", pickedModelId)

        // Unverified discovery entries must not appear in the active picker
        assertEquals(
            0,
            composeRule.onAllNodes(hasTestTag("tts_picker_item_${com.example.speech.models.TTSModelCatalog.ID_KOKORO}"))
                .fetchSemanticsNodes().size
        )

        composeRule.onNodeWithTag("speech_settings_error_banner").assertExists()
        composeRule.onNodeWithTag("speech_settings_dismiss_error_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(dismissed)
    }
}
