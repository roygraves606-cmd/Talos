package com.example.speech.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.example.speech.core.AudioData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Playback state emitted by [AudioPlayer].
 */
enum class AudioPlaybackState {
    IDLE,
    PLAYING,
    PAUSED,
    STOPPED
}

/**
 * Low-level PCM output abstraction so [AudioPlayer] uses real [AudioTrack] on Android
 * while remaining deterministically testable in JVM unit tests.
 */
interface AudioOutputSink {
    fun prepare(sampleRateHz: Int, channelCount: Int): Result<Unit>
    fun writePcm16(bytes: ByteArray, offset: Int, length: Int): Int
    fun pause()
    fun resume()
    fun stopAndFlush()
    fun release()
}

/**
 * Production Android [AudioTrack] streaming sink (API 24+, speech usage attributes).
 */
class AndroidAudioTrackSink : AudioOutputSink {
    private val lock = Any()
    private var audioTrack: AudioTrack? = null
    private var currentSampleRateHz: Int = 0
    private var currentChannelCount: Int = 0

    override fun prepare(sampleRateHz: Int, channelCount: Int): Result<Unit> = synchronized(lock) {
        if (sampleRateHz <= 0 || channelCount <= 0) {
            return Result.failure(IllegalArgumentException("Invalid audio format: ${sampleRateHz}Hz, ${channelCount}ch"))
        }
        val existing = audioTrack
        if (existing != null && currentSampleRateHz == sampleRateHz && currentChannelCount == channelCount) {
            runCatching {
                if (existing.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    existing.play()
                }
            }
            return Result.success(Unit)
        }
        releaseLocked()

        val channelMask = if (channelCount == 1) {
            AudioFormat.CHANNEL_OUT_MONO
        } else {
            AudioFormat.CHANNEL_OUT_STEREO
        }
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRateHz,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            return Result.failure(IllegalStateException("AudioTrack does not support ${sampleRateHz}Hz / ${channelCount}ch."))
        }
        val bufferBytes = (minBuf * 2).coerceAtLeast(4096)

        return runCatching {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRateHz)
                        .setChannelMask(channelMask)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                throw IllegalStateException("AudioTrack failed to initialize (${sampleRateHz}Hz).")
            }
            track.play()
            audioTrack = track
            currentSampleRateHz = sampleRateHz
            currentChannelCount = channelCount
        }
    }

    override fun writePcm16(bytes: ByteArray, offset: Int, length: Int): Int {
        val track = synchronized(lock) { audioTrack } ?: return -1
        return runCatching {
            track.write(bytes, offset, length, AudioTrack.WRITE_BLOCKING)
        }.getOrDefault(-1)
    }

    override fun pause() {
        synchronized(lock) {
            runCatching { audioTrack?.pause() }
        }
    }

    override fun resume() {
        synchronized(lock) {
            runCatching { audioTrack?.play() }
        }
    }

    override fun stopAndFlush() {
        synchronized(lock) {
            audioTrack?.let { track ->
                runCatching {
                    track.pause()
                    track.flush()
                    track.stop()
                }
            }
        }
    }

    override fun release() {
        synchronized(lock) {
            releaseLocked()
        }
    }

    private fun releaseLocked() {
        audioTrack?.let { track ->
            runCatching {
                track.stop()
                track.release()
            }
        }
        audioTrack = null
        currentSampleRateHz = 0
        currentChannelCount = 0
    }
}

/**
 * Streaming/buffered PCM audio player with pause/resume/stop, volume control,
 * and automatic [AudioFocusManager] ducking/loss/gain handling.
 */
