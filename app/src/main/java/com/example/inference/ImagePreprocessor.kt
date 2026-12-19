package com.example.inference

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Result of preprocessing an image for vision-language models.
 * Contains the cached downscaled file (for JNI fds and LiteRT-LM ImageFile),
 * direct ByteBuffer for zero-copy JNI pixel passing, and latency telemetry.
 */
data class PreprocessedImage(
    val originalUri: Uri?,
    val cacheFile: File,
    val contentHash: String,
    val width: Int,
    val height: Int,
    val decodeMs: Long,
    val directByteBuffer: ByteBuffer? = null
)

/**
 * Observable UI state for staged multimodal attachments.
 */
sealed class StagedImageState {
    object Idle : StagedImageState()
    data class Preparing(val status: String = "Preparing image…") : StagedImageState()
    data class Ready(val preprocessed: PreprocessedImage) : StagedImageState()
    data class Error(val error: String) : StagedImageState()
}

/**
 * High-performance image preprocessor for vision-language models (e.g. Gemma 3B VL, MiniCPM-V).
 *
 * Optimizations:
 * 1. Two-pass decode: calculates [BitmapFactory.Options.inSampleSize] power-of-2 reduction to prevent OOM
 *    on 48MP/108MP phone camera shots.
 * 2. Bilinear downscale to max dimension ~448-672 px (default 512 px) matching standard vision encoder patches.
 * 3. Immediately recycles intermediate full-size bitmap to release memory back to Dalvik/ART.
 * 4. Content-hash caching (SHA-256): the same image attached across multiple conversation turns
 *    is retrieved instantly from cache without redundant decoding or JNI re-encoding.
 * 5. Direct native [ByteBuffer] export in RGB format for direct memory passing to native JNI encoders.
 */
object ImagePreprocessor {

    const val DEFAULT_MAX_DIMENSION = 512
    const val MIN_MAX_DIMENSION = 448
    const val MAX_MAX_DIMENSION = 672

    private val memoryCache = ConcurrentHashMap<String, PreprocessedImage>()

    /**
     * Preprocesses an image from a Content URI or File path on [Dispatchers.IO].
     */
    suspend fun preprocess(
        context: Context,
        imageUri: Uri,
        maxDimension: Int = DEFAULT_MAX_DIMENSION
    ): PreprocessedImage = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val targetMax = maxDimension.coerceIn(MIN_MAX_DIMENSION, MAX_MAX_DIMENSION)

        // Step 1: Read raw bytes to calculate SHA-256 content hash
        val rawBytes = readUriBytes(context, imageUri)

        val hash = sha256(rawBytes)
        val cached = memoryCache[hash]
        if (cached != null && cached.cacheFile.exists()) {
            return@withContext cached.copy(decodeMs = System.currentTimeMillis() - startMs)
        }

        val cacheDir = File(context.cacheDir, "vision_cache").apply { mkdirs() }
        val targetFile = File(cacheDir, "img_${hash.take(16)}.jpg")
        if (targetFile.exists() && targetFile.length() > 0) {
            val dimensions = decodeDimensions(targetFile)
            val preprocessed = PreprocessedImage(
                originalUri = imageUri,
                cacheFile = targetFile,
                contentHash = hash,
                width = dimensions.first,
                height = dimensions.second,
                decodeMs = System.currentTimeMillis() - startMs
            )
            memoryCache[hash] = preprocessed
            return@withContext preprocessed
        }

