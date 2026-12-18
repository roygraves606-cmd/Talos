package com.example.speech

import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import com.example.hardware.DeviceHardwareDetector
import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.InferenceBackendCapability
import com.example.hardware.ThermalCondition
import com.example.speech.audio.AudioFocusCallbacks
import com.example.speech.audio.AudioFocusManager
import com.example.speech.audio.AudioFocusState
import com.example.speech.audio.AudioOutputSink
import com.example.speech.audio.AudioPlaybackState
import com.example.speech.audio.AudioPlayer
import com.example.speech.core.AudioData
import com.example.speech.core.AudioEncoding
import com.example.speech.core.SentenceChunker
import com.example.speech.core.SpeechQueue
import com.example.speech.core.SpeechQueueItem
import com.example.speech.core.TTSManager
import com.example.speech.core.TTSProvider
import com.example.speech.core.TtsCapabilities
import com.example.speech.core.TtsInitConfig
import com.example.speech.core.TtsProviderState
import com.example.speech.core.TtsRuntimeKind
import com.example.speech.core.TtsSynthesisRequest
import com.example.speech.core.TtsVoiceDescriptor
import com.example.speech.providers.AndroidTextToSpeechProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TtsCoreAndAudioTest {

    private fun fakeSnapshot(
        availRamBytes: Long = 4L * 1024L * 1024L * 1024L,
        thermal: ThermalCondition = ThermalCondition.NONE,
        pCores: Int = 6
    ): DeviceHardwareSnapshot = DeviceHardwareSnapshot(
        manufacturer = "Test",
        model = "Device",
        deviceName = "Test Device",
        androidVersion = "16",
        apiLevel = 36,
        cpuArchitecture = "arm64-v8a",
        supportedAbis = listOf("arm64-v8a"),
        cpuCores = 8,
        totalPhysicalRamBytes = 8L * 1024L * 1024L * 1024L,
        availablePhysicalRamBytes = availRamBytes,
        appRamUsedBytes = 250L * 1024L * 1024L,
        totalStorageBytes = 128L * 1024L * 1024L * 1024L,
        freeStorageBytes = 64L * 1024L * 1024L * 1024L,
        downloadedModelsStorageBytes = 0L,
        gpuRenderer = "TestGPU",
        gpuVendor = "TestVendor",
        hasVulkanSupport = true,
        vulkanHardwareLevel = 1,
        hasOpenClHint = false,
        supportedBackends = listOf(InferenceBackendCapability.CPU),
        thermalStatus = thermal,
        batteryLevelPercent = 90,
        isCharging = false,
        batteryTemperatureC = 32f,
        isLowMemorySystemFlag = false,
        performanceCoreCount = pCores
    )

    private fun buildPcm16Wav(sampleRateHz: Int, samples: ShortArray, includeJunkChunk: Boolean = false): ByteArray {
        val pcmBytes = ByteArray(samples.size * 2)
        val pcmBuf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { pcmBuf.putShort(it) }

        val out = ByteArrayOutputStream()
        fun writeAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun writeIntLE(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun writeShortLE(v: Short) = out.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v).array())

        val junkSize = if (includeJunkChunk) 12 else 0 // "JUNK" + len(4) + 4 bytes
        val totalDataChunkSize = 36 + junkSize + pcmBytes.size

        writeAscii("RIFF")
        writeIntLE(totalDataChunkSize)
        writeAscii("WAVE")
        writeAscii("fmt ")
        writeIntLE(16)
        writeShortLE(1) // PCM
        writeShortLE(1) // mono
        writeIntLE(sampleRateHz)
        writeIntLE(sampleRateHz * 2)
        writeShortLE(2)
        writeShortLE(16)
        if (includeJunkChunk) {
            writeAscii("JUNK")
            writeIntLE(4)
            out.write(byteArrayOf(0, 1, 2, 3))
        }
        writeAscii("data")
        writeIntLE(pcmBytes.size)
        out.write(pcmBytes)
        return out.toByteArray()
    }

    @Test
    fun `audio data parses valid wav with extra chunks, converts float32, and rejects corrupt headers`() {
        val samples = ShortArray(1600) { idx -> (idx % 1000).toShort() }
        val wav = buildPcm16Wav(sampleRateHz = 16000, samples = samples, includeJunkChunk = true)
        val parsed = AudioData.parseWavBytes(wav, chunkIndex = 2, isFinalChunk = false)
        assertTrue(parsed.isSuccess)
        val audio = parsed.getOrThrow()
        assertEquals(16000, audio.sampleRateHz)
        assertEquals(1, audio.channelCount)
        assertEquals(AudioEncoding.PCM_16BIT, audio.encoding)
        assertEquals(1600, audio.frameCount)
        assertEquals(100L, audio.durationMs)
        assertEquals(2, audio.chunkIndex)
        assertFalse(audio.isFinalChunk)

        val floatAudio = AudioData.fromFloatSamples(floatArrayOf(0f, 1f, -1f, 0.5f), sampleRateHz = 22050)
        assertEquals(8, floatAudio.bytes.size)
        assertEquals(4, floatAudio.frameCount)

        val bad = AudioData.parseWavBytes("NOT_A_WAV_FILE_AT_ALL_1234567890_1234567890_123456".toByteArray())
        assertTrue(bad.isFailure)
    }

    @Test
    fun `sentence chunker preserves abbreviations and decimals and strips think blocks without mutating input`() {
        val original = """
            <think>Internal reasoning about math.</think>
            Dr. Smith measured 3.14 seconds! Then e.g. he noted a second result.
            ```kotlin
            val x = 1
            ```
            Final line? Yes.
        """.trimIndent()

        val chunks = SentenceChunker.chunk(original, maxChunkChars = 120)
        assertTrue(chunks.isNotEmpty())
        assertFalse(chunks.any { it.contains("Internal reasoning") })
        assertTrue(chunks.any { it.contains("Dr. Smith measured 3.14 seconds!") })
        assertTrue(chunks.any { it.contains("e.g.") })
        assertTrue(chunks.any { it.contains("Final line?") })
        assertTrue(original.contains("<think>")) // original UI text untouched

        val longText = List(12) { "word$it builds a very long clause with details," }.joinToString(" ")
        val split = SentenceChunker.chunk(longText, maxChunkChars = 80)
        assertTrue(split.size > 1)
        assertTrue(split.all { it.length <= 85 })
    }

    @Test
    fun `speech queue supports FIFO, preemption replaceAll, and source or message cancellation`() {
        val q = SpeechQueue()
        q.enqueue(SpeechQueueItem(utteranceId = "u1", text = "First.", sourceTag = "chat", messageId = 10L))
        q.enqueue(SpeechQueueItem(utteranceId = "u2", text = "Second.", sourceTag = "voice_chat", messageId = 20L))
        q.enqueue(SpeechQueueItem(utteranceId = "u3", text = "Third.", sourceTag = "chat", messageId = 30L))
        assertEquals(3, q.size())

        val first = q.pollNext()
        assertEquals("u1", first?.utteranceId)
        assertTrue(q.cancelByMessageId(10L))
        assertFalse(q.cancelByMessageId(999L))
        assertTrue(q.snapshot.value.pendingCount == 2)

        assertFalse(q.cancelBySource("chat"))
        assertEquals(1, q.size())

        q.replaceAll(SpeechQueueItem(utteranceId = "u4", text = "Urgent.", sourceTag = "voice_chat"))
        assertEquals(1, q.size())
        assertEquals("u4", q.pollNext()?.utteranceId)
        q.clear()
        assertEquals(0, q.size())
    }

    @Test
    fun `audio focus manager drives ducking, transient pause, regain, and permanent loss`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var lastDuck = 1f
        var paused = 0
        var resumed = 0
        var stopped = 0

        val mgr = AudioFocusManager(
            context,
            object : AudioFocusCallbacks {
                override fun onDuckFactorChanged(multiplier: Float) { lastDuck = multiplier }
                override fun onTransientPause() { paused++ }
                override fun onFocusRegained() { resumed++ }
                override fun onPermanentLoss() { stopped++ }
            }
        )

        mgr.handleFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(AudioFocusState.DUCKED, mgr.state.value)
        assertEquals(0.2f, lastDuck, 0.001f)

        mgr.handleFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(AudioFocusState.HELD, mgr.state.value)
        assertEquals(1.0f, lastDuck, 0.001f)
        assertEquals(0, resumed) // wasn't paused

        mgr.handleFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(AudioFocusState.PAUSED_TRANSIENT, mgr.state.value)
        assertEquals(1, paused)

        mgr.handleFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(1, resumed)

        mgr.handleFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(AudioFocusState.LOST, mgr.state.value)
        assertEquals(1, stopped)
    }

    @Test
    fun `tts manager enforces single heavy provider, RAM check, thread policy, OOM safety, and playback dispatch`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val writtenBytes = AtomicInteger(0)

        val fakeSink = object : AudioOutputSink {
            override fun prepare(sampleRateHz: Int, channelCount: Int) = Result.success(Unit)
            override fun writePcm16(bytes: ByteArray, offset: Int, length: Int): Int {
                writtenBytes.addAndGet(length)
                return length
            }
            override fun pause() = Unit
            override fun resume() = Unit
            override fun stopAndFlush() = Unit
            override fun release() = Unit
        }

        val player = AudioPlayer(context, sink = fakeSink, ioDispatcher = dispatcher)
        var currentHw = fakeSnapshot(availRamBytes = 4L * 1024 * 1024 * 1024, thermal = ThermalCondition.NONE, pCores = 6)
        val detector = object : DeviceHardwareDetector(context) {
            override fun collectSnapshot(modelsDirectory: File?): DeviceHardwareSnapshot = currentHw
        }

        val manager = TTSManager(detector, player, workerDispatcher = dispatcher)

        // Thread policy sanity checks
        assertEquals(3, TTSManager.computeRecommendedCpuThreads(fakeSnapshot(thermal = ThermalCondition.NONE, pCores = 6)))
        assertEquals(2, TTSManager.computeRecommendedCpuThreads(fakeSnapshot(thermal = ThermalCondition.MODERATE, pCores = 8)))
        assertEquals(1, TTSManager.computeRecommendedCpuThreads(fakeSnapshot(thermal = ThermalCondition.SEVERE, pCores = 8)))

        var releasedA = false
        var initThreadsA = 0
        val providerA = object : TTSProvider {
            override val id = "prov_a"
            override val displayName = "Provider A"
            override val runtimeKind = TtsRuntimeKind.ONNX_RUNTIME
            override val isHeavyNativeModel = true
            override val capabilities = TtsCapabilities(
                supportsOfflineSynthesis = true,
                supportsStreaming = false,
                supportsPitch = false,
                supportsNativeEmotion = false
            )
            private val _s = MutableStateFlow<TtsProviderState>(TtsProviderState.Uninitialized)
            override val state: StateFlow<TtsProviderState> = _s
            override suspend fun initialize(config: TtsInitConfig): Result<Unit> {
                initThreadsA = config.threadCount
                _s.value = TtsProviderState.Ready("A", offlineReady = true, voiceCount = 1)
                return Result.success(Unit)
            }
            override fun generate(request: TtsSynthesisRequest): Flow<AudioData> = flow {
                emit(AudioData(ByteArray(8000), sampleRateHz = 16000, isFinalChunk = request.isFinalChunk))
            }
            override suspend fun getAvailableVoices() = emptyList<TtsVoiceDescriptor>()
            override fun stop() = Unit
            override fun release() { releasedA = true; _s.value = TtsProviderState.Released }
        }

        assertTrue(manager.setProvider(providerA, requiredRamBytes = 200L * 1024 * 1024).isSuccess)
        assertTrue(initThreadsA in 2..4)

        manager.setVolume(0.8f)
        assertEquals(0.8f, manager.state.value.volume, 0.001f)

        val utt = manager.speak("Hello world. Second sentence.", sourceTag = "chat", messageId = 7L)
        assertNotNull(utt)
        advanceUntilIdle()
        assertTrue("Expected PCM bytes written > 0", writtenBytes.get() >= 16000)
        assertEquals(AudioPlaybackState.IDLE, manager.state.value.playbackState)

        // Switching to a second provider MUST release provider A
        val oomProvider = object : TTSProvider {
            override val id = "prov_oom"
            override val displayName = "Heavy OOM Provider"
            override val runtimeKind = TtsRuntimeKind.SHERPA_ONNX
            override val isHeavyNativeModel = true
            override val capabilities = TtsCapabilities()
            private val _s = MutableStateFlow<TtsProviderState>(TtsProviderState.Uninitialized)
            override val state: StateFlow<TtsProviderState> = _s
            override suspend fun initialize(config: TtsInitConfig): Result<Unit> {
                throw OutOfMemoryError("Simulated OOM")
            }
            override fun generate(request: TtsSynthesisRequest): Flow<AudioData> = flow {}
            override suspend fun getAvailableVoices() = emptyList<TtsVoiceDescriptor>()
            override fun stop() = Unit
            override fun release() { _s.value = TtsProviderState.Released }
        }

        val oomRes = manager.setProvider(oomProvider, requiredRamBytes = 100L * 1024 * 1024)
        assertTrue(oomRes.isFailure)
        assertTrue(releasedA)
        assertTrue(manager.state.value.lastError.orEmpty().contains("Out of memory", ignoreCase = true))

        manager.release()
    }

    @Test
    fun `android tts provider reports honest capabilities without claiming unverified offline or emotion support`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = AndroidTextToSpeechProvider(context)
        assertEquals(TtsRuntimeKind.ANDROID_SYSTEM_TTS, provider.runtimeKind)
        assertFalse(provider.isHeavyNativeModel)
        assertFalse(provider.capabilities.supportsOfflineSynthesis)
        assertFalse(provider.capabilities.supportsNativeEmotion)
        assertFalse(provider.capabilities.supportsStreaming)
        assertTrue(provider.capabilities.supportsPitch)
        assertTrue(provider.capabilities.supportsSpeechRate)
        assertEquals(TtsProviderState.Uninitialized, provider.state.value)
        provider.release()
    }
}
