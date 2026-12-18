package com.example.speech

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasScrollToNodeAction
import com.example.speech.core.TtsCapabilities
import com.example.speech.core.TtsInitConfig
import com.example.speech.core.TtsManagerState
import com.example.speech.core.TtsRuntimeKind
import com.example.speech.core.TtsVoiceDescriptor
import com.example.speech.models.TTSModelMetadata
import com.example.speech.models.TtsCompatibilityStatus
import com.example.speech.models.TtsMetadataVerificationStatus
import com.example.speech.models.TtsModelCategory
import com.example.speech.models.TtsModelInstallState
import com.example.speech.providers.OnnxModelConfigParser
import com.example.speech.providers.SherpaOnnxTtsProvider
import com.example.speech.ui.ModelDetailsScreen
import com.example.speech.ui.VoiceSelectorScreen
import com.example.speech.voices.VoiceMetadata
import com.example.ui.theme.LocalMindTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TtsPhase5AdaptersAndUiTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `OnnxModelConfigParser extracts real sample rate, speakers, and phoneme map`() {
        val dir = tempFolder.newFolder("piper_sample")
        File(dir, "en_US-sample.onnx").writeBytes(byteArrayOf(1, 2, 3, 4))
        File(dir, "en_US-sample.onnx.json").writeText(
            """
            {
              "audio": { "sample_rate": 22050 },
              "language": { "code": "en-US" },
              "phoneme_type": "text",
              "inference": { "noise_scale": 0.5, "length_scale": 1.1, "noise_w": 0.7 },
              "num_speakers": 2,
              "speaker_id_map": { "alice": 0, "bob": 1 },
              "phoneme_id_map": { "^": [1], "_": [0], "$": [2], "h": [10], "i": [11] }
            }
            """.trimIndent()
        )

        val parsed = OnnxModelConfigParser.parseDirectory(dir)
        assertEquals(22050, parsed.sampleRateHz)
        assertEquals("en-US", parsed.languageTag)
        assertEquals(2, parsed.numSpeakers)
        assertEquals(listOf("alice", "bob"), parsed.speakers.map { it.displayName })
        assertTrue(parsed.supportsDirectCharPhonemes)
        assertEquals(0.5f, parsed.noiseScale, 0.001f)
        assertEquals(1.1f, parsed.lengthScale, 0.001f)

        val ids = OnnxModelConfigParser.encodeTextToIds("hi", parsed.phonemeIdMap)
        assertArrayEquals(longArrayOf(1, 0, 10, 0, 11, 0, 2), ids)
        assertNull(OnnxModelConfigParser.encodeTextToIds("zzz", parsed.phonemeIdMap))
    }

    @Test
    fun `OnnxModelConfigParser discovers voice pack bin files without fabricating sample rate`() {
        val dir = tempFolder.newFolder("kokoro_sample")
        val voicesDir = File(dir, "voices").apply { mkdirs() }
        File(dir, "model.onnx").writeBytes(byteArrayOf(1, 2, 3))
        File(voicesDir, "af_heart.bin").writeBytes(byteArrayOf(4, 5))
        File(voicesDir, "am_adam.bin").writeBytes(byteArrayOf(6, 7))

        val parsed = OnnxModelConfigParser.parseDirectory(dir)
        assertNull(parsed.sampleRateHz)
        assertEquals(listOf("af_heart", "am_adam"), parsed.speakers.map { it.id })
        assertFalse(parsed.hasPhonemeIdMap)
    }

    @Test
    fun `SherpaOnnxTtsProvider reports missing AAR and required pack files honestly`() = runTest {
        val dir = tempFolder.newFolder("sherpa_incomplete")
        val provider = SherpaOnnxTtsProvider(
            id = "hf_test_sherpa",
            displayName = "Test Sherpa",
            modelDirectoryPath = dir.absolutePath,
            nativeClassChecker = { false }
        )

        val result = provider.initialize(TtsInitConfig(modelDirectoryPath = dir.absolutePath))
        assertTrue(result.isFailure)
        val msg = result.exceptionOrNull()?.message.orEmpty()
        assertTrue(msg.contains("not bundled", ignoreCase = true))
        assertTrue(msg.contains("tokens.txt", ignoreCase = true))
        assertFalse(provider.capabilities.supportsOfflineSynthesis)
    }

    @Test
    fun `VoiceMetadata derives region code from locale tag`() {
        val voice = VoiceMetadata.fromDescriptor(
            modelId = "android_system_tts",
            descriptor = TtsVoiceDescriptor(
                id = "en-gb-x-gba-local",
                displayName = "en-gb-x-gba-local",
                languageTag = "en-GB",
                requiresNetwork = false
            )
        )
        assertEquals("GB", voice.accentOrRegion)
        assertTrue(voice.isOfflineReady)
    }

    @Test
    fun `ModelDetailsScreen renders verified metadata, capabilities, and confirm remove dialog`() {
        var removedId: String? = null
        var verifiedId: String? = null
        var openedVoicesId: String? = null

        val model = TTSModelMetadata(
            id = "hf_org_sample",
            repoId = "org/sample-tts",
            displayName = "Sample ONNX TTS",
            category = TtsModelCategory.PHONON,
            runtimeKind = TtsRuntimeKind.ONNX_RUNTIME,
            description = "Real inspected ONNX TTS package.",
            verificationStatus = TtsMetadataVerificationStatus.HF_VERIFIED,
            installState = TtsModelInstallState.INSTALLED_READY,
            compatibilityStatus = TtsCompatibilityStatus.CAUTION,
            verifiedSizeBytes = 25_000_000L,
            license = "Apache-2.0",
            sha256Verified = true,
            capabilities = TtsCapabilities(
                supportsOfflineSynthesis = true,
                supportsSpeechRate = true,
                supportsNativeEmotion = false
            )
        )

        composeRule.setContent {
            LocalMindTheme(darkTheme = true) {
                ModelDetailsScreen(
                    model = model,
                    voices = emptyList(),
                    selectedVoiceId = null,
                    ttsState = TtsManagerState(),
                    onVerifySha256 = { verifiedId = it },
                    onOpenVoiceSelector = { openedVoicesId = it },
                    onUninstallModel = { removedId = it }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tts_model_details_screen").assertExists()
        composeRule.onNodeWithTag("tts_details_verify_btn").performClick()
        composeRule.onNodeWithTag("tts_details_voices_btn").performClick()
        composeRule.onNodeWithTag("tts_details_remove_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tts_confirm_remove_btn").performClick()
        composeRule.waitForIdle()

        assertEquals("hf_org_sample", verifiedId)
        assertEquals("hf_org_sample", openedVoicesId)
        assertEquals("hf_org_sample", removedId)
    }

    @Test
    fun `VoiceSelectorScreen filters by language, selects voice, and triggers preview`() {
        var selected: VoiceMetadata? = null
        var previewed: VoiceMetadata? = null
        val voices = listOf(
            VoiceMetadata("v1", "m1", "Alice US", "en-US", "US", isOfflineReady = true),
            VoiceMetadata("v2", "m1", "Claire GB", "en-GB", "GB", isOfflineReady = true)
        )

        composeRule.setContent {
            LocalMindTheme(darkTheme = true) {
                VoiceSelectorScreen(
                    modelName = "Test Engine",
                    voices = voices,
                    selectedVoiceId = "v1",
                    canPreviewOffline = true,
                    isSpeaking = false,
                    onSelectVoice = { selected = it },
                    onPreviewVoice = { previewed = it }
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tts_voice_lang_en-GB").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("tts_voice_row_v2"))
        composeRule.onNodeWithText("Claire GB").performClick()
        composeRule.onNodeWithTag("tts_voice_preview_v2").performClick()
        composeRule.waitForIdle()

        assertEquals("v2", selected?.id)
        assertEquals("v2", previewed?.id)
    }
}
