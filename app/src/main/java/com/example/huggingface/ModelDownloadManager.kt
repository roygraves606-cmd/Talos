package com.example.huggingface

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.data.local.DownloadHistoryEntity
import com.example.data.local.DownloadedModelEntity
import com.example.data.local.LocalMindDatabase
import com.example.hardware.CompatibilityTier
import com.example.hardware.DeviceHardwareDetector
import com.example.hardware.ModelCompatibilityManager
import com.example.security.KeystoreCryptoManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

class ModelDownloadManager(
    private val context: Context,
    private val database: LocalMindDatabase,
    private val hardwareDetector: DeviceHardwareDetector,
    private val compatibilityManager: ModelCompatibilityManager,
    private val hfApi: HuggingFaceApiClient,
    private val filter: HuggingFaceCompatibilityFilter,
    private val crypto: KeystoreCryptoManager
) {
    val modelsDir: File = File(context.filesDir, "models").apply { mkdirs() }

    val downloadedModelsFlow: Flow<List<DownloadedModelEntity>> =
        database.downloadedModelDao().observeAll()

    val downloadHistoryFlow: Flow<List<DownloadHistoryEntity>> =
        database.downloadHistoryDao().observeAll()

    suspend fun searchHubModels(
        query: ModelSearchQuery,
        offlineMode: Boolean
    ): Result<List<HfDiscoveredModel>> = withContext(Dispatchers.IO) {
        if (offlineMode) {
            return@withContext Result.failure(
                IllegalStateException("Offline Mode is enabled. Disable Offline Mode in Settings to search Hugging Face Hub.")
            )
        }
        try {
            val token = crypto.getSecret(KeystoreCryptoManager.KEY_HF_TOKEN)
            val authHeader = token?.takeIf { it.isNotBlank() }?.let { "Bearer $it" }
            val hardware = hardwareDetector.collectSnapshot(modelsDir)
            val downloadedIds = database.downloadedModelDao().getAllOnce().map { it.repoId }.toSet()

            val effectiveSearch = query.query.trim().ifBlank { null }
            val dtos = if (effectiveSearch == null) {
                // Curated discovery: LiteRT-LM community bundles + mobile GGUF models runnable via llama.cpp
                coroutineScope {
                    val communityDeferred = async {
                        runCatching {
                            hfApi.service.searchModels(
                                author = "litert-community",
                                limit = 16,
                                full = true,
                                authHeader = authHeader
                            )
                        }.getOrDefault(emptyList())
                    }
                    val taggedDeferred = async {
                        runCatching {
                            hfApi.service.searchModels(
                                search = "litertlm",
                                limit = 14,
                                full = true,
                                authHeader = authHeader
                            )
                        }.getOrDefault(emptyList())
                    }
                    val ggufDeferred = if (!query.liteRtLmOnly) {
                        async {
                            runCatching {
                                hfApi.service.searchModels(
                                    search = "GGUF 1B",
                                    pipelineTag = "text-generation",
                                    limit = 14,
                                    full = true,
                                    authHeader = authHeader
                                )
                            }.getOrDefault(emptyList())
                        }
                    } else null

                    val combined = communityDeferred.await() +
                        taggedDeferred.await() +
                        (ggufDeferred?.await() ?: emptyList())
                    combined
                        .filter { it.id.isNotBlank() }
                        .distinctBy { it.id }
                }
            } else {
                hfApi.service.searchModels(
                    search = effectiveSearch,
                    pipelineTag = query.taskFilter.takeIf { it.isNotBlank() },
                    limit = 30,
                    full = true,
                    authHeader = authHeader
                )
                    .filter { it.id.isNotBlank() }
                    .distinctBy { it.id }
            }

            // Enrich top results concurrently (max 4 in flight, 4s timeout per repo) without stalling UI
            val semaphore = Semaphore(4)
            val enriched = coroutineScope {
                dtos.take(18).map { dto ->
                    async {
                        runCatching {
                            val fullDto = if (dto.siblings.isEmpty()) {
                                semaphore.withPermit {
                                    withTimeoutOrNull(4500L) {
                                        runCatching { hfApi.service.getModelDetails(dto.id, authHeader) }.getOrNull()
                                    }
                                } ?: dto
                            } else dto
                            filter.analyzeModel(fullDto, hardware, downloadedIds)
                        }.getOrNull()
                    }
                }.awaitAll()
            }
                .filterNotNull()
                .filter { filter.matchesFilter(it, query) }
                .distinctBy { it.repoId }

            Result.success(enriched)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun inspectModelDetails(repoId: String, offlineMode: Boolean): Result<HfDiscoveredModel> =
        withContext(Dispatchers.IO) {
            if (offlineMode) {
                return@withContext Result.failure(IllegalStateException("Offline Mode is enabled."))
            }
            try {
                val token = crypto.getSecret(KeystoreCryptoManager.KEY_HF_TOKEN)
                val authHeader = token?.takeIf { it.isNotBlank() }?.let { "Bearer $it" }
                val dto = hfApi.service.getModelDetails(repoId, authHeader)
                val readme = hfApi.fetchModelReadmeExcerpt(repoId, token)
                val hardware = hardwareDetector.collectSnapshot(modelsDir)
                val downloadedIds = database.downloadedModelDao().getAllOnce().map { it.repoId }.toSet()
                Result.success(filter.analyzeModel(dto, hardware, downloadedIds, readme))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun enqueueDownload(model: HfDiscoveredModel, offlineMode: Boolean): Result<String> =
        withContext(Dispatchers.IO) {
            if (offlineMode) {
                return@withContext Result.failure(IllegalStateException("Offline Mode blocks network downloads."))
            }
            val artifact = model.selectedRuntimeFile
                ?: return@withContext Result.failure(
                    IllegalStateException(
                        model.conversionExplanation ?: "No compatible .litertlm or .gguf file available in this repository."
                    )
                )

            val hardware = hardwareDetector.collectSnapshot(modelsDir)
            val report = compatibilityManager.evaluate(model.spec, hardware)
            if (!report.canDownload) {
                return@withContext Result.failure(
                    IllegalStateException(report.reasons.joinToString(" "))
                )
            }

            val safeRepoDir = File(modelsDir, model.repoId.replace('/', '_')).apply { mkdirs() }
            val safeFileName = File(artifact.fileName).name
            val destFile = File(safeRepoDir, safeFileName)
            val downloadUrl = "https://huggingface.co/${model.repoId}/resolve/main/${artifact.fileName}"
            val downloadId = "${model.repoId}::$safeFileName"

            // Duplicate check
            if (destFile.exists() && destFile.length() > 0L) {
                database.downloadedModelDao().upsert(
                    DownloadedModelEntity(
                        repoId = model.repoId,
                        displayName = model.displayName,
                        architecture = model.architecture,
                        parameterBillions = model.parameterBillions,
                        quantization = model.quantization,
                        fileName = safeFileName,
                        localPath = destFile.absolutePath,
                        fileSizeBytes = destFile.length(),
                        sha256Expected = artifact.sha256,
                        sha256Verified = false,
                        license = model.license,
                        contextLength = model.contextLength ?: 4096,
                        supportsGpu = model.spec.supportsGpuBackend,
                        downloadedAtMs = System.currentTimeMillis()
                    )
                )
                return@withContext Result.success(downloadId)
            }

            val input = Data.Builder()
                .putString(ModelDownloadWorker.KEY_DOWNLOAD_ID, downloadId)
                .putString(ModelDownloadWorker.KEY_REPO_ID, model.repoId)
                .putString(ModelDownloadWorker.KEY_FILE_NAME, safeFileName)
                .putString(ModelDownloadWorker.KEY_DOWNLOAD_URL, downloadUrl)
                .putString(ModelDownloadWorker.KEY_LOCAL_PATH, destFile.absolutePath)
                .putString(ModelDownloadWorker.KEY_EXPECTED_SHA256, artifact.sha256)
                .putLong(ModelDownloadWorker.KEY_EXPECTED_BYTES, artifact.sizeBytes)
                .putString(ModelDownloadWorker.KEY_DISPLAY_NAME, model.displayName)
                .putString(ModelDownloadWorker.KEY_ARCHITECTURE, model.architecture)
                .putDouble(ModelDownloadWorker.KEY_PARAM_BILLIONS, model.parameterBillions)
                .putString(ModelDownloadWorker.KEY_QUANTIZATION, model.quantization)
                .putString(ModelDownloadWorker.KEY_LICENSE, model.license)
                .putInt(ModelDownloadWorker.KEY_CONTEXT_LENGTH, model.contextLength ?: 4096)
                .putBoolean(ModelDownloadWorker.KEY_SUPPORTS_GPU, model.spec.supportsGpuBackend)
                .build()

            val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                .setInputData(input)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()

            database.downloadHistoryDao().upsert(
                DownloadHistoryEntity(
                    id = downloadId,
                    repoId = model.repoId,
                    fileName = safeFileName,
                    downloadUrl = downloadUrl,
                    localPath = destFile.absolutePath,
                    totalBytes = artifact.sizeBytes,
                    downloadedBytes = File("${destFile.absolutePath}.part").takeIf { it.exists() }?.length() ?: 0L,
                    status = ModelDownloadWorker.STATUS_QUEUED,
                    sha256Expected = artifact.sha256,
                    workRequestId = request.id.toString()
                )
            )

            WorkManager.getInstance(context).enqueueUniqueWork(
                downloadId,
                ExistingWorkPolicy.REPLACE,
                request
            )
            Result.success(downloadId)
        }

    suspend fun pauseDownload(history: DownloadHistoryEntity) = withContext(Dispatchers.IO) {
        history.workRequestId?.let { uuidStr ->
            runCatching { WorkManager.getInstance(context).cancelWorkById(UUID.fromString(uuidStr)) }
        }
        database.downloadHistoryDao().upsert(
            history.copy(
                status = ModelDownloadWorker.STATUS_PAUSED,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun resumeDownload(history: DownloadHistoryEntity, offlineMode: Boolean): Result<String> =
        withContext(Dispatchers.IO) {
            if (offlineMode) {
                return@withContext Result.failure(IllegalStateException("Offline Mode is enabled."))
            }
            val isGguf = history.fileName.endsWith(".gguf", ignoreCase = true)
            val inferredQuant = if (isGguf) "GGUF" else "INT4"
            val input = Data.Builder()
                .putString(ModelDownloadWorker.KEY_DOWNLOAD_ID, history.id)
                .putString(ModelDownloadWorker.KEY_REPO_ID, history.repoId)
                .putString(ModelDownloadWorker.KEY_FILE_NAME, history.fileName)
                .putString(ModelDownloadWorker.KEY_DOWNLOAD_URL, history.downloadUrl)
                .putString(ModelDownloadWorker.KEY_LOCAL_PATH, history.localPath)
                .putString(ModelDownloadWorker.KEY_EXPECTED_SHA256, history.sha256Expected)
                .putLong(ModelDownloadWorker.KEY_EXPECTED_BYTES, history.totalBytes)
                .putString(ModelDownloadWorker.KEY_DISPLAY_NAME, history.repoId.substringAfterLast('/'))
                .putString(ModelDownloadWorker.KEY_QUANTIZATION, inferredQuant)
                .putBoolean(ModelDownloadWorker.KEY_SUPPORTS_GPU, !isGguf)
                .build()

            val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
                .setInputData(input)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .build()

            database.downloadHistoryDao().upsert(
                history.copy(
                    status = ModelDownloadWorker.STATUS_QUEUED,
                    workRequestId = request.id.toString(),
                    errorMessage = null,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            WorkManager.getInstance(context).enqueueUniqueWork(
                history.id,
                ExistingWorkPolicy.REPLACE,
                request
            )
            Result.success(history.id)
        }

    suspend fun cancelDownload(history: DownloadHistoryEntity) = withContext(Dispatchers.IO) {
        history.workRequestId?.let { uuidStr ->
            runCatching { WorkManager.getInstance(context).cancelWorkById(UUID.fromString(uuidStr)) }
        }
        File("${history.localPath}.part").delete()
        database.downloadHistoryDao().upsert(
            history.copy(
                status = ModelDownloadWorker.STATUS_CANCELLED,
                downloadedBytes = 0L,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteModel(entity: DownloadedModelEntity) = withContext(Dispatchers.IO) {
        val file = File(entity.localPath)
        file.delete()
        File("${entity.localPath}.part").delete()
        file.parentFile?.let { parent ->
            if (parent.isDirectory && parent.listFiles().isNullOrEmpty() && parent != modelsDir) {
                parent.delete()
            }
        }
        database.downloadedModelDao().deleteByRepoId(entity.repoId)
    }
}
