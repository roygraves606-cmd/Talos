package com.example.huggingface

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.example.R
import com.example.data.local.DownloadHistoryEntity
import com.example.data.local.DownloadedModelEntity
import com.example.data.local.LocalMindDatabase
import com.example.hardware.ModelCompatibilityManager
import com.example.inference.DetectedModelFormat
import com.example.inference.ModelHeaderDetector
import com.example.security.KeystoreCryptoManager
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class ModelDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            doWorkInternal()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            Result.failure()
        }
    }

    private suspend fun doWorkInternal(): Result {
        val downloadId = inputData.getString(KEY_DOWNLOAD_ID) ?: return Result.failure()
        val repoId = inputData.getString(KEY_REPO_ID) ?: return Result.failure()
        val fileName = inputData.getString(KEY_FILE_NAME) ?: return Result.failure()
        val downloadUrl = inputData.getString(KEY_DOWNLOAD_URL) ?: return Result.failure()
        val localPath = inputData.getString(KEY_LOCAL_PATH) ?: return Result.failure()
        val expectedSha256 = inputData.getString(KEY_EXPECTED_SHA256)
        val expectedBytes = inputData.getLong(KEY_EXPECTED_BYTES, 0L)
        val displayName = inputData.getString(KEY_DISPLAY_NAME) ?: repoId
        val architecture = inputData.getString(KEY_ARCHITECTURE) ?: "Transformer"
        val paramBillions = inputData.getDouble(KEY_PARAM_BILLIONS, 0.0)
        val quantization = inputData.getString(KEY_QUANTIZATION) ?: "INT4"
        val license = inputData.getString(KEY_LICENSE) ?: "Unknown"
        val contextLength = inputData.getInt(KEY_CONTEXT_LENGTH, 4096)
        val supportsGpu = inputData.getBoolean(KEY_SUPPORTS_GPU, true)
        val isCompanionFile = inputData.getBoolean(KEY_IS_COMPANION_FILE, false)

        val db = LocalMindDatabase.getInstance(applicationContext)
        val historyDao = db.downloadHistoryDao()
        val modelDao = db.downloadedModelDao()
        val crypto = KeystoreCryptoManager(applicationContext)
        val hfToken = crypto.getSecret(KeystoreCryptoManager.KEY_HF_TOKEN)

        val targetFile = File(localPath)
        val partFile = File("$localPath.part")
        targetFile.parentFile?.mkdirs()

        val notifId = notificationIdFor(downloadId)
        ensureChannel()
        try {
            setForeground(createForegroundInfo(notifId, displayName, 0, "Preparing download..."))
        } catch (_: Throwable) {
            // Continue safely even if OS delays foreground promotion when multiple downloads start
        }

        // Duplicate-file check (only reuse if size matches HF expectedBytes when known and SHA matches)
        if (targetFile.exists() && targetFile.length() > 0L) {
            val sizeOk = expectedBytes <= 0L || targetFile.length() == expectedBytes
            val shaOk = expectedSha256.isNullOrBlank() || verifySha256(targetFile, expectedSha256)
            if (sizeOk && shaOk) {
                if (!isCompanionFile) {
                    modelDao.upsert(
                        DownloadedModelEntity(
                            repoId = repoId,
                            displayName = displayName,
                            architecture = architecture,
                            parameterBillions = paramBillions,
                            quantization = quantization,
                            fileName = fileName,
                            localPath = targetFile.absolutePath,
                            fileSizeBytes = targetFile.length(),
                            sha256Expected = expectedSha256,
                            sha256Verified = !expectedSha256.isNullOrBlank(),
                            license = license,
                            contextLength = contextLength,
                            supportsGpu = supportsGpu,
                            downloadedAtMs = System.currentTimeMillis()
                        )
                    )
                }
                historyDao.upsert(
                    DownloadHistoryEntity(
                        id = downloadId,
                        repoId = repoId,
                        fileName = fileName,
                        downloadUrl = downloadUrl,
                        localPath = targetFile.absolutePath,
                        totalBytes = targetFile.length(),
                        downloadedBytes = targetFile.length(),
                        status = STATUS_COMPLETED,
                        sha256Expected = expectedSha256,
                        workRequestId = id.toString()
                    )
                )
                return Result.success()
            } else {
                targetFile.delete()
            }
        }

        val existingBytes = if (partFile.exists()) partFile.length() else 0L

        // Insufficient storage pre-check
        val availableStorageBytes = runCatching {
            val stat = StatFs((targetFile.parentFile ?: applicationContext.filesDir).absolutePath)
            stat.availableBytes
        }.getOrDefault(Long.MAX_VALUE)
        val remainingNeeded = (expectedBytes - existingBytes).coerceAtLeast(0L) + 128L * 1024L * 1024L
        if (expectedBytes > 0L && availableStorageBytes < remainingNeeded) {
            historyDao.upsert(
                DownloadHistoryEntity(
                    id = downloadId,
                    repoId = repoId,
                    fileName = fileName,
                    downloadUrl = downloadUrl,
                    localPath = localPath,
                    totalBytes = expectedBytes,
                    downloadedBytes = existingBytes,
                    status = STATUS_FAILED,
                    errorMessage = "Insufficient device storage available for remaining ${remainingNeeded / (1024 * 1024)} MB.",
                    sha256Expected = expectedSha256,
                    workRequestId = id.toString()
                )
            )
            return Result.failure(Data.Builder().putString(KEY_ERROR, "Insufficient storage").build())
        }

        val client = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        val reqBuilder = Request.Builder().url(downloadUrl)
        val urlHost = runCatching { URI(downloadUrl).host?.lowercase() }.getOrNull().orEmpty()
        val isHuggingFaceHost = urlHost == "huggingface.co" || urlHost.endsWith(".huggingface.co")
        if (isHuggingFaceHost && !hfToken.isNullOrBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer $hfToken")
        }
        if (existingBytes > 0L) {
            reqBuilder.addHeader("Range", "bytes=$existingBytes-")
        }

        return try {
            var activeResponse = client.newCall(reqBuilder.build()).execute()
            if (activeResponse.code == 401 && !isHuggingFaceHost) {
                val challenge = activeResponse.header("WWW-Authenticate")
                val bearerToken = if (challenge?.contains("Bearer", ignoreCase = true) == true) {
                    OllamaRegistryClient.fetchBearerToken(client, challenge)
                } else null
                if (!bearerToken.isNullOrBlank()) {
                    activeResponse.close()
                    val retryReq = reqBuilder.header("Authorization", "Bearer $bearerToken").build()
                    activeResponse = client.newCall(retryReq).execute()
                }
            }
            activeResponse.use { response ->
                if (!response.isSuccessful && response.code != 206) {
                    val err = if (response.code == 401 || response.code == 403) {
                        if (isHuggingFaceHost) {
                            "Authentication required (HTTP ${response.code}). Add a Hugging Face token in Settings for gated models."
                        } else {
                            "Registry authorization failed (HTTP ${response.code})."
                        }
                    } else {
                        "HTTP ${response.code}: ${response.message}"
                    }
                    historyDao.upsert(
                        DownloadHistoryEntity(
                            id = downloadId,
                            repoId = repoId,
                            fileName = fileName,
                            downloadUrl = downloadUrl,
                            localPath = localPath,
                            totalBytes = expectedBytes,
                            downloadedBytes = existingBytes,
                            status = STATUS_FAILED,
                            errorMessage = err,
                            sha256Expected = expectedSha256,
                            workRequestId = id.toString()
                        )
                    )
                    return Result.failure()
                }

                val isResumed = response.code == 206 && existingBytes > 0L
                val body = response.body ?: return Result.failure()
                val contentLength = body.contentLength()
                val totalBytes = when {
                    isResumed && contentLength > 0L -> existingBytes + contentLength
                    contentLength > 0L -> contentLength
                    else -> expectedBytes
                }

                if (!isResumed && partFile.exists()) {
                    partFile.delete()
                }

                var downloaded = if (isResumed) existingBytes else 0L
                val buffer = ByteArray(64 * 1024)
                var lastProgressUpdate = 0L

                RandomAccessFile(partFile, "rw").use { raf ->
                    if (isResumed) raf.seek(existingBytes) else raf.setLength(0L)
                    body.byteStream().use { input ->
                        while (true) {
                            if (isStopped) {
                                historyDao.upsert(
                                    DownloadHistoryEntity(
                                        id = downloadId,
                                        repoId = repoId,
                                        fileName = fileName,
                                        downloadUrl = downloadUrl,
                                        localPath = localPath,
                                        totalBytes = totalBytes,
                                        downloadedBytes = downloaded,
                                        status = STATUS_PAUSED,
                                        sha256Expected = expectedSha256,
                                        workRequestId = id.toString()
                                    )
                                )
                                return Result.retry()
                            }
                            val read = input.read(buffer)
                            if (read == -1) break
                            raf.write(buffer, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastProgressUpdate > 850L) {
                                lastProgressUpdate = now
                                val pct = if (totalBytes > 0L) ((downloaded * 100L) / totalBytes).toInt() else 0
                                updateNotificationSafely(
                                    notifId,
                                    displayName,
                                    pct,
                                    "${ModelCompatibilityManager.formatBytes(downloaded)} / ${ModelCompatibilityManager.formatModelSizeOrUnknown(totalBytes)}"
                                )
                                historyDao.upsert(
                                    DownloadHistoryEntity(
                                        id = downloadId,
                                        repoId = repoId,
                                        fileName = fileName,
                                        downloadUrl = downloadUrl,
                                        localPath = localPath,
                                        totalBytes = totalBytes,
                                        downloadedBytes = downloaded,
                                        status = STATUS_DOWNLOADING,
                                        sha256Expected = expectedSha256,
                                        workRequestId = id.toString(),
                                        updatedAtMs = now
                                    )
                                )
                            }
                        }
                    }
                }

                if (expectedBytes > 0L && downloaded != expectedBytes) {
                    val mismatchMsg = "Downloaded size ($downloaded bytes) does not match expected size ($expectedBytes bytes)."
                    android.util.Log.e("LocalMindDownload", "$downloadId: $mismatchMsg")
                    val keepForResume = downloaded < expectedBytes
                    if (!keepForResume) {
                        partFile.delete()
                    }
                    historyDao.upsert(
                        DownloadHistoryEntity(
                            id = downloadId,
                            repoId = repoId,
                            fileName = fileName,
                            downloadUrl = downloadUrl,
                            localPath = localPath,
                            totalBytes = expectedBytes,
                            downloadedBytes = if (keepForResume) downloaded else 0L,
                            status = STATUS_FAILED,
                            errorMessage = if (keepForResume) {
                                "$mismatchMsg Tap Resume to finish downloading."
                            } else {
                                "$mismatchMsg Corrupt file removed."
                            },
                            sha256Expected = expectedSha256,
                            workRequestId = id.toString()
                        )
                    )
                    return Result.failure(Data.Builder().putString(KEY_ERROR, mismatchMsg).build())
                }

                // SHA-256 verification when checksum available
                var verified = false
                if (!expectedSha256.isNullOrBlank()) {
                    historyDao.upsert(
                        DownloadHistoryEntity(
                            id = downloadId,
                            repoId = repoId,
                            fileName = fileName,
                            downloadUrl = downloadUrl,
                            localPath = localPath,
                            totalBytes = downloaded,
                            downloadedBytes = downloaded,
                            status = STATUS_VERIFYING,
                            sha256Expected = expectedSha256,
                            workRequestId = id.toString()
                        )
                    )
                    verified = verifySha256(partFile, expectedSha256)
                    if (!verified) {
                        partFile.delete()
                        historyDao.upsert(
                            DownloadHistoryEntity(
                                id = downloadId,
                                repoId = repoId,
                                fileName = fileName,
                                downloadUrl = downloadUrl,
                                localPath = localPath,
                                totalBytes = totalBytes,
                                downloadedBytes = 0L,
                                status = STATUS_FAILED,
                                errorMessage = "SHA-256 checksum mismatch; partial file removed.",
                                sha256Expected = expectedSha256,
                                workRequestId = id.toString()
                            )
                        )
                        return Result.failure()
                    }
                }

                val invalidReason = validateModelArtifact(partFile, fileName)
                if (invalidReason != null) {
                    partFile.delete()
                    historyDao.upsert(
                        DownloadHistoryEntity(
                            id = downloadId,
                            repoId = repoId,
                            fileName = fileName,
                            downloadUrl = downloadUrl,
                            localPath = localPath,
                            totalBytes = totalBytes,
                            downloadedBytes = 0L,
                            status = STATUS_FAILED,
                            errorMessage = invalidReason,
                            sha256Expected = expectedSha256,
                            workRequestId = id.toString()
                        )
                    )
                    return Result.failure()
                }

                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }

                if (!isCompanionFile) {
                    modelDao.upsert(
                        DownloadedModelEntity(
                            repoId = repoId,
                            displayName = displayName,
                            architecture = architecture,
                            parameterBillions = paramBillions,
                            quantization = quantization,
                            fileName = fileName,
                            localPath = targetFile.absolutePath,
                            fileSizeBytes = targetFile.length(),
                            sha256Expected = expectedSha256,
                            sha256Verified = verified,
                            license = license,
                            contextLength = contextLength,
                            supportsGpu = supportsGpu,
                            downloadedAtMs = System.currentTimeMillis()
                        )
                    )
                }

                historyDao.upsert(
                    DownloadHistoryEntity(
                        id = downloadId,
                        repoId = repoId,
                        fileName = fileName,
                        downloadUrl = downloadUrl,
                        localPath = targetFile.absolutePath,
                        totalBytes = targetFile.length(),
                        downloadedBytes = targetFile.length(),
                        status = STATUS_COMPLETED,
                        sha256Expected = expectedSha256,
                        workRequestId = id.toString()
                    )
                )

                Result.success()
            }
        } catch (e: Exception) {
            historyDao.upsert(
                DownloadHistoryEntity(
                    id = downloadId,
                    repoId = repoId,
                    fileName = fileName,
                    downloadUrl = downloadUrl,
                    localPath = localPath,
                    totalBytes = expectedBytes,
                    downloadedBytes = if (partFile.exists()) partFile.length() else 0L,
                    status = if (isStopped) STATUS_PAUSED else STATUS_FAILED,
                    errorMessage = e.message ?: "Download interrupted",
                    sha256Expected = expectedSha256,
                    workRequestId = id.toString()
                )
            )
            if (isStopped) Result.retry() else Result.failure()
        }
    }

    private fun verifySha256(file: File, expectedHex: String): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val r = input.read(buf)
                if (r == -1) break
                digest.update(buf, 0, r)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual.equals(expectedHex.trim(), ignoreCase = true)
    }

    private fun validateModelArtifact(file: File, fileName: String): String? {
        if (!file.exists()) {
            return "Downloaded file is missing."
        }
        val detected = ModelHeaderDetector.detect(file)
        if (detected is DetectedModelFormat.Unsupported) {
            return detected.reason
        }
        if (file.length() < 1024L * 1024L) {
            return "Downloaded model file is too small (${file.length()} bytes) or incomplete."
        }
        if (fileName.endsWith(".gguf", ignoreCase = true) && detected != DetectedModelFormat.Gguf) {
            return "Downloaded file claims to be .gguf but header does not start with GGUF."
        }
        if (fileName.endsWith(".litertlm", ignoreCase = true) && detected != DetectedModelFormat.LiteRtLm) {
            return "Downloaded file claims to be .litertlm but header does not start with LITERTLM."
        }
        return null
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        applicationContext.getString(R.string.notification_channel_downloads),
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
    }

    private fun updateNotificationSafely(notifId: Int, modelName: String, progress: Int, detail: String) {
        runCatching {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.notify(notifId, buildProgressNotification(modelName, progress, detail))
        }
    }

    private fun buildProgressNotification(modelName: String, progress: Int, detail: String) =
        NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading $modelName")
            .setContentText(detail)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress.coerceIn(0, 100), progress == 0)
            .setOngoing(true)
            .build()

    private fun createForegroundInfo(notifId: Int, modelName: String, progress: Int, detail: String): ForegroundInfo {
        val notification = buildProgressNotification(modelName, progress, detail)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    companion object {
        const val CHANNEL_ID = "localmind_downloads"
        const val NOTIF_ID_BASE = 4200

        fun notificationIdFor(downloadId: String): Int {
            return NOTIF_ID_BASE + ((downloadId.hashCode() and 0x7FFFFFFF) % 10000)
        }

        const val KEY_DOWNLOAD_ID = "download_id"
        const val KEY_REPO_ID = "repo_id"
        const val KEY_FILE_NAME = "file_name"
        const val KEY_DOWNLOAD_URL = "download_url"
        const val KEY_LOCAL_PATH = "local_path"
        const val KEY_EXPECTED_SHA256 = "expected_sha256"
        const val KEY_EXPECTED_BYTES = "expected_bytes"
        const val KEY_DISPLAY_NAME = "display_name"
        const val KEY_ARCHITECTURE = "architecture"
        const val KEY_PARAM_BILLIONS = "param_billions"
        const val KEY_QUANTIZATION = "quantization"
        const val KEY_LICENSE = "license"
        const val KEY_CONTEXT_LENGTH = "context_length"
        const val KEY_SUPPORTS_GPU = "supports_gpu"
        const val KEY_IS_COMPANION_FILE = "is_companion_file"
        const val KEY_ERROR = "error"

        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_DOWNLOADING = "DOWNLOADING"
        const val STATUS_PAUSED = "PAUSED"
        const val STATUS_VERIFYING = "VERIFYING"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_CANCELLED = "CANCELLED"
    }
}
