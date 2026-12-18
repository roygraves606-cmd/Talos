package com.example.speech.models

import android.content.Context
import android.os.StatFs
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Coordinates user-initiated TTS model and voice-pack downloads into private storage
 * (`files/tts_models/`) via WorkManager.
 *
 * Features:
 * - Never auto-downloads models.
 * - Duplicate download prevention via unique work names per repo.
 * - Storage space pre-check (`StatFs`).
 * - Pause, resume, retry, and cancel controls.
 */
class TTSModelDownloader(
    private val context: Context,
    private val database: TtsModelsDatabase
) {
    private val workManager: WorkManager by lazy { WorkManager.getInstance(context) }
    private val taskDao: TtsDownloadTaskDao = database.downloadTaskDao()
    private val modelDao: TtsInstalledModelDao = database.installedModelDao()

    val ttsModelsDir: File = File(context.filesDir, TTSModelVerifier.TTS_MODELS_DIR_NAME).apply { mkdirs() }

    val downloadTasks: Flow<List<TtsDownloadTaskEntity>> = taskDao.observeAll()

    suspend fun enqueueDownload(repo: TtsInspectedRepo): Result<String> {
        if (repo.downloadFiles.isEmpty()) {
            return Result.failure(IllegalArgumentException("Repository has no downloadable TTS artifacts."))
        }
        val safeInstallDir = runCatching { TTSModelVerifier.installDirFor(ttsModelsDir, repo.repoId) }
            .getOrElse { return Result.failure(it) }

        // Duplicate prevention: skip if already actively downloading or verifying
        val existingTask = taskDao.getByRepoId(repo.repoId)
        if (existingTask != null && (existingTask.status == TtsModelDownloadWorker.STATUS_QUEUED ||
                existingTask.status == TtsModelDownloadWorker.STATUS_DOWNLOADING ||
                existingTask.status == TtsModelDownloadWorker.STATUS_VERIFYING)
        ) {
            return Result.failure(IllegalStateException("Download already in progress for ${repo.displayName}."))
        }

        // Duplicate prevention: skip if already installed & verified intact on disk
        val installed = modelDao.getByRepoId(repo.repoId)
        if (installed != null && File(installed.installDirPath).isDirectory) {
            val check = TTSModelVerifier.verifyInstalledModel(
                File(installed.installDirPath),
                TTSModelVerifier.parseManifestJson(installed.manifestJson)
            )
            if (check.isComplete) {
                return Result.failure(IllegalStateException("${repo.displayName} is already installed locally."))
            }
        }

        // Pre-flight storage space check
        val expectedBytes = repo.downloadFiles.sumOf { (it.sizeBytes ?: 0L).coerceAtLeast(0L) }
        val availableBytes = runCatching { StatFs(ttsModelsDir.absolutePath).availableBytes }
            .getOrDefault(Long.MAX_VALUE)
        val requiredWithMargin = expectedBytes + STORAGE_SAFETY_MARGIN_BYTES
        if (expectedBytes > 0L && availableBytes < requiredWithMargin) {
            return Result.failure(
                IllegalStateException(
                    "Insufficient storage: need ${TtsMetadataFormatter.formatBytes(requiredWithMargin)}, " +
                        "${TtsMetadataFormatter.formatBytes(availableBytes)} available."
                )
            )
        }

        val taskId = existingTask?.taskId ?: "tts_dl_${UUID.randomUUID().toString().take(12)}"
        val workRequest = buildWorkRequest(taskId)
        val taskEntity = TtsDownloadTaskEntity(
            taskId = taskId,
            modelId = repo.modelId,
            repoId = repo.repoId,
            displayName = repo.displayName,
            categoryName = repo.category.name,
            runtimeKindName = repo.runtimeKind.name,
            installDirPath = safeInstallDir.absolutePath,
            manifestJson = repo.manifestToJson(),
            license = repo.license,
            totalBytes = expectedBytes,
            downloadedBytes = existingTask?.downloadedBytes ?: 0L,
            completedFilesCount = existingTask?.completedFilesCount ?: 0,
            totalFilesCount = repo.downloadFiles.size,
            currentFileName = repo.downloadFiles.firstOrNull()?.fileName,
            status = TtsModelDownloadWorker.STATUS_QUEUED,
            errorMessage = null,
            workRequestId = workRequest.id.toString(),
            updatedAtMs = System.currentTimeMillis()
        )
        taskDao.upsert(taskEntity)
        workManager.enqueueUniqueWork(
            uniqueWorkName(repo.repoId),
            ExistingWorkPolicy.REPLACE,
            workRequest
        )
        return Result.success(taskId)
    }

    suspend fun pauseDownload(taskId: String) {
        val task = taskDao.getById(taskId) ?: return
        workManager.cancelUniqueWork(uniqueWorkName(task.repoId))
        taskDao.upsert(
            task.copy(
                status = TtsModelDownloadWorker.STATUS_PAUSED,
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun resumeOrRetryDownload(taskId: String): Result<Unit> {
        val task = taskDao.getById(taskId)
            ?: return Result.failure(IllegalArgumentException("Download task not found."))
        val workRequest = buildWorkRequest(taskId)
        taskDao.upsert(
            task.copy(
                status = TtsModelDownloadWorker.STATUS_QUEUED,
                errorMessage = null,
                workRequestId = workRequest.id.toString(),
                updatedAtMs = System.currentTimeMillis()
            )
        )
        workManager.enqueueUniqueWork(
            uniqueWorkName(task.repoId),
            ExistingWorkPolicy.REPLACE,
            workRequest
        )
        return Result.success(Unit)
    }

    suspend fun cancelDownload(taskId: String, removePartialFiles: Boolean = true) {
        val task = taskDao.getById(taskId) ?: return
        workManager.cancelUniqueWork(uniqueWorkName(task.repoId))
        if (removePartialFiles) {
            TTSModelVerifier.uninstallModelDirectory(ttsModelsDir, task.installDirPath)
        }
        taskDao.upsert(
            task.copy(
                status = TtsModelDownloadWorker.STATUS_CANCELLED,
                downloadedBytes = if (removePartialFiles) 0L else task.downloadedBytes,
                completedFilesCount = if (removePartialFiles) 0 else task.completedFilesCount,
                currentFileName = null,
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun removeTaskHistory(taskId: String) {
        taskDao.deleteById(taskId)
    }

    private fun buildWorkRequest(taskId: String) =
        OneTimeWorkRequestBuilder<TtsModelDownloadWorker>()
            .setInputData(Data.Builder().putString(TtsModelDownloadWorker.KEY_TASK_ID, taskId).build())
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag(WORK_TAG)
            .build()

    companion object {
        const val WORK_TAG = "localmind_tts_download"
        private const val STORAGE_SAFETY_MARGIN_BYTES = 64L * 1024L * 1024L

        fun uniqueWorkName(repoId: String): String = "tts_download_${repoId.replace('/', '_')}"
    }
}
