package com.example.speech

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.example.speech.core.TtsCapabilities
import com.example.speech.core.TtsManagerState
import com.example.speech.core.TtsProviderState
import com.example.speech.core.TtsRuntimeKind
import com.example.speech.models.TTSModelCatalog
import com.example.speech.models.TTSModelMetadata
import com.example.speech.models.TtsCompatibilityStatus
import com.example.speech.models.TtsMetadataFormatter
import com.example.speech.models.TtsMetadataVerificationStatus
import com.example.speech.models.TtsModelCategory
import com.example.speech.models.TtsModelInstallState
import com.example.speech.ui.VoiceStoreScreen
import com.example.ui.theme.LocalMindTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VoiceStoreUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `catalog never fabricates sizes, voice counts, ram, or licenses for discovery categories`() {
        val entries = TTSModelCatalog.initialEntries()
        val discovery = entries.filter { it.verificationStatus == TtsMetadataVerificationStatus.UNVERIFIED_DISCOVERY }
        assertEquals(4, discovery.size)
        discovery.forEach { model ->
            assertNull("Expected null verifiedSizeBytes for ${model.displayName}", model.verifiedSizeBytes)
            assertNull("Expected null estimatedRamBytes for ${model.displayName}", model.estimatedRamBytes)
            assertNull("Expected null voiceCount for ${model.displayName}", model.voiceCount)
            assertNull("Expected null license for ${model.displayName}", model.license)
            assertEquals(TtsCompatibilityStatus.UNKNOWN, model.compatibilityStatus)
        }

        assertEquals("Not inspected", TtsMetadataFormatter.formatSizeOrUnknown(null, isBuiltIn = false))
        assertEquals("Built-in (0 B)", TtsMetadataFormatter.formatSizeOrUnknown(0L, isBuiltIn = true))
        assertEquals("Unverified", TtsMetadataFormatter.formatVoiceCountOrUnknown(null))
        assertEquals("TBD", TtsMetadataFormatter.formatRamOrUnknown(null))
        assertEquals("Unverified", TtsMetadataFormatter.formatLicenseOrUnknown(null))
    }

    @Test
    fun `android system entry mirrors live ready state accurately`() {
        val readyEntries = TTSModelCatalog.initialEntries(
            androidProviderState = TtsProviderState.Ready(
                loadedModelLabel = "Android System TTS (3 offline)",
                offlineReady = true,
                voiceCount = 3
            ),
            androidCapabilities = TtsCapabilities(
                supportsOfflineSynthesis = true,
                supportedLanguages = listOf("en-US", "en-GB")
            ),
            activeProviderId = TTSModelCatalog.ID_ANDROID_SYSTEM
        )
        val system = readyEntries.first()
        assertEquals(TtsModelInstallState.ACTIVE, system.installState)
        assertEquals(TtsCompatibilityStatus.COMPATIBLE, system.compatibilityStatus)
        assertEquals(3, system.voiceCount)
        assertEquals(listOf("en-US", "en-GB"), system.languages)
    }

    @Test
    fun `voice store renders honest unverified cards, filters, progress bar, and real system callbacks`() {
        var checkClicks = 0
        var previewClicks = 0
        var errorDismissed = false
        var errorMsg by mutableStateOf<String?>("Offline voice check failed.")

        val downloadingMockStateCard = TTSModelMetadata(
            id = "hf_sample_downloading",
            repoId = "org/sample-tts",
            displayName = "Sample Verified Pack",
            category = TtsModelCategory.KOKORO,
            runtimeKind = TtsRuntimeKind.ONNX_RUNTIME,
            description = "Inspecting verified download progress UI contract.",
            verificationStatus = TtsMetadataVerificationStatus.HF_VERIFIED,
            installState = TtsModelInstallState.DOWNLOADING,
            compatibilityStatus = TtsCompatibilityStatus.COMPATIBLE,
            verifiedSizeBytes = 10_485_760L,
            estimatedRamBytes = 128_000_000L,
            voiceCount = 2,
            license = "Apache-2.0",
            qualityBadge = "24 kHz",
            downloadProgress = 0.45f
        )

        val models = TTSModelCatalog.initialEntries(
            androidProviderState = TtsProviderState.Ready("Android System TTS (2 offline)", offlineReady = true, voiceCount = 2),
            androidCapabilities = TtsCapabilities(supportsOfflineSynthesis = true, supportedLanguages = listOf("en-US")),
            activeProviderId = TTSModelCatalog.ID_ANDROID_SYSTEM
        ) + downloadingMockStateCard

        composeRule.setContent {
            LocalMindTheme(darkTheme = true) {
                VoiceStoreScreen(
                    models = models,
                    ttsState = TtsManagerState(
                        activeProviderId = TTSModelCatalog.ID_ANDROID_SYSTEM,
                        activeProviderName = "Android System Voices",
                        providerState = TtsProviderState.Ready("Ready", offlineReady = true, voiceCount = 2),
                        lastError = errorMsg
                    ),
                    onCheckAndActivateAndroidTts = { checkClicks++ },
                    onPreviewAndroidTts = { previewClicks++ },
                    onDismissError = {
                        errorDismissed = true
                        errorMsg = null
                    }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("voice_store_screen").assertExists()
        composeRule.onNodeWithTag("voice_store_filter_all").assertIsSelected()

        // Error banner dismisses cleanly
        composeRule.onNodeWithTag("voice_store_error_banner").assertExists()
        composeRule.onNodeWithTag("voice_store_dismiss_error_btn").performClick()
        composeRule.waitForIdle()
        assertTrue(errorDismissed)
        assertEquals(0, composeRule.onAllNodesWithTag("voice_store_error_banner").fetchSemanticsNodes().size)

        // Android Voices real action buttons work (scroll into Robolectric viewport first)
        composeRule.onNode(androidx.compose.ui.test.hasScrollToNodeAction())
            .performScrollToNode(hasTestTag("tts_check_android_btn"))
        composeRule.onNodeWithTag("tts_check_android_btn").performClick()
        composeRule.onNodeWithTag("tts_test_android_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, checkClicks)
        assertEquals(1, previewClicks)

        // Discovery filter shows unverified categories honestly and opens detail dialog with no fake download button
        composeRule.onNodeWithTag("voice_store_filter_discovery").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(androidx.compose.ui.test.hasScrollToNodeAction())
            .performScrollToNode(hasTestTag("tts_model_card_${TTSModelCatalog.ID_KOKORO}"))
        composeRule.onNodeWithTag("tts_model_card_${TTSModelCatalog.ID_KOKORO}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Hugging Face", substring = true).assertExists()
        composeRule.onNodeWithText("Close").performClick()

        // All filter shows the downloading card with percentage progress
        composeRule.onNode(androidx.compose.ui.test.hasScrollToNodeAction())
            .performScrollToNode(hasTestTag("voice_store_filter_all"))
        composeRule.onNodeWithTag("voice_store_filter_all").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(androidx.compose.ui.test.hasScrollToNodeAction())
            .performScrollToNode(hasTestTag("tts_model_card_hf_sample_downloading"))
        composeRule.onNodeWithTag("tts_model_card_hf_sample_downloading").assertExists()
        composeRule.onNodeWithText("Downloading · 45%", useUnmergedTree = true).assertExists()
    }
}