        // Step 2: Decode bounds only to compute optimal inSampleSize
        val boundsOptions = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOptions)
        val origWidth = boundsOptions.outWidth
        val origHeight = boundsOptions.outHeight

        if (origWidth <= 0 || origHeight <= 0) {
            throw IllegalArgumentException("Failed to decode image dimensions from provided URI.")
        }

        // Calculate power-of-two inSampleSize
        var inSampleSize = 1
        val maxSide = maxOf(origWidth, origHeight)
        while ((maxSide / (inSampleSize * 2)) >= targetMax) {
            inSampleSize *= 2
        }

        // Step 3: Decode scaled bitmap
        val decodeOptions = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val sampledBitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOptions)
            ?: throw IllegalStateException("Failed to decode bitmap bytes.")

        // Step 4: Scale accurately to targetMax side while preserving aspect ratio
        val currentMax = maxOf(sampledBitmap.width, sampledBitmap.height)
        val finalBitmap = if (currentMax > targetMax) {
            val scale = targetMax.toFloat() / currentMax.toFloat()
            val targetW = (sampledBitmap.width * scale).toInt().coerceAtLeast(1)
            val targetH = (sampledBitmap.height * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(sampledBitmap, targetW, targetH, true).also {
                if (it !== sampledBitmap) {
                    sampledBitmap.recycle()
                }
            }
        } else {
            sampledBitmap
        }

        // Step 5: Save high-quality compressed JPEG to cache file for JNI openDetachedReadOnlyFd
        FileOutputStream(targetFile).use { fos ->
            finalBitmap.compress(Bitmap.CompressFormat.JPEG, 92, fos)
        }

        // Step 6: Create direct ByteBuffer for JNI pixel pipelines (RGB 3 bytes per pixel)
        val directBuffer = extractRgbDirectByteBuffer(finalBitmap)

        val finalWidth = finalBitmap.width
        val finalHeight = finalBitmap.height
        finalBitmap.recycle()

        val elapsedMs = System.currentTimeMillis() - startMs
        val result = PreprocessedImage(
            originalUri = imageUri,
            cacheFile = targetFile,
            contentHash = hash,
            width = finalWidth,
            height = finalHeight,
            decodeMs = elapsedMs,
            directByteBuffer = directBuffer
        )
        memoryCache[hash] = result
        result
    }

    /**
     * Extracts uncompressed RGB pixels into a direct native [ByteBuffer] for JNI.
     */
    private fun extractRgbDirectByteBuffer(bitmap: Bitmap): ByteBuffer {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val directBuffer = ByteBuffer.allocateDirect(width * height * 3)
        directBuffer.order(ByteOrder.nativeOrder())
        for (pixel in pixels) {
            val r = ((pixel shr 16) and 0xFF).toByte()
            val g = ((pixel shr 8) and 0xFF).toByte()
            val b = (pixel and 0xFF).toByte()
            directBuffer.put(r)
            directBuffer.put(g)
            directBuffer.put(b)
        }
        directBuffer.rewind()
        return directBuffer
    }

    private fun readUriBytes(context: Context, imageUri: Uri): ByteArray {
        if (imageUri.scheme == "file") {
            val path = imageUri.path
            if (!path.isNullOrBlank()) {
                val f = File(path)
                if (f.exists() && f.isFile) {
                    return f.readBytes()
                }
            }
        }
        return context.contentResolver.openInputStream(imageUri)?.use { input ->
            input.readBytes()
        } ?: throw IllegalArgumentException("Cannot open input stream for image: $imageUri")
    }

    /**
     * Copies a preprocessed JPEG into durable `filesDir/chat_images/` so persisted
     * Room message attachments do not disappear when Android cleans `cacheDir`.
     */
    fun persistChatImage(context: Context, preprocessed: PreprocessedImage): File {
        val dir = File(context.filesDir, "chat_images").apply { mkdirs() }
        val dest = File(dir, "img_${preprocessed.contentHash.take(16)}.jpg")
        if (!dest.exists() || dest.length() == 0L) {
            preprocessed.cacheFile.copyTo(dest, overwrite = true)
        }
        return dest
    }

    fun saveBitmapToTempUri(context: Context, bitmap: Bitmap): Uri {
        val dir = File(context.cacheDir, "vision_paste").apply { mkdirs() }
        val out = File(dir, "paste_${System.currentTimeMillis()}.jpg")
        FileOutputStream(out).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 92, fos)
        }
        return Uri.fromFile(out)
    }

    private fun decodeDimensions(file: File): Pair<Int, Int> {
        val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opt)
        return opt.outWidth to opt.outHeight
    }

    private fun sha256(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        val digest = md.digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun clearCache() {
        memoryCache.clear()
    }
}