class AudioPlayer(
    context: Context,
    private val sink: AudioOutputSink = AndroidAudioTrackSink(),
    private val focusManagerFactory: (Context, AudioFocusCallbacks) -> AudioFocusManager = ::AudioFocusManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val _playbackState = MutableStateFlow(AudioPlaybackState.IDLE)
    val playbackState: StateFlow<AudioPlaybackState> = _playbackState.asStateFlow()

    @Volatile
    private var userVolume: Float = 1.0f

    @Volatile
    private var focusMultiplier: Float = 1.0f

    private val isPaused = AtomicBoolean(false)
    private val pausedByFocus = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)

    val focusManager: AudioFocusManager = focusManagerFactory(
        context.applicationContext,
        object : AudioFocusCallbacks {
            override fun onDuckFactorChanged(multiplier: Float) {
                focusMultiplier = multiplier.coerceIn(0f, 1f)
            }

            override fun onTransientPause() {
                if (_playbackState.value == AudioPlaybackState.PLAYING) {
                    pausedByFocus.set(true)
                    pause()
                }
            }

            override fun onFocusRegained() {
                if (pausedByFocus.compareAndSet(true, false)) {
                    resume()
                }
            }

            override fun onPermanentLoss() {
                stop()
            }
        }
    )

    fun setVolume(volume: Float) {
        userVolume = volume.coerceIn(0f, 1f)
    }

    fun getVolume(): Float = userVolume

    /**
     * Streams a single [AudioData] chunk to the output sink on [Dispatchers.IO].
     * Respects pause/resume, stop preemption, software volume, and focus ducking.
     */
    suspend fun playChunk(audio: AudioData): Result<Unit> = withContext(ioDispatcher) {
        if (audio.isEmpty) return@withContext Result.success(Unit)
        stopRequested.set(false)
        pausedByFocus.set(false)

        if (!focusManager.requestFocus()) {
            return@withContext Result.failure(
                IllegalStateException("Unable to acquire Android audio focus for TTS playback.")
            )
        }

        val pcmBytes = audio.toPcm16Bytes()
        val prep = sink.prepare(audio.sampleRateHz, audio.channelCount)
        if (prep.isFailure) {
            focusManager.abandonFocus()
            _playbackState.value = AudioPlaybackState.IDLE
            return@withContext prep
        }

        if (isPaused.get()) {
            _playbackState.value = AudioPlaybackState.PAUSED
            sink.pause()
        } else {
            _playbackState.value = AudioPlaybackState.PLAYING
            sink.resume()
        }

        try {
            var offset = 0
            while (offset < pcmBytes.size) {
                currentCoroutineContext().ensureActive()
                if (stopRequested.get()) {
                    return@withContext Result.success(Unit)
                }
                while (isPaused.get()) {
                    currentCoroutineContext().ensureActive()
                    if (stopRequested.get()) {
                        return@withContext Result.success(Unit)
                    }
                    delay(40L)
                }
                val chunkLen = (pcmBytes.size - offset).coerceAtMost(STREAM_SLICE_BYTES)
                val gain = (userVolume * focusMultiplier).coerceIn(0f, 1f)
                val slice = if (gain < 0.999f) {
                    scalePcm16(pcmBytes, offset, chunkLen, gain)
                } else {
                    pcmBytes.copyOfRange(offset, offset + chunkLen)
                }
                val written = sink.writePcm16(slice, 0, slice.size)
                if (written < 0) {
                    return@withContext Result.failure(
                        IllegalStateException("AudioTrack write failed (error code $written).")
                    )
                }
                offset += chunkLen
            }
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            if (stopRequested.get()) {
                _playbackState.value = AudioPlaybackState.STOPPED
                focusManager.abandonFocus()
            } else if (audio.isFinalChunk) {
                _playbackState.value = AudioPlaybackState.IDLE
                focusManager.abandonFocus()
            }
        }
    }

    fun pause() {
        if (_playbackState.value == AudioPlaybackState.PLAYING || !isPaused.get()) {
            isPaused.set(true)
            sink.pause()
            if (_playbackState.value == AudioPlaybackState.PLAYING) {
                _playbackState.value = AudioPlaybackState.PAUSED
            }
        }
    }

    fun resume() {
        if (isPaused.compareAndSet(true, false)) {
            pausedByFocus.set(false)
            sink.resume()
            if (_playbackState.value == AudioPlaybackState.PAUSED) {
                _playbackState.value = AudioPlaybackState.PLAYING
            }
        }
    }

    fun markStreamFinished() {
        if (!stopRequested.get() && !isPaused.get()) {
            focusManager.abandonFocus()
            _playbackState.value = AudioPlaybackState.IDLE
        }
    }

    fun stop() {
        stopRequested.set(true)
        isPaused.set(false)
        pausedByFocus.set(false)
        sink.stopAndFlush()
        focusManager.abandonFocus()
        _playbackState.value = AudioPlaybackState.STOPPED
    }

    fun release() {
        stopRequested.set(true)
        isPaused.set(false)
        pausedByFocus.set(false)
        sink.release()
        focusManager.abandonFocus()
        _playbackState.value = AudioPlaybackState.IDLE
    }

    private fun scalePcm16(src: ByteArray, offset: Int, length: Int, gain: Float): ByteArray {
        val alignedLen = length and 1.inv()
        val out = ByteArray(alignedLen)
        val inBuf = ByteBuffer.wrap(src, offset, alignedLen).order(ByteOrder.LITTLE_ENDIAN)
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        val sampleCount = alignedLen / 2
        repeat(sampleCount) {
            val s = inBuf.short.toInt()
            val scaled = (s * gain).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            outBuf.putShort(scaled.toShort())
        }
        return out
    }

    companion object {
        // ~4096 bytes per write (~46–92 ms of mono 16-bit PCM) keeps pause/stop/ducking responsive
        const val STREAM_SLICE_BYTES = 4096
    }
}
