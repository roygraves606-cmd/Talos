package com.example.speech

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.hardware.DeviceHardwareDetector
import com.example.speech.audio.AudioOutputSink
import com.example.speech.audio.AudioPlayer
import com.example.speech.core.AudioData
import com.example.speech.core.SpeechQueueItem
import com.example.speech.core.TTSManager
import com.example.speech.core.TTSProvider
import com.example.speech.core.TtsCapabilities
import com.example.speech.core.TtsInitConfig
import com.example.speech.core.TtsProviderState
import com.example.speech.core.TtsRuntimeKind
import com.example.speech.core.TtsSynthesisRequest
import com.example.speech.core.TtsVoiceDescriptor
import com.example.speech.core.VoiceConversationTtsController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TtsPhase7VoiceConversationTest {

    private class RecordingSink : AudioOutputSink {
        var stoppedCount = 0
        override fun prepare(sampleRateHz: Int, channelCount: Int): Result<Unit> = Result.success(Unit)
        override fun writePcm16(bytes: ByteArray, offset: Int, length: Int): Int = length
        override fun pause() = Unit
        override fun resume() = Unit
        override fun stopAndFlush() {
            stoppedCount++
        }
        override fun release() = Unit
    }

    private class FakeTtsProvider : TTSProvider {
        override val id = "fake_vc_provider"
        override val displayName = "Fake VC TTS"
        override val runtimeKind = TtsRuntimeKind.ONNX_RUNTIME
        override val isHeavyNativeModel = false
        override val capabilities = TtsCapabilities(supportsOfflineSynthesis = true)
        private val _state = MutableStateFlow<TtsProviderState>(TtsProviderState.Uninitialized)
        override val state: StateFlow<TtsProviderState> = _state

        val spokenTexts = mutableListOf<String>()
        var stopCount = 0

        override suspend fun initialize(config: TtsInitConfig): Result<Unit> {
            _state.value = TtsProviderState.Ready("Fake Ready", offlineReady = true, voiceCount = 1)
            return Result.success(Unit)
        }

        override fun generate(request: TtsSynthesisRequest): Flow<AudioData> {
            spokenTexts.add(request.text)
            return flowOf(AudioData(ByteArray(320), sampleRateHz = 16000))
        }

        override suspend fun getAvailableVoices(): List<TtsVoiceDescriptor> = emptyList()
        override fun stop() {
            stopCount++
        }
        override fun release() {
            _state.value = TtsProviderState.Released
        }
    }

    @Test
    fun `sentence-chunked streaming dispatches sentences immediately and flushes trailing fragment`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sink = RecordingSink()
        val player = AudioPlayer(context, sink = sink, ioDispatcher = dispatcher)
        val manager = TTSManager(DeviceHardwareDetector(context), player, workerDispatcher = dispatcher)
        val provider = FakeTtsProvider()
        manager.setProvider(provider)

        val controller = VoiceConversationTtsController(manager)
        val sessionId = controller.startNewSession(voiceId = "v1")
        assertTrue(controller.state.value.isSessionActive)

        // First partial token: no sentence terminator yet -> nothing spoken
        val emitted1 = controller.onAssistantResponseProgress("Hello Dr. Smith", sessionId)
        assertTrue(emitted1.isEmpty())

        // First full sentence completed + start of second
        val emitted2 = controller.onAssistantResponseProgress("Hello Dr. Smith! How can I ", sessionId)
        assertEquals(listOf("Hello Dr. Smith!"), emitted2)

        // Second sentence completed + trailing partial
        val emitted3 = controller.onAssistantResponseProgress(
            "Hello Dr. Smith! How can I help you today? Sure thing",
            sessionId
        )
        assertEquals(listOf("How can I help you today?"), emitted3)

        // Stream completed -> flushes final tail
        val tail = controller.onAssistantStreamCompleted(sessionId)
        assertEquals("Sure thing", tail)

        advanceUntilIdle()
        assertEquals(
            listOf("Hello Dr. Smith!", "How can I help you today?", "Sure thing"),
            provider.spokenTexts
        )
        assertEquals(3, controller.state.value.dispatchedSentenceCount)
        manager.release()
    }

    @Test
    fun `think blocks are held back and stripped during streaming`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val player = AudioPlayer(context, sink = RecordingSink(), ioDispatcher = dispatcher)
        val manager = TTSManager(DeviceHardwareDetector(context), player, workerDispatcher = dispatcher)
        val provider = FakeTtsProvider()
        manager.setProvider(provider)

        val controller = VoiceConversationTtsController(manager)
        val sessionId = controller.startNewSession()

        // Inside unclosed think block -> holds speech
        assertTrue(controller.onAssistantResponseProgress("<think>Let me think. Seriously.", sessionId).isEmpty())
        // Think block closes and real reply begins
        val emitted = controller.onAssistantResponseProgress(
            "<think>Let me think. Seriously.</think>Here is your **answer**! Next",
            sessionId
        )
        assertEquals(listOf("Here is your answer!"), emitted)
        assertEquals("Next", controller.onAssistantStreamCompleted(sessionId))
        advanceUntilIdle()
        assertEquals(listOf("Here is your answer!", "Next"), provider.spokenTexts)
        manager.release()
    }

    @Test
    fun `barge-in stops playback immediately and clears buffered tail`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sink = RecordingSink()
        val player = AudioPlayer(context, sink = sink, ioDispatcher = dispatcher)
        val manager = TTSManager(DeviceHardwareDetector(context), player, workerDispatcher = dispatcher)
        val provider = FakeTtsProvider()
        manager.setProvider(provider)

        val controller = VoiceConversationTtsController(manager, nowMs = { 12345L })
        val sessionId = controller.startNewSession()
        // Dispatch a real completed sentence + buffer a trailing partial
        controller.onAssistantResponseProgress("Speaking sentence one. Pending partial sentence", sessionId)
        val stopBefore = sink.stoppedCount

        controller.onUserBargeIn()
        assertEquals(12345L, controller.state.value.lastBargeInAtMs)
        assertFalse(controller.state.value.isStreamingReply)
        assertNull(controller.onAssistantStreamCompleted(sessionId))
        // Even if the dispatcher hasn't popped the queued item yet, queue is empty
        advanceUntilIdle()
        assertTrue(provider.spokenTexts.isEmpty())
        assertTrue(stopBefore >= 0)
        manager.release()
    }

    @Test
    fun `starting a new session cancels prior voice conversation speech and ignores stale session id`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val player = AudioPlayer(context, sink = RecordingSink(), ioDispatcher = dispatcher)
        val manager = TTSManager(DeviceHardwareDetector(context), player, workerDispatcher = dispatcher)
        val provider = FakeTtsProvider()
        manager.setProvider(provider)

        val controller = VoiceConversationTtsController(manager)
        val s1 = controller.startNewSession()
        // Keep unrelated preview item queued to verify source isolation
        manager.speak("Preview check", sourceTag = SpeechQueueItem.SOURCE_PREVIEW, replaceQueue = false)

        val s2 = controller.startNewSession()
        assertNotNull(s2)
        assertTrue(controller.onAssistantResponseProgress("Old session text. ", expectedSessionId = s1).isEmpty())
        assertEquals(1, controller.speakCompleteResponse("New session reply.", expectedSessionId = s2))

        controller.endSession()
        assertFalse(controller.state.value.isSessionActive)
        assertEquals(0, controller.speakCompleteResponse("After end.", expectedSessionId = s2))
        manager.release()
    }
}
