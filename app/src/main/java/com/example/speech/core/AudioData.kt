package com.example.speech.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Raw linear PCM encoding formats supported by the offline TTS playback pipeline.
 */
enum class AudioEncoding(val bytesPerSample: Int) {
    PCM_16BIT(2),
    PCM_FLOAT_32(4)
}

/**
 * Immutable audio buffer emitted by a [TTSProvider] for buffered or chunked playback.
 * Never mutates or assumes a fixed sample rate across providers.
 */
data class AudioData(
    val bytes: ByteArray,
    val sampleRateHz: Int,
    val channelCount: Int = 1,
    val encoding: AudioEncoding = AudioEncoding.PCM_16BIT,
    val durationMs: Long = computeDurationMs(bytes.size, sampleRateHz, channelCount, encoding),
    val chunkIndex: Int = 0,
    val isFinalChunk: Boolean = true,
    val mimeType: String = "audio/pcm"
) {
    val frameCount: Int
        get() {
            val frameBytes = channelCount.coerceAtLeast(1) * encoding.bytesPerSample
            return if (frameBytes > 0) bytes.size / frameBytes else 0
        }

    val isEmpty: Boolean
        get() = bytes.isEmpty() || sampleRateHz <= 0 || channelCount <= 0

    /**
     * Converts this buffer to signed little-endian 16-bit PCM bytes for [android.media.AudioTrack].
     */
    fun toPcm16Bytes(): ByteArray {
        return when (encoding) {
            AudioEncoding.PCM_16BIT -> bytes
            AudioEncoding.PCM_FLOAT_32 -> {
                val sampleCount = bytes.size / 4
                val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val out = ByteArray(sampleCount * 2)
                val output = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
                repeat(sampleCount) {
                    val sample = input.float.coerceIn(-1f, 1f)
                    val s16 = (sample * Short.MAX_VALUE).roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    output.putShort(s16.toShort())
                }
                out
            }
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioData) return false
        return bytes.contentEquals(other.bytes) &&
            sampleRateHz == other.sampleRateHz &&
            channelCount == other.channelCount &&
            encoding == other.encoding &&
            durationMs == other.durationMs &&
            chunkIndex == other.chunkIndex &&
            isFinalChunk == other.isFinalChunk &&
            mimeType == other.mimeType
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + sampleRateHz
        result = 31 * result + channelCount
        result = 31 * result + encoding.hashCode()
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + chunkIndex
        result = 31 * result + isFinalChunk.hashCode()
        result = 31 * result + mimeType.hashCode()
        return result
    }

    companion object {
        fun computeDurationMs(
            byteCount: Int,
            sampleRateHz: Int,
            channelCount: Int,
            encoding: AudioEncoding
        ): Long {
            val frameBytes = channelCount.coerceAtLeast(1) * encoding.bytesPerSample
            if (byteCount <= 0 || sampleRateHz <= 0 || frameBytes <= 0) return 0L
            val frames = byteCount.toLong() / frameBytes.toLong()
            return (frames * 1000L) / sampleRateHz.toLong()
        }

        /**
         * Wraps normalized mono/multi-channel float32 samples (`-1f..1f`) into [AudioData].
         */
        fun fromFloatSamples(
            samples: FloatArray,
            sampleRateHz: Int,
            channelCount: Int = 1,
            chunkIndex: Int = 0,
            isFinalChunk: Boolean = true
        ): AudioData {
            val out = ByteArray(samples.size * 2)
            val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) {
                val clamped = s.coerceIn(-1f, 1f)
                val s16 = (clamped * Short.MAX_VALUE).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                buf.putShort(s16.toShort())
            }
            return AudioData(
                bytes = out,
                sampleRateHz = sampleRateHz,
                channelCount = channelCount,
                encoding = AudioEncoding.PCM_16BIT,
                chunkIndex = chunkIndex,
                isFinalChunk = isFinalChunk
            )
        }

        /**
         * Parses a standard RIFF/WAVE PCM file (16-bit integer or 32-bit IEEE float) into [AudioData].
         * Walks sub-chunks safely so optional LIST/JUNK/fact chunks do not corrupt audio offsets.
         */
        fun parseWavFile(
            file: File,
            chunkIndex: Int = 0,
            isFinalChunk: Boolean = true
        ): Result<AudioData> {
            if (!file.exists() || !file.isFile) {
                return Result.failure(IllegalArgumentException("WAV file does not exist: ${file.name}"))
            }
            return runCatching { parseWavBytes(file.readBytes(), chunkIndex, isFinalChunk).getOrThrow() }
        }

        fun parseWavBytes(
            wavBytes: ByteArray,
            chunkIndex: Int = 0,
            isFinalChunk: Boolean = true
        ): Result<AudioData> {
            if (wavBytes.size < 44) {
                return Result.failure(IllegalArgumentException("WAV payload is too short (${wavBytes.size} bytes)."))
            }
            val riff = String(wavBytes, 0, 4, Charsets.US_ASCII)
            val wave = String(wavBytes, 8, 4, Charsets.US_ASCII)
            if (riff != "RIFF" || wave != "WAVE") {
                return Result.failure(IllegalArgumentException("Invalid WAV header (expected RIFF/WAVE)."))
            }

            val buf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
            var audioFormat = -1
            var channelCount = 0
            var sampleRateHz = 0
            var bitsPerSample = 0
            var dataOffset = -1
            var dataSize = 0

            var offset = 12
            while (offset + 8 <= wavBytes.size) {
                val chunkId = String(wavBytes, offset, 4, Charsets.US_ASCII)
                val chunkLen = buf.getInt(offset + 4)
                val payloadStart = offset + 8
                if (chunkLen < 0 || payloadStart > wavBytes.size) break
                val safeLen = chunkLen.coerceAtMost(wavBytes.size - payloadStart)

                when (chunkId) {
                    "fmt " -> if (safeLen >= 16) {
                        audioFormat = buf.getShort(payloadStart).toInt() and 0xFFFF
                        channelCount = buf.getShort(payloadStart + 2).toInt() and 0xFFFF
                        sampleRateHz = buf.getInt(payloadStart + 4)
                        bitsPerSample = buf.getShort(payloadStart + 14).toInt() and 0xFFFF
                    }

                    "data" -> {
                        dataOffset = payloadStart
                        dataSize = safeLen
                    }
                }
                // RIFF chunks are word-aligned (padded to even byte boundary)
                val padded = safeLen + (safeLen and 1)
                offset = payloadStart + padded
            }

            if (dataOffset < 0 || dataSize <= 0) {
                return Result.failure(IllegalArgumentException("WAV file contains no audio data chunk."))
            }
            if (sampleRateHz <= 0 || channelCount <= 0) {
                return Result.failure(IllegalArgumentException("Invalid WAV sample rate ($sampleRateHz) or channels ($channelCount)."))
            }

            val encoding = when {
                audioFormat == 1 && bitsPerSample == 16 -> AudioEncoding.PCM_16BIT
                audioFormat == 3 && bitsPerSample == 32 -> AudioEncoding.PCM_FLOAT_32
                else -> return Result.failure(
                    IllegalArgumentException("Unsupported WAV encoding (format=$audioFormat, bits=$bitsPerSample).")
                )
            }

            val pcm = wavBytes.copyOfRange(dataOffset, dataOffset + dataSize)
            return Result.success(
                AudioData(
                    bytes = pcm,
                    sampleRateHz = sampleRateHz,
                    channelCount = channelCount,
                    encoding = encoding,
                    chunkIndex = chunkIndex,
                    isFinalChunk = isFinalChunk
                )
            )
        }
    }
}
