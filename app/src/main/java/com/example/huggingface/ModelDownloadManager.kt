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
import com.example.hardware.DeviceHardwareDetector
import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.ModelCompatibilityManager
import com.example.inference.DetectedModelFormat
import com.example.inference.ModelHeaderDetector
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
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class HfSearchPageResult(
    val models: List<HfDiscoveredModel>,
    val nextPageUrls: List<String>,
    val fromCache: Boolean = false
)

class ModelDownloadManager(
    private val context: Context,
    private val database: LocalMindDatabase,
    private val hardwareDetector: DeviceHardwareDetector,
    private val compatibilityManager: ModelCompatibilityManager,
    private val hfApi: HuggingFaceApiClient,
    private val filter: HuggingFaceCompatibilityFilter,
    private val crypto: KeystoreCryptoManager,
    private val ollamaClient: OllamaRegistryClient = OllamaRegistryClient()
) {
    val modelsDir: File = File(context.filesDir, "models").apply { mkdirs() }
    private val cacheDir: File = File(context.cacheDir, "hf_discovery_cache").apply { mkdirs() }

    private val searchMemoryCache = ConcurrentHashMap<String, HfCachedSearchEntry>()
    private val detailMemoryCache = ConcurrentHashMap<String, HfCachedDetailEntry>()
    private val treeMemoryCache = ConcurrentHashMap<String, HfCachedTreeEntry>()
    private val ollamaPreviewCache = ConcurrentHashMap<String, Pair<Long, OllamaModelPreview>>()

    private val searchEntryAdapter = hfApi.moshi.adapter(HfCachedSearchEntry::class.java)
    private val detailEntryAdapter = hfApi.moshi.adapter(HfCachedDetailEntry::class.java)
    private val treeEntryAdapter = hfApi.moshi.adapter(HfCachedTreeEntry::class.java)

    val downloadedModelsFlow: Flow<List<DownloadedModelEntity>> =
        database.downloadedModelDao().observeAll()

    val downloadHistoryFlow: Flow<List<DownloadHistoryEntity>> =
        database.downloadHistoryDao().observeAll()

    suspend fun searchHubModels(
        query: ModelSearchQuery,
        offlineMode: Boolean,
        forceRefresh: Boolean = false
    ): Result<HfSearchPageResult> = withContext(Dispatchers.IO) {
        val cacheKey = buildSearchCacheKey(query)
        val hardware = hardwareDetector.collectSnapshot(modelsDir)
        val downloadedIds = database.downloadedModelDao().getAllOnce().map { it.repoId }.toSet()

        if (!forceRefresh) {
            getValidSearchCache(cacheKey, allowExpired = offlineMode)?.let { cached ->
                val hydratedDtos = hydrateDtosWithTree(
                    dtos = cached.dtos,
                    authHeader = null,
                    offlineMode = true,
                    forceRefresh = false
                )
                val analyzed = analyzeAndSortDtos(
                    dtos = hydratedDtos,
                    query = query,
                    hardware = hardware,
                    downloadedIds = downloadedIds,
                    isCached = true
                )
                return@withContext Result.success(
                    HfSearchPageResult(
                        models = analyzed,
                        nextPageUrls = cached.nextPageUrls,
                        fromCache = true
                    )
                )
            }
        }

        if (offlineMode) {
            return@withContext Result.failure(
                IllegalStateException("Offline Mode is enabled and no cached results exist for this search.")
            )
        }

        try {
            val token = crypto.getSecret(KeystoreCryptoManager.KEY_HF_TOKEN)
            val authHeader = token?.takeIf { it.isNotBlank() }?.let { "Bearer $it" }
            val effectiveSearch = query.query.trim().ifBlank { null }
            val familyTerm = query.familyFilter.apiSearchTerm
            val sortParam = query.sortOption.apiSortValue
            val taskParam = query.taskFilter.takeIf { it.isNotBlank() }
            val combinedSearch = listOfNotNull(familyTerm, effectiveSearch)
                .joinToString(" ")
                .trim()
                .ifBlank { null }
            val enforceUnder7B = query.familyFilter == ModelFamilyFilter.UNCENSORED_UNDER_7B

            // Live search against huggingface.co/api/models
            val pageOutcomes = coroutineScope {
                if (query.uncensoredOnly) {
                    // Separate "Uncensored" chip: merge HF GGUF searches for uncensored, unrestricted, abliterated
                    HuggingFaceCompatibilityFilter.UNCENSORED_TERMS.map { term ->
                        val termSearch = listOfNotNull(combinedSearch, term).joinToString(" ").trim()
                        async {
                            fetchApiPage(
                                search = termSearch,
                                pipelineTag = taskParam,
                                filterTag = "gguf",
                                sort = sortParam,
                                limit = PAGE_LIMIT_UNCENSORED,
                                authHeader = authHeader,
                                enforceUnder7B = enforceUnder7B
                            )
                        }
                    }.awaitAll()
                } else {
                    val ggufTask = async {
                        fetchApiPage(
                            search = combinedSearch,
                            pipelineTag = taskParam,
                            filterTag = "gguf",
                            sort = sortParam,
                            limit = PAGE_LIMIT_GGUF,
                            authHeader = authHeader,
                            enforceUnder7B = enforceUnder7B
                        )
                    }
                    val litertSearch = if (combinedSearch.isNullOrBlank()) "litertlm" else "$combinedSearch litertlm"
                    val litertTask = async {
                        fetchApiPage(
                            search = litertSearch,
                            pipelineTag = taskParam,
                            filterTag = null,
                            sort = sortParam,
                            limit = PAGE_LIMIT_LITERT,
                            authHeader = authHeader,
                            enforceUnder7B = enforceUnder7B
                        )
                    }
                    listOf(ggufTask.await(), litertTask.await())
                }
            }

            val collectedDtos = mutableListOf<HfModelSummaryDto>()
            val nextUrls = mutableListOf<String>()
            pageOutcomes.forEach { outcome ->
                collectedDtos += outcome.dtos
                outcome.nextUrl?.let { nextUrls += it }
            }

            if (collectedDtos.isEmpty() && pageOutcomes.any { it.error != null }) {
                return@withContext Result.failure(pageOutcomes.firstNotNullOf { it.error })
            }

            var dedupedDtos = collectedDtos
                .filter { it.id.isNotBlank() }
                .distinctBy { it.id }
            var distinctNextUrls = nextUrls.distinct()

            var hydratedDtos = hydrateDtosWithTree(
                dtos = dedupedDtos,
                authHeader = authHeader,
                offlineMode = false,
                forceRefresh = forceRefresh
            )
            var models = analyzeAndSortDtos(
                dtos = hydratedDtos,
                query = query,
                hardware = hardware,
                downloadedIds = downloadedIds,
                isCached = false
            )

            // If page 1 contained only unsupported/oversized models and Link rel="next" exists, follow up to 2 hops
            var extraHops = 0
            while (models.isEmpty() && distinctNextUrls.isNotEmpty() && extraHops < 2) {
                extraHops++
                val nextOutcomes = coroutineScope {
                    distinctNextUrls.map { url ->
                        async { fetchApiPageByUrl(url, authHeader) }
                    }.awaitAll()
                }
                val hopDtos = nextOutcomes.flatMap { it.dtos }.filter { it.id.isNotBlank() }.distinctBy { it.id }
                distinctNextUrls = nextOutcomes.mapNotNull { it.nextUrl }.distinct()
                if (hopDtos.isEmpty()) break
                dedupedDtos = (dedupedDtos + hopDtos).distinctBy { it.id }
                hydratedDtos = hydrateDtosWithTree(
                    dtos = hopDtos,
                    authHeader = authHeader,
                    offlineMode = false,
                    forceRefresh = forceRefresh
                )
                models = analyzeAndSortDtos(
                    dtos = hydratedDtos,
                    query = query,
                    hardware = hardware,
                    downloadedIds = downloadedIds,
                    isCached = false
                )
            }

            saveSearchCache(
                HfCachedSearchEntry(
                    cacheKey = cacheKey,
                    cachedAtMs = System.currentTimeMillis(),
                    dtos = dedupedDtos,
                    nextPageUrls = distinctNextUrls
                )
            )

            Result.success(
                HfSearchPageResult(
                    models = models,
                    nextPageUrls = distinctNextUrls,
                    fromCache = false
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun loadMoreHubModels(
        query: ModelSearchQuery,
        nextPageUrls: List<String>,
        existingModels: List<HfDiscoveredModel>,
        offlineMode: Boolean
    ): Result<HfSearchPageResult> = withContext(Dispatchers.IO) {
        if (offlineMode) {
            return@withContext Result.failure(IllegalStateException("Offline Mode is enabled."))
        }
        if (nextPageUrls.isEmpty()) {
            return@withContext Result.success(
                HfSearchPageResult(models = existingModels, nextPageUrls = emptyList(), fromCache = false)
            )
        }
        try {
            val token = crypto.getSecret(KeystoreCryptoManager.KEY_HF_TOKEN)
            val authHeader = token?.takeIf { it.isNotBlank() }?.let { "Bearer $it" }
            val hardware = hardwareDetector.collectSnapshot(modelsDir)
            val downloadedIds = database.downloadedModelDao().getAllOnce().map { it.repoId }.toSet()

            val outcomes = coroutineScope {
                nextPageUrls.map { url ->
                    async { fetchApiPageByUrl(url, authHeader) }
                }.awaitAll()
            }

            val newDtos = outcomes.flatMap { it.dtos }
                .filter { it.id.isNotBlank() }
                .distinctBy { it.id }
            val newNextUrls = outcomes.mapNotNull { it.nextUrl }.distinct()

            if (newDtos.isEmpty() && outcomes.any { it.error != null }) {
                return@withContext Result.failure(outcomes.firstNotNullOf { it.error })
            }

            val hydratedNew = hydrateDtosWithTree(
                dtos = newDtos,
                authHeader = authHeader,
                offlineMode = false,
                forceRefresh = false
            )
            val analyzedNew = analyzeAndSortDtos(
                dtos = hydratedNew,
                query = query,
                hardware = hardware,
                downloadedIds = downloadedIds,
                isCached = false
            )
            val merged = (existingModels + analyzedNew).distinctBy { it.repoId }
            val sortedMerged = sortDiscoveredModels(merged, query.sortOption)

            Result.success(
                HfSearchPageResult(
                    models = sortedMerged,
                    nextPageUrls = newNextUrls,
                    fromCache = false
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Fetches real files & sizes from /api/models/{repo}/tree/main (cached) plus README/detail metadata.
     */
    suspend fun inspectModelDetails(
        repoId: String,
        offlineMode: Boolean,
        preferredFileName: String? = null,
        forceRefresh: Boolean = false
    ): Result<HfDiscoveredModel> = withContext(Dispatchers.IO) {
        val hardware = hardwareDetector.collectSnapshot(modelsDir)
        val downloadedIds = database.downloadedModelDao().getAllOnce().map { it.repoId }.toSet()

        if (!forceRefresh) {
            getValidDetailCache(repoId, allowExpired = offlineMode)?.let { cached ->
                val treeEntries = getValidTreeCache(repoId, allowExpired = offlineMode)?.entries
                val effectiveDto = if (!treeEntries.isNullOrEmpty()) {
                    mergeDtoWithTree(cached.dto, treeEntries)
                } else {
                    cached.dto
                }
                val analyzed = filter.analyzeModel(
                    dto = effectiveDto,
                    hardware = hardware,
                    downloadedRepoIds = downloadedIds,
                    readmeExcerpt = cached.readmeExcerpt,
                    preferredFileName = preferredFileName,
                    isCachedResult = true
                )
                return@withContext Result.success(analyzed)
            }
        }

        if (offlineMode) {
            return@withContext Result.failure(IllegalStateException("Offline Mode is enabled."))
        }

        try {
            val token = crypto.getSecret(KeystoreCryptoManager.KEY_HF_TOKEN)
            val authHeader = token?.takeIf { it.isNotBlank() }?.let { "Bearer $it" }

            val (dto, treeEntries, readme) = coroutineScope {
                val detailDeferred = async {
                    runCatching { hfApi.service.getModelDetails(repoId, blobs = false, authHeader = authHeader) }
                        .getOrNull()
                }
                val treeDeferred = async {
                    fetchTreeEntriesCached(repoId, authHeader, forceRefresh = forceRefresh)
                }
                val readmeDeferred = async {
                    hfApi.fetchModelReadmeExcerpt(repoId, token)
                }
                Triple(detailDeferred.await(), treeDeferred.await(), readmeDeferred.await())
            }

            val baseDto = dto ?: HfModelSummaryDto(id = repoId)
            val enrichedDto = if (!treeEntries.isNullOrEmpty()) {
                mergeDtoWithTree(baseDto, treeEntries)
            } else {
                baseDto
            }

            saveDetailCache(
                HfCachedDetailEntry(
                    repoId = repoId,
                    cachedAtMs = System.currentTimeMillis(),
                    dto = enrichedDto,
                    readmeExcerpt = readme
                )
            )

            Result.success(
                filter.analyzeModel(
                    dto = enrichedDto,
                    hardware = hardware,
                    downloadedRepoIds = downloadedIds,
                    readmeExcerpt = readme,
                    preferredFileName = preferredFileName,
                    isCachedResult = false
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun selectRuntimeFile(
        model: HfDiscoveredModel,
        file: HfRepoFile
    ): HfDiscoveredModel = withContext(Dispatchers.IO) {
        val hardware = hardwareDetector.collectSnapshot(modelsDir)
        val downloadedIds = database.downloadedModelDao().getAllOnce().map { it.repoId }.toSet()
        filter.selectRuntimeFile(model, file, hardware, downloadedIds)
    }

    suspend fun enqueueDownload(model: HfDiscoveredModel, offlineMode: Boolean): Result<String> =
        withContext(Dispatchers.IO) {
            if (offlineMode) {
                return@withContext Result.failure(IllegalStateException("Offline Mode blocks network downloads."))
            }

            val resolvedModel = if (!model.hasDetailedFileSizes ||
                (model.selectedRuntimeFile != null && model.selectedRuntimeFile.sizeBytes <= 0L)
            ) {
                inspectModelDetails(
                    repoId = model.repoId,
                    offlineMode = false,
                    preferredFileName = model.selectedRuntimeFile?.fileName
                ).getOrElse { model }
            } else {
                model
            }

            val artifact = resolvedModel.selectedRuntimeFile
                ?: return@withContext Result.failure(
                    IllegalStateException(
                        resolvedModel.conversionExplanation ?: "No compatible .litertlm or .gguf file available in this repository."
                    )
                )

            val hardware = hardwareDetector.collectSnapshot(modelsDir)
            val report = compatibilityManager.evaluate(resolvedModel.spec, hardware)
            if (!report.canDownload || !report.canRunOnDevice) {
                return@withContext Result.failure(
                    IllegalStateException(report.reasons.joinToString(" ").ifBlank { "Model does not fit this phone." })
                )
            }

            val safeRepoDir = File(modelsDir, resolvedModel.repoId.replace('/', '_')).apply { mkdirs() }
            val safeFileName = File(artifact.fileName).name
            val destFile = File(safeRepoDir, safeFileName)
            val downloadUrl = "https://huggingface.co/${resolvedModel.repoId}/resolve/main/${artifact.fileName}"
            val downloadId = "${resolvedModel.repoId}::$safeFileName"

            if (destFile.exists() && destFile.length() > 0L) {
                val sizeMatches = artifact.sizeBytes <= 0L || destFile.length() == artifact.sizeBytes
                val headerOk = ModelHeaderDetector.detect(destFile) !is DetectedModelFormat.Unsupported
                if (sizeMatches && headerOk) {
                    database.downloadedModelDao().upsert(
                        DownloadedModelEntity(
                            repoId = resolvedModel.repoId,
                            displayName = resolvedModel.displayName,
                            architecture = resolvedModel.architecture,
                            parameterBillions = resolvedModel.parameterBillions ?: 0.0,
                            quantization = resolvedModel.quantization,
                            fileName = safeFileName,
                            localPath = destFile.absolutePath,
                            fileSizeBytes = destFile.length(),
                            sha256Expected = artifact.sha256,
                            sha256Verified = false,
                            license = resolvedModel.license,
                            contextLength = resolvedModel.contextLength ?: 4096,
                            supportsGpu = resolvedModel.spec.supportsGpuBackend,
                            downloadedAtMs = System.currentTimeMillis()
                        )
                    )
                    return@withContext Result.success(downloadId)
                } else {
                    destFile.delete()
                }
            }

            enqueueWorkerDownload(
                downloadId = downloadId,
                repoId = resolvedModel.repoId,
                fileName = safeFileName,
                downloadUrl = downloadUrl,
                destFile = destFile,
                expectedSha256 = artifact.sha256,
                expectedBytes = artifact.sizeBytes,
                displayName = resolvedModel.displayName,
                architecture = resolvedModel.architecture,
                paramBillions = resolvedModel.parameterBillions ?: 0.0,
                quantization = resolvedModel.quantization,
                license = resolvedModel.license,
                contextLength = resolvedModel.contextLength ?: 4096,
                supportsGpu = resolvedModel.spec.supportsGpuBackend
            )

            if (artifact.isRunnableGguf) {
                resolvedModel.selectedMmprojFile?.let { mmproj ->
                    enqueueCompanionMmprojIfNeeded(
                        repoId = resolvedModel.repoId,
                        mmproj = mmproj,
                        targetDir = safeRepoDir,
                        displayName = "${resolvedModel.displayName} (Vision mmproj)",
                        architecture = resolvedModel.architecture,
                        license = resolvedModel.license,
                        contextLength = resolvedModel.contextLength ?: 4096
                    )
                }
            }
            Result.success(downloadId)
        }

    suspend fun enqueueMissingMmprojForDownloaded(
        model: DownloadedModelEntity,
        offlineMode: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        if (offlineMode) {
            return@withContext Result.failure(IllegalStateException("Offline Mode blocks downloading companion mmproj."))
        }
        val modelFile = File(model.localPath)
        val existing = com.example.inference.LlamaCppRunner.findAvailableMmprojs(modelFile)
        if (existing.isNotEmpty()) {
            return@withContext Result.success("Vision projector '${existing.first().name}' is already on device.")
        }
        if (model.repoId.startsWith("ollama/")) {
            return@withContext Result.failure(IllegalStateException("Ollama blobs bundle weights separately; search Hugging Face for a GGUF repo with mmproj."))
        }
        val inspected = inspectModelDetails(
            repoId = model.repoId,
            offlineMode = false,
            preferredFileName = model.fileName,
            forceRefresh = true
        ).getOrElse { err ->
            return@withContext Result.failure(
                IllegalStateException("Could not inspect ${model.repoId} for mmproj: ${err.message}")
            )
        }
        val mmproj = inspected.selectedMmprojFile ?: inspected.companionMmprojFiles.firstOrNull()
            ?: return@withContext Result.failure(
                IllegalStateException("No companion mmproj GGUF file found in ${model.repoId}.")
            )
        val targetDir = modelFile.parentFile ?: File(modelsDir, model.repoId.replace('/', '_')).apply { mkdirs() }
        val queued = enqueueCompanionMmprojIfNeeded(
            repoId = model.repoId,
            mmproj = mmproj,
            targetDir = targetDir,
            displayName = "${model.displayName} (Vision mmproj)",
            architecture = model.architecture,
            license = model.license,
            contextLength = model.contextLength
        )
        if (queued) {
            Result.success("Downloading vision projector: ${File(mmproj.fileName).name}")
        } else {
            Result.success("Vision projector '${File(mmproj.fileName).name}' is already ready.")
        }
    }

    private suspend fun enqueueCompanionMmprojIfNeeded(
        repoId: String,
        mmproj: HfRepoFile,
        targetDir: File,
        displayName: String,
        architecture: String,
        license: String,
        contextLength: Int
    ): Boolean {
        val safeMmprojName = File(mmproj.fileName).name
        val destFile = File(targetDir, safeMmprojName)
        if (destFile.exists() && destFile.length() > 0L) {
            val sizeMatches = mmproj.sizeBytes <= 0L || destFile.length() == mmproj.sizeBytes
            val headerOk = ModelHeaderDetector.detect(destFile) == DetectedModelFormat.Gguf
            if (sizeMatches && headerOk) return false
            destFile.delete()
        }
        val downloadId = "$repoId::$safeMmprojName"
        val downloadUrl = "https://huggingface.co/$repoId/resolve/main/${mmproj.fileName}"
        enqueueWorkerDownload(
            downloadId = downloadId,
            repoId = repoId,
            fileName = safeMmprojName,
            downloadUrl = downloadUrl,
            destFile = destFile,
            expectedSha256 = mmproj.sha256,
            expectedBytes = mmproj.sizeBytes,
            displayName = displayName,
            architecture = architecture,
            paramBillions = 0.0,
            quantization = mmproj.quantizationLabel ?: "MMPROJ",
            license = license,
            contextLength = contextLength,
            supportsGpu = false,
            isCompanionFile = true
        )
        return true
    }

    // ---- Ollama Registry Source ----

    suspend fun inspectOllamaModel(
        rawNameTag: String,
        offlineMode: Boolean,
        forceRefresh: Boolean = false
    ): Result<OllamaModelPreview> = withContext(Dispatchers.IO) {
        val parsed = OllamaRegistryClient.parseExactNameTag(rawNameTag)
            .getOrElse { return@withContext Result.failure(it) }
        val normalizedRef = "${parsed.first}:${parsed.second}".lowercase(Locale.US)
        val hardware = hardwareDetector.collectSnapshot(modelsDir)
        val alreadyDownloaded = database.downloadedModelDao().getByRepoId("ollama/${parsed.first}:${parsed.second}") != null

        if (!forceRefresh) {
            ollamaPreviewCache[normalizedRef]?.let { (cachedAt, preview) ->
                if (offlineMode || System.currentTimeMillis() - cachedAt <= DETAIL_CACHE_TTL_MS) {
                    val reEvaluated = compatibilityManager.evaluate(
                        model = preview.spec,
                        hardware = hardware,
                        alreadyDownloaded = alreadyDownloaded
                    )
                    return@withContext Result.success(preview.copy(compatibility = reEvaluated))
                }
            }
        }

        if (offlineMode) {
            return@withContext Result.failure(
                IllegalStateException("Offline Mode is enabled; cannot query registry.ollama.ai.")
            )
        }

        val res = ollamaClient.fetchModelPreview(
            rawNameTag = "${parsed.first}:${parsed.second}",
            hardware = hardware,
            compatibilityManager = compatibilityManager,
            alreadyDownloaded = alreadyDownloaded
        )
        res.onSuccess { preview ->
            ollamaPreviewCache[normalizedRef] = System.currentTimeMillis() to preview
        }
        res
    }

    suspend fun enqueueOllamaDownload(
        preview: OllamaModelPreview,
        offlineMode: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        if (offlineMode) {
            return@withContext Result.failure(IllegalStateException("Offline Mode blocks network downloads."))
        }
        val hardware = hardwareDetector.collectSnapshot(modelsDir)
        val report = compatibilityManager.evaluate(preview.spec, hardware)
        if (!report.canDownload || !report.canRunOnDevice) {
            return@withContext Result.failure(
                IllegalStateException(report.reasons.joinToString(" ").ifBlank { "Ollama model does not fit this phone." })
            )
        }

        val ollamaDir = File(modelsDir, "ollama").apply { mkdirs() }
        val safeFileName = preview.fileName
        val destFile = File(ollamaDir, safeFileName)
        val downloadId = "${preview.repoId}::$safeFileName"

        if (destFile.exists() && destFile.length() > 0L) {
            database.downloadedModelDao().upsert(
                DownloadedModelEntity(
                    repoId = preview.repoId,
                    displayName = preview.reference,
                    architecture = preview.architecture,
                    parameterBillions = preview.parameterBillions ?: 0.0,
                    quantization = preview.quantization,
                    fileName = safeFileName,
                    localPath = destFile.absolutePath,
                    fileSizeBytes = destFile.length(),
                    sha256Expected = preview.sha256Hex,
                    sha256Verified = false,
                    license = preview.licenseSummary,
                    contextLength = 4096,
                    supportsGpu = false,
                    downloadedAtMs = System.currentTimeMillis()
                )
            )
            return@withContext Result.success(downloadId)
        }

        enqueueWorkerDownload(
            downloadId = downloadId,
            repoId = preview.repoId,
            fileName = safeFileName,
            downloadUrl = preview.blobUrl,
            destFile = destFile,
            expectedSha256 = preview.sha256Hex,
            expectedBytes = preview.sizeBytes,
            displayName = preview.reference,
            architecture = preview.architecture,
            paramBillions = preview.parameterBillions ?: 0.0,
            quantization = preview.quantization,
            license = preview.licenseSummary,
            contextLength = 4096,
            supportsGpu = false
        )
        Result.success(downloadId)
    }

    private suspend fun enqueueWorkerDownload(
        downloadId: String,
        repoId: String,
        fileName: String,
        downloadUrl: String,
        destFile: File,
        expectedSha256: String?,
        expectedBytes: Long,
        displayName: String,
        architecture: String,
        paramBillions: Double,
        quantization: String,
        license: String,
        contextLength: Int,
        supportsGpu: Boolean,
        isCompanionFile: Boolean = false
    ) {
        val input = Data.Builder()
            .putString(ModelDownloadWorker.KEY_DOWNLOAD_ID, downloadId)
            .putString(ModelDownloadWorker.KEY_REPO_ID, repoId)
            .putString(ModelDownloadWorker.KEY_FILE_NAME, fileName)
            .putString(ModelDownloadWorker.KEY_DOWNLOAD_URL, downloadUrl)
            .putString(ModelDownloadWorker.KEY_LOCAL_PATH, destFile.absolutePath)
            .putString(ModelDownloadWorker.KEY_EXPECTED_SHA256, expectedSha256)
            .putLong(ModelDownloadWorker.KEY_EXPECTED_BYTES, expectedBytes)
            .putString(ModelDownloadWorker.KEY_DISPLAY_NAME, displayName)
            .putString(ModelDownloadWorker.KEY_ARCHITECTURE, architecture)
            .putDouble(ModelDownloadWorker.KEY_PARAM_BILLIONS, paramBillions)
            .putString(ModelDownloadWorker.KEY_QUANTIZATION, quantization)
            .putString(ModelDownloadWorker.KEY_LICENSE, license)
            .putInt(ModelDownloadWorker.KEY_CONTEXT_LENGTH, contextLength)
            .putBoolean(ModelDownloadWorker.KEY_SUPPORTS_GPU, supportsGpu)
            .putBoolean(ModelDownloadWorker.KEY_IS_COMPANION_FILE, isCompanionFile)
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
                repoId = repoId,
                fileName = fileName,
                downloadUrl = downloadUrl,
                localPath = destFile.absolutePath,
                totalBytes = expectedBytes,
                downloadedBytes = File("${destFile.absolutePath}.part").takeIf { it.exists() }?.length() ?: 0L,
                status = ModelDownloadWorker.STATUS_QUEUED,
                sha256Expected = expectedSha256,
                workRequestId = request.id.toString()
            )
        )

        WorkManager.getInstance(context).enqueueUniqueWork(
            downloadId,
            ExistingWorkPolicy.REPLACE,
            request
        )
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
            val displayName = if (history.repoId.startsWith("ollama/")) {
                history.repoId.removePrefix("ollama/")
            } else {
                history.repoId.substringAfterLast('/')
            }
            val input = Data.Builder()
                .putString(ModelDownloadWorker.KEY_DOWNLOAD_ID, history.id)
                .putString(ModelDownloadWorker.KEY_REPO_ID, history.repoId)
                .putString(ModelDownloadWorker.KEY_FILE_NAME, history.fileName)
                .putString(ModelDownloadWorker.KEY_DOWNLOAD_URL, history.downloadUrl)
                .putString(ModelDownloadWorker.KEY_LOCAL_PATH, history.localPath)
                .putString(ModelDownloadWorker.KEY_EXPECTED_SHA256, history.sha256Expected)
                .putLong(ModelDownloadWorker.KEY_EXPECTED_BYTES, history.totalBytes)
                .putString(ModelDownloadWorker.KEY_DISPLAY_NAME, displayName)
                .putString(ModelDownloadWorker.KEY_QUANTIZATION, inferredQuant)
                .putBoolean(ModelDownloadWorker.KEY_SUPPORTS_GPU, !isGguf)
                .putBoolean(ModelDownloadWorker.KEY_IS_COMPANION_FILE, HuggingFaceCompatibilityFilter.isMmprojFile(history.fileName))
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
            if (parent.isDirectory && parent != modelsDir) {
                val remainingPrimaryModels = parent.listFiles()?.any { candidate ->
                    candidate.isFile &&
                        (candidate.name.endsWith(".gguf", ignoreCase = true) ||
                            candidate.name.endsWith(".litertlm", ignoreCase = true)) &&
                        !HuggingFaceCompatibilityFilter.isMmprojFile(candidate.name)
                } ?: false
                if (!remainingPrimaryModels) {
                    parent.listFiles()?.forEach { orphan ->
                        if (orphan.isFile && HuggingFaceCompatibilityFilter.isMmprojFile(orphan.name)) {
                            orphan.delete()
                            File("${orphan.absolutePath}.part").delete()
                        }
                    }
                }
                if (parent.listFiles().isNullOrEmpty()) {
                    parent.delete()
                }
            }
        }
        database.downloadedModelDao().deleteByRepoId(entity.repoId)
    }

    suspend fun deleteDownloadHistoryEntry(history: DownloadHistoryEntity) = withContext(Dispatchers.IO) {
        val isActive = history.status == ModelDownloadWorker.STATUS_QUEUED ||
            history.status == ModelDownloadWorker.STATUS_DOWNLOADING ||
            history.status == ModelDownloadWorker.STATUS_VERIFYING
        if (isActive) {
            history.workRequestId?.let { uuidStr ->
                runCatching { WorkManager.getInstance(context).cancelWorkById(UUID.fromString(uuidStr)) }
            }
        }
        if (history.status != ModelDownloadWorker.STATUS_COMPLETED) {
            File("${history.localPath}.part").delete()
        }
        database.downloadHistoryDao().deleteById(history.id)
    }

    suspend fun clearDownloadHistory(): Int = withContext(Dispatchers.IO) {
        val inactive = database.downloadHistoryDao().getInactiveOnce()
        inactive.forEach { entry ->
            if (entry.status != ModelDownloadWorker.STATUS_COMPLETED) {
                File("${entry.localPath}.part").delete()
            }
        }
        database.downloadHistoryDao().deleteInactive()
        inactive.size
    }

    private data class ApiPageOutcome(
        val dtos: List<HfModelSummaryDto>,
        val nextUrl: String?,
        val error: Throwable? = null
    )

    private suspend fun fetchApiPage(
        search: String?,
        pipelineTag: String?,
        filterTag: String?,
        sort: String,
        limit: Int,
        authHeader: String?,
        enforceUnder7B: Boolean
    ): ApiPageOutcome {
        return try {
            val response = hfApi.service.searchModels(
                search = search,
                pipelineTag = pipelineTag,
                filter = filterTag,
                sort = sort,
                direction = "-1",
                limit = limit,
                full = true,
                authHeader = authHeader
            )
            if (!response.isSuccessful) {
                return ApiPageOutcome(
                    dtos = emptyList(),
                    nextUrl = null,
                    error = IllegalStateException("Hugging Face HTTP ${response.code()}: ${response.message()}")
                )
            }
            val rawDtos = response.body().orEmpty()
            val dtos = if (enforceUnder7B) {
                rawDtos.filter { dto ->
                    val parsedParams = extractQuickParamBillions(dto)
                    parsedParams == null || parsedParams < 7.05
                }
            } else {
                rawDtos
            }
            val nextUrl = HuggingFaceApiClient.extractNextPageUrl(response.headers()["Link"])
            ApiPageOutcome(dtos = dtos, nextUrl = nextUrl)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ApiPageOutcome(dtos = emptyList(), nextUrl = null, error = t)
        }
    }

    private suspend fun fetchApiPageByUrl(url: String, authHeader: String?): ApiPageOutcome {
        return try {
            val response = hfApi.service.getModelsByUrl(url = url, authHeader = authHeader)
            if (!response.isSuccessful) {
                return ApiPageOutcome(
                    dtos = emptyList(),
                    nextUrl = null,
                    error = IllegalStateException("Hugging Face HTTP ${response.code()}: ${response.message()}")
                )
            }
            val dtos = response.body().orEmpty()
            val nextUrl = HuggingFaceApiClient.extractNextPageUrl(response.headers()["Link"])
            ApiPageOutcome(dtos = dtos, nextUrl = nextUrl)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ApiPageOutcome(dtos = emptyList(), nextUrl = null, error = t)
        }
    }

    private suspend fun hydrateDtosWithTree(
        dtos: List<HfModelSummaryDto>,
        authHeader: String?,
        offlineMode: Boolean,
        forceRefresh: Boolean
    ): List<HfModelSummaryDto> = coroutineScope {
        val semaphore = Semaphore(TREE_CONCURRENCY_LIMIT)
        dtos.map { dto ->
            async {
                val hasRunnableSizes = dto.siblings.any { sibling ->
                    val lower = sibling.rfilename.lowercase(Locale.US)
                    val isRunnable = (lower.endsWith(".gguf") || lower.endsWith(".litertlm")) &&
                        !HuggingFaceCompatibilityFilter.isMmprojFile(lower) &&
                        !HuggingFaceCompatibilityFilter.isSplitGgufFile(lower)
                    val sz = sibling.lfs?.size ?: sibling.size ?: 0L
                    isRunnable && sz > 0L
                }
                if (!forceRefresh && hasRunnableSizes) {
                    return@async dto
                }
                if (!forceRefresh) {
                    getValidTreeCache(dto.id, allowExpired = offlineMode)?.let { cachedTree ->
                        if (cachedTree.entries.isNotEmpty()) {
                            return@async mergeDtoWithTree(dto, cachedTree.entries)
                        }
                    }
                }
                if (offlineMode) return@async dto

                val treeEntries = semaphore.withPermit {
                    fetchTreeEntriesCached(dto.id, authHeader, forceRefresh)
                }
                if (!treeEntries.isNullOrEmpty()) {
                    mergeDtoWithTree(dto, treeEntries)
                } else {
                    dto
                }
            }
        }.awaitAll()
    }

    private suspend fun fetchTreeEntriesCached(
        repoId: String,
        authHeader: String?,
        forceRefresh: Boolean
    ): List<HfTreeEntryDto>? {
        if (!forceRefresh) {
            getValidTreeCache(repoId, allowExpired = false)?.let { return it.entries }
        }
        return try {
            val response = hfApi.service.getModelTree(
                repoId = repoId,
                recursive = true,
                authHeader = authHeader
            )
            if (!response.isSuccessful) return null
            val entries = response.body().orEmpty()
                .filter { it.type.equals("file", ignoreCase = true) && it.path.isNotBlank() }
            if (entries.isNotEmpty()) {
                saveTreeCache(
                    HfCachedTreeEntry(
                        repoId = repoId,
                        cachedAtMs = System.currentTimeMillis(),
                        entries = entries
                    )
                )
            }
            entries
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private fun mergeDtoWithTree(
        dto: HfModelSummaryDto,
        treeEntries: List<HfTreeEntryDto>
    ): HfModelSummaryDto {
        val fileSiblings = treeEntries
            .filter { it.type.equals("file", ignoreCase = true) && it.path.isNotBlank() }
            .map { entry ->
                val resolvedSize = entry.lfs?.size ?: entry.size
                val resolvedSha = entry.lfs?.sha256 ?: entry.lfs?.oid
                HfSiblingDto(
                    rfilename = entry.path,
                    size = resolvedSize,
                    lfs = if (resolvedSize != null || resolvedSha != null) {
                        HfLfsDto(sha256 = resolvedSha, oid = entry.lfs?.oid, size = resolvedSize)
                    } else null
                )
            }
        return if (fileSiblings.isNotEmpty()) dto.copy(siblings = fileSiblings) else dto
    }

    private fun analyzeAndSortDtos(
        dtos: List<HfModelSummaryDto>,
        query: ModelSearchQuery,
        hardware: DeviceHardwareSnapshot,
        downloadedIds: Set<String>,
        isCached: Boolean
    ): List<HfDiscoveredModel> {
        val analyzed = dtos
            .distinctBy { it.id }
            .filter { dto -> filter.isTextGenGgufOrLiteRtCandidate(dto) }
            .mapNotNull { dto ->
                val cachedDetail = getValidDetailCache(dto.id, allowExpired = true)
                val baseDto = if (dto.siblings.any { (it.lfs?.size ?: it.size ?: 0L) > 0L }) {
                    dto
                } else {
                    cachedDetail?.dto ?: dto
                }
                runCatching {
                    filter.analyzeModel(
                        dto = baseDto,
                        hardware = hardware,
                        downloadedRepoIds = downloadedIds,
                        readmeExcerpt = cachedDetail?.readmeExcerpt,
                        isCachedResult = isCached || cachedDetail != null
                    )
                }.getOrNull()
            }

        val filtered = analyzed
            .filter { model ->
                // When Uncensored chip is active, keep only repos fitting device & matching uncensored filter;
                // otherwise show supported 1B-5B first, other supported next, and unsupported text-gen models last with reason.
                if (query.uncensoredOnly) {
                    filter.isDiscoverableAndCompatible(model) && filter.matchesFilter(model, query)
                } else {
                    filter.matchesFilter(model, query)
                }
            }
            .distinctBy { it.repoId }

        return sortDiscoveredModels(filtered, query.sortOption)
    }

    private fun sortDiscoveredModels(
        models: List<HfDiscoveredModel>,
        sortOption: ModelSortOption
    ): List<HfDiscoveredModel> {
        val primaryBucket = compareBy<HfDiscoveredModel> { filter.searchRankBucket(it) }
        val secondary = when (sortOption) {
            ModelSortOption.DOWNLOADS -> compareByDescending<HfDiscoveredModel> { it.downloads }
            ModelSortOption.LIKES -> compareByDescending<HfDiscoveredModel> { it.likes }
            ModelSortOption.TRENDING -> compareByDescending<HfDiscoveredModel> { it.trendingScore ?: -1.0 }
                .thenByDescending { it.likes }
                .thenByDescending { it.downloads }
            ModelSortOption.RECENT -> compareByDescending<HfDiscoveredModel> { it.lastModified.orEmpty() }
                .thenByDescending { it.downloads }
        }
        return models.sortedWith(primaryBucket.thenComparing(secondary))
    }

    private fun extractQuickParamBillions(dto: HfModelSummaryDto): Double? {
        dto.gguf?.total?.takeIf { it > 0L }?.let { return it / 1_000_000_000.0 }
        dto.safetensors?.total?.takeIf { it > 0L }?.let { return it / 1_000_000_000.0 }
        val bMatch = Regex("""(?:^|[-_/\s.])(\d+(?:\.\d+)?)\s*[bB](?=$|[-_.\s/])""").find(dto.id)
        bMatch?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it }
        val mMatch = Regex("""(?:^|[-_/\s.])(\d+(?:\.\d+)?)\s*[mM](?=$|[-_.\s/])""").find(dto.id)
        mMatch?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it / 1000.0 }
        return null
    }

    private fun buildSearchCacheKey(query: ModelSearchQuery): String {
        return "${query.query.trim().lowercase()}|${query.familyFilter.name}|u=${query.uncensoredOnly}|${query.sortOption.name}|${query.taskFilter.trim().lowercase()}"
    }

    private fun cacheFileFor(prefix: String, key: String): File {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(24)
        return File(cacheDir, "${prefix}_$hash.json")
    }

    private fun getValidSearchCache(cacheKey: String, allowExpired: Boolean): HfCachedSearchEntry? {
        val now = System.currentTimeMillis()
        searchMemoryCache[cacheKey]?.let { entry ->
            if (allowExpired || now - entry.cachedAtMs <= SEARCH_CACHE_TTL_MS) return entry
        }
        val file = cacheFileFor("search", cacheKey)
        if (!file.exists()) return null
        val diskEntry = runCatching { searchEntryAdapter.fromJson(file.readText()) }.getOrNull() ?: return null
        if (!allowExpired && now - diskEntry.cachedAtMs > SEARCH_CACHE_TTL_MS) return null
        searchMemoryCache[cacheKey] = diskEntry
        return diskEntry
    }

    private fun saveSearchCache(entry: HfCachedSearchEntry) {
        searchMemoryCache[entry.cacheKey] = entry
        runCatching {
            cacheFileFor("search", entry.cacheKey).writeText(searchEntryAdapter.toJson(entry))
            pruneOldCacheFiles()
        }
    }

    private fun getValidDetailCache(repoId: String, allowExpired: Boolean): HfCachedDetailEntry? {
        val now = System.currentTimeMillis()
        detailMemoryCache[repoId]?.let { entry ->
            if (allowExpired || now - entry.cachedAtMs <= DETAIL_CACHE_TTL_MS) return entry
        }
        val file = cacheFileFor("detail", repoId)
        if (!file.exists()) return null
        val diskEntry = runCatching { detailEntryAdapter.fromJson(file.readText()) }.getOrNull() ?: return null
        if (!allowExpired && now - diskEntry.cachedAtMs > DETAIL_CACHE_TTL_MS) return null
        detailMemoryCache[repoId] = diskEntry
        return diskEntry
    }

    private fun saveDetailCache(entry: HfCachedDetailEntry) {
        detailMemoryCache[entry.repoId] = entry
        runCatching {
            cacheFileFor("detail", entry.repoId).writeText(detailEntryAdapter.toJson(entry))
            pruneOldCacheFiles()
        }
    }

    private fun getValidTreeCache(repoId: String, allowExpired: Boolean): HfCachedTreeEntry? {
        val now = System.currentTimeMillis()
        treeMemoryCache[repoId]?.let { entry ->
            if (allowExpired || now - entry.cachedAtMs <= DETAIL_CACHE_TTL_MS) return entry
        }
        val file = cacheFileFor("tree", repoId)
        if (!file.exists()) return null
        val diskEntry = runCatching { treeEntryAdapter.fromJson(file.readText()) }.getOrNull() ?: return null
        if (!allowExpired && now - diskEntry.cachedAtMs > DETAIL_CACHE_TTL_MS) return null
        treeMemoryCache[repoId] = diskEntry
        return diskEntry
    }

    private fun saveTreeCache(entry: HfCachedTreeEntry) {
        treeMemoryCache[entry.repoId] = entry
        runCatching {
            cacheFileFor("tree", entry.repoId).writeText(treeEntryAdapter.toJson(entry))
            pruneOldCacheFiles()
        }
    }

    private fun pruneOldCacheFiles() {
        val files = cacheDir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        if (files.size > MAX_DISK_CACHE_FILES) {
            files.drop(MAX_DISK_CACHE_FILES).forEach { it.delete() }
        }
    }

    companion object {
        private const val SEARCH_CACHE_TTL_MS = 15L * 60L * 1000L
        private const val DETAIL_CACHE_TTL_MS = 30L * 60L * 1000L
        private const val MAX_DISK_CACHE_FILES = 120
        private const val PAGE_LIMIT_GGUF = 25
        private const val PAGE_LIMIT_LITERT = 20
        private const val PAGE_LIMIT_UNCENSORED = 15
        private const val TREE_CONCURRENCY_LIMIT = 6
    }
}
