package com.example.speech.models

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
import com.example.security.KeystoreCryptoManager
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * WorkManager worker that downloads a verified multi-file TTS model pack strictly into
 * application-private storage (`files/tts_models/<safe_id>/`).
 *
 * Supports HTTP Range resume, pause/cancel, `StatFs` storage checks, transient retry,
 * duplicate reuse when existing file size & SHA-256 match, and real SHA-256 verification.
 */
class TtsModelDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            doWorkInternal()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(Data.Builder().putString(KEY_ERROR, t.message ?: "Download failed").build())
        }
    }

    private suspend fun doWorkInternal(): Result {
        val taskId = inputData.getString(KEY_TASK_ID) ?: return Result.failure()
        val db = TtsModelsDatabase.getInstance(applicationContext)
        val taskDao = db.downloadTaskDao()
        val modelDao = db.installedModelDao()
        val task = taskDao.getById(taskId) ?: return Result.failure()

        val manifestFiles = TTSModelVerifier.parseManifestJson(task.manifestJson)
        if (manifestFiles.isEmpty()) {
            markFailed(taskDao, task, "Download manifest is empty.")
            return Result.failure(Data.Builder().putString(KEY_ERROR, "Empty manifest").build())
        }

        val baseModelsDir = File(applicationContext.filesDir, TTSModelVerifier.TTS_MODELS_DIR_NAME).apply { mkdirs() }
        val installDir = runCatching { TTSModelVerifier.installDirFor(baseModelsDir, task.repoId) }.getOrNull()
        if (installDir == null) {
            markFailed(taskDao, task, "Unsafe target directory rejected for ${task.repoId}.")
            return Result.failure()
        }
        installDir.mkdirs()

        val crypto = KeystoreCryptoManager(applicationContext)
        val hfToken = runCatching { crypto.getSecret(KeystoreCryptoManager.KEY_HF_TOKEN) }.getOrNull()

        val notifId = notificationIdFor(taskId)
        ensureChannel()
        runCatching {
            setForeground(createForegroundInfo(notifId, task.displayName, 0, "Preparing voice pack download…"))
        }

        // Check available private storage space before fetching remaining bytes
        val expectedTotal = manifestFiles.sumOf { (it.sizeBytes ?: 0L).coerceAtLeast(0L) }
        val alreadyOnDisk = manifestFiles.sumOf { file ->
            val target = runCatching { TTSModelVerifier.resolveSafeFile(installDir, file.path) }.getOrNull()
            val part = target?.let { File("${it.absolutePath}.part") }
            when {
                target != null && target.isFile -> target.length()
                part != null && part.isFile -> part.length()
                else -> 0L
            }
        }
        val availableBytes = runCatching {
            StatFs(baseModelsDir.absolutePath).availableBytes
        }.getOrDefault(Long.MAX_VALUE)
        val remainingNeeded = (expectedTotal - alreadyOnDisk).coerceAtLeast(0L) + STORAGE_HEADROOM_BYTES
        if (expectedTotal > 0L && availableBytes < remainingNeeded) {
            val msg = "Insufficient storage space. Need ${TtsMetadataFormatter.formatBytes(remainingNeeded)} free."
            markFailed(taskDao, task, msg)
            return Result.failure(Data.Builder().putString(KEY_ERROR, msg).build())
        }

        val client = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        var cumulativeBytes = 0L
        var completedFiles = 0

        for (fileEntry in manifestFiles) {
            if (isStopped) {
                taskDao.upsert(
                    task.copy(
                        downloadedBytes = cumulativeBytes,
                        completedFilesCount = completedFiles,
                        currentFileName = fileEntry.fileName,
                        status = STATUS_PAUSED,
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
                return Result.retry()
            }

            val targetFile = runCatching { TTSModelVerifier.resolveSafeFile(installDir, fileEntry.path) }.getOrNull()
            if (targetFile == null) {
                markFailed(taskDao, task, "Rejected unsafe file path: ${fileEntry.path}")
                return Result.failure()
            }
            targetFile.parentFile?.mkdirs()
            val partFile = File("${targetFile.absolutePath}.part")

            // Skip already-complete & verified files (duplicate prevention)
            if (targetFile.isFile && targetFile.length() > 0L) {
                val sizeOk = fileEntry.sizeBytes == null || fileEntry.sizeBytes <= 0L || targetFile.length() == fileEntry.sizeBytes
                val shaOk = fileEntry.sha256.isNullOrBlank() || TTSModelVerifier.verifyFileSha256(targetFile, fileEntry.sha256)
                if (sizeOk && shaOk) {
                    cumulativeBytes += targetFile.length()
                    completedFiles++
                    continue
                } else {
                    targetFile.delete()
                }
            }

            val fileResult = downloadSingleFile(
                client = client,
                repoId = task.repoId,
                fileEntry = fileEntry,
                targetFile = targetFile,
                partFile = partFile,
                hfToken = hfToken,
                baseDownloaded = cumulativeBytes,
                expectedTotal = expectedTotal.coerceAtLeast(task.totalBytes),
                completedFiles = completedFiles,
                notifId = notifId,
                taskDao = taskDao,
                task = task
            )

            when (fileResult) {
                is FileDownloadOutcome.Success -> {
                    cumulativeBytes += fileResult.bytes
                    completedFiles++
                }
                is FileDownloadOutcome.Paused -> {
                    taskDao.upsert(
                        task.copy(
                            downloadedBytes = cumulativeBytes + fileResult.partialBytes,
                            completedFilesCount = completedFiles,
                            currentFileName = fileEntry.fileName,
                            status = STATUS_PAUSED,
                            updatedAtMs = System.currentTimeMillis()
                        )
                    )
                    return Result.retry()
                }
                is FileDownloadOutcome.RetryableError -> {
                    taskDao.upsert(
                        task.copy(
                            downloadedBytes = cumulativeBytes + fileResult.partialBytes,
                            completedFilesCount = completedFiles,
                            currentFileName = fileEntry.fileName,
                            status = STATUS_PAUSED,
                            errorMessage = fileResult.message,
                            updatedAtMs = System.currentTimeMillis()
                        )
                    )
                    return if (runAttemptCount < MAX_AUTO_RETRIES) Result.retry() else {
                        markFailed(taskDao, task, fileResult.message)
                        Result.failure(Data.Builder().putString(KEY_ERROR, fileResult.message).build())
                    }
                }
                is FileDownloadOutcome.FatalError -> {
                    markFailed(taskDao, task, fileResult.message)
                    return Result.failure(Data.Builder().putString(KEY_ERROR, fileResult.message).build())
                }
            }
        }

        // Verify entire directory before marking installed
        taskDao.upsert(
            task.copy(
                downloadedBytes = cumulativeBytes,
                completedFilesCount = completedFiles,
                status = STATUS_VERIFYING,
                currentFileName = null,
                updatedAtMs = System.currentTimeMillis()
            )
        )

        val verification = TTSModelVerifier.verifyInstalledModel(installDir, manifestFiles)
        if (!verification.isComplete) {
            markFailed(taskDao, task, verification.summary)
            return Result.failure(Data.Builder().putString(KEY_ERROR, verification.summary).build())
        }

        val parsedOnnx = runCatching {
            com.example.speech.providers.OnnxModelConfigParser.parseDirectory(installDir)
        }.getOrNull()

        modelDao.upsert(
            InstalledTtsModelEntity(
                id = task.modelId,
                repoId = task.repoId,
                displayName = task.displayName,
                categoryName = task.categoryName,
                runtimeKindName = task.runtimeKindName,
                installDirPath = installDir.absolutePath,
                totalSizeBytes = verification.verifiedTotalBytes,
                license = task.license,
                languagesCsv = parsedOnnx?.languageTag.orEmpty(),
                accentsCsv = "",
                voiceCount = parsedOnnx?.numSpeakers ?: parsedOnnx?.speakers?.size?.takeIf { it > 0 },
                sha256AllVerified = verification.allChecksumsVerified,
                sha256PartialVerified = verification.anyChecksumVerified,
                manifestJson = task.manifestJson,
                offlineReady = verification.offlineReady,
                installedAtMs = System.currentTimeMillis()
            )
        )

        taskDao.upsert(
            task.copy(
                totalBytes = verification.verifiedTotalBytes,
                downloadedBytes = verification.verifiedTotalBytes,
                completedFilesCount = manifestFiles.size,
                currentFileName = null,
                status = STATUS_COMPLETED,
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis()
            )
        )

        return Result.success()
    }

    private sealed interface FileDownloadOutcome {
        data class Success(val bytes: Long) : FileDownloadOutcome
        data class Paused(val partialBytes: Long) : FileDownloadOutcome
        data class RetryableError(val message: String, val partialBytes: Long) : FileDownloadOutcome
        data class FatalError(val message: String) : FileDownloadOutcome
    }

    private suspend fun downloadSingleFile(
        client: OkHttpClient,
        repoId: String,
        fileEntry: TtsRepoFile,
        targetFile: File,
        partFile: File,
        hfToken: String?,
        baseDownloaded: Long,
        expectedTotal: Long,
        completedFiles: Int,
        notifId: Int,
        taskDao: TtsDownloadTaskDao,
        task: TtsDownloadTaskEntity
    ): FileDownloadOutcome {
        val existingBytes = if (partFile.exists()) partFile.length() else 0L
        val url = buildResolveUrl(repoId, fileEntry.path)
        val reqBuilder = Request.Builder().url(url)
        if (!hfToken.isNullOrBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer $hfToken")
        }
        if (existingBytes > 0L) {
            reqBuilder.addHeader("Range", "bytes=$existingBytes-")
        }

        return try {
            client.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful && response.code != 206) {
                    return when (response.code) {
                        401, 403 -> FileDownloadOutcome.FatalError(
                            "Authorization failed (HTTP ${response.code}). Check Hugging Face token in Settings."
                        )
                        404 -> FileDownloadOutcome.FatalError("File not found in repo: ${fileEntry.path}")
                        429, 500, 502, 503, 504 -> FileDownloadOutcome.RetryableError(
                            "Temporary server error HTTP ${response.code} for ${fileEntry.fileName}.",
                            existingBytes
                        )
                        else -> FileDownloadOutcome.FatalError("HTTP ${response.code} for ${fileEntry.fileName}.")
                    }
                }

                val isResumed = response.code == 206 && existingBytes > 0L
                val body = response.body ?: return FileDownloadOutcome.RetryableError("Empty response body", existingBytes)
                if (!isResumed && partFile.exists()) partFile.delete()

                var fileDownloaded = if (isResumed) existingBytes else 0L
                val buf = ByteArray(64 * 1024)
                var lastUpdateMs = 0L

                RandomAccessFile(partFile, "rw").use { raf ->
                    if (isResumed) raf.seek(existingBytes) else raf.setLength(0L)
                    body.byteStream().use { input ->
                        while (true) {
                            if (isStopped) {
                                return FileDownloadOutcome.Paused(fileDownloaded)
                            }
                            val read = input.read(buf)
                            if (read == -1) break
                            raf.write(buf, 0, read)
                            fileDownloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastUpdateMs >= 750L) {
                                lastUpdateMs = now
                                val overall = baseDownloaded + fileDownloaded
                                val pct = if (expectedTotal > 0L) ((overall * 100L) / expectedTotal).toInt().coerceIn(0, 100) else 0
                                updateNotificationSafely(
                                    notifId,
                                    task.displayName,
                                    pct,
                                    "${fileEntry.fileName} · ${TtsMetadataFormatter.formatBytes(overall)}"
                                )
                                taskDao.upsert(
                                    task.copy(
                                        downloadedBytes = overall,
                                        completedFilesCount = completedFiles,
                                        currentFileName = fileEntry.fileName,
                                        status = STATUS_DOWNLOADING,
                                        errorMessage = null,
                                        updatedAtMs = now
                                    )
                                )
                            }
                        }
                    }
                }

                if (fileEntry.sizeBytes != null && fileEntry.sizeBytes > 0L && fileDownloaded != fileEntry.sizeBytes) {
                    return if (fileDownloaded < fileEntry.sizeBytes) {
                        FileDownloadOutcome.RetryableError(
                            "Incomplete download for ${fileEntry.fileName} ($fileDownloaded / ${fileEntry.sizeBytes} B).",
                            fileDownloaded
                        )
                    } else {
                        partFile.delete()
                        FileDownloadOutcome.FatalError("Corrupt size for ${fileEntry.fileName}; partial file removed.")
                    }
                }

                if (!fileEntry.sha256.isNullOrBlank()) {
                    if (!TTSModelVerifier.verifyFileSha256(partFile, fileEntry.sha256)) {
                        partFile.delete()
                        return FileDownloadOutcome.FatalError(
                            "SHA-256 mismatch for ${fileEntry.fileName}; corrupt file deleted."
                        )
                    }
                }

                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }
                FileDownloadOutcome.Success(targetFile.length())
            }
        } catch (e: Exception) {
            val currentPartial = if (partFile.exists()) partFile.length() else existingBytes
            if (isStopped) {
                FileDownloadOutcome.Paused(currentPartial)
            } else {
                FileDownloadOutcome.RetryableError(e.message ?: "Network error downloading ${fileEntry.fileName}", currentPartial)
            }
        }
    }

    private suspend fun markFailed(taskDao: TtsDownloadTaskDao, task: TtsDownloadTaskEntity, message: String) {
        taskDao.upsert(
            task.copy(
                status = STATUS_FAILED,
                errorMessage = message,
                currentFileName = null,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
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

    private fun updateNotificationSafely(notifId: Int, title: String, progress: Int, detail: String) {
        runCatching {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.notify(notifId, buildNotification(title, progress, detail))
        }
    }

    private fun buildNotification(title: String, progress: Int, detail: String) =
        NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading voice pack: $title")
            .setContentText(detail)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress.coerceIn(0, 100), progress == 0)
            .setOngoing(true)
            .build()

    private fun createForegroundInfo(notifId: Int, title: String, progress: Int, detail: String): ForegroundInfo {
        val notification = buildNotification(title, progress, detail)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    companion object {
        const val CHANNEL_ID = "localmind_tts_downloads"
        const val KEY_TASK_ID = "tts_task_id"
        const val KEY_ERROR = "tts_error"
        private const val MAX_AUTO_RETRIES = 2
        private const val STORAGE_HEADROOM_BYTES = 64L * 1024L * 1024L

        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_DOWNLOADING = "DOWNLOADING"
        const val STATUS_PAUSED = "PAUSED"
        const val STATUS_VERIFYING = "VERIFYING"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_CANCELLED = "CANCELLED"

        fun notificationIdFor(taskId: String): Int = 8200 + ((taskId.hashCode() and 0x7FFFFFFF) % 10000)

        fun buildResolveUrl(repoId: String, relativePath: String): String {
            val encodedPath = relativePath.split('/').joinToString("/") { segment ->
                URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
            }
            return "https://huggingface.co/$repoId/resolve/main/$encodedPath"
        }
    }
}
