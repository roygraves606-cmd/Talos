package com.example.speech.models

import com.example.speech.core.TtsRuntimeKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Coordinates installed TTS model packs stored in `tts_models.db`, re-verifies files on demand,
 * manages active model selection independently from LLMs, and handles safe uninstalls.
 */
class TTSModelManager(
    private val database: TtsModelsDatabase,
    private val downloader: TTSModelDownloader
) {
    private val installedDao: TtsInstalledModelDao = database.installedModelDao()

    val installedEntities: Flow<List<InstalledTtsModelEntity>> = installedDao.observeAll()
    val downloadTasks: Flow<List<TtsDownloadTaskEntity>> = downloader.downloadTasks

    val installedMetadata: Flow<List<TTSModelMetadata>> = installedEntities.map { entities ->
        entities.map { it.toMetadata() }
    }

    suspend fun selectActiveModel(modelId: String?) {
        withContext(Dispatchers.IO) {
            installedDao.setActiveModel(modelId)
        }
    }

    suspend fun updateInstalledEntity(entity: InstalledTtsModelEntity) {
        withContext(Dispatchers.IO) {
            installedDao.upsert(entity)
        }
    }

    suspend fun verifyInstalled(modelId: String): Result<TtsVerificationResult> = withContext(Dispatchers.IO) {
        runCatching {
            val entity = installedDao.getById(modelId)
                ?: error("TTS model is not installed.")
            val manifest = TTSModelVerifier.parseManifestJson(entity.manifestJson)
            val result = TTSModelVerifier.verifyInstalledModel(File(entity.installDirPath), manifest)
            installedDao.upsert(
                entity.copy(
                    totalSizeBytes = if (result.verifiedTotalBytes > 0L) result.verifiedTotalBytes else entity.totalSizeBytes,
                    sha256AllVerified = result.allChecksumsVerified,
                    sha256PartialVerified = result.anyChecksumVerified,
                    offlineReady = result.offlineReady
                )
            )
            result
        }
    }

    suspend fun uninstallModel(modelId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val entity = installedDao.getById(modelId) ?: return@runCatching
            TTSModelVerifier.uninstallModelDirectory(downloader.ttsModelsDir, entity.installDirPath)
            installedDao.deleteById(modelId)
        }
    }

    private fun InstalledTtsModelEntity.toMetadata(): TTSModelMetadata {
        val category = runCatching { TtsModelCategory.valueOf(categoryName) }
            .getOrDefault(TtsModelCategory.CUSTOM_HF)
        val runtime = runCatching { TtsRuntimeKind.valueOf(runtimeKindName) }
            .getOrDefault(TtsRuntimeKind.UNKNOWN)
        val state = when {
            isActive && offlineReady -> TtsModelInstallState.ACTIVE
            offlineReady && sha256AllVerified -> TtsModelInstallState.INSTALLED_READY
            offlineReady -> TtsModelInstallState.INSTALLED_UNVERIFIED
            else -> TtsModelInstallState.FAILED
        }
        val langs = languagesCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val accents = accentsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val compatStatus = if (offlineReady) TtsCompatibilityStatus.COMPATIBLE else TtsCompatibilityStatus.INCOMPATIBLE
        val compatReason = if (offlineReady) {
            "Verified offline files stored in private storage. Tap Use / Load to activate runtime."
        } else {
            "Installed files failed verification — tap Verify SHA-256 or Remove."
        }

        return TTSModelMetadata(
            id = id,
            repoId = repoId,
            displayName = displayName,
            category = category,
            runtimeKind = runtime,
            description = compatReason,
            verificationStatus = TtsMetadataVerificationStatus.HF_VERIFIED,
            installState = state,
            compatibilityStatus = compatStatus,
            compatibilityReason = compatReason,
            verifiedSizeBytes = totalSizeBytes,
            estimatedRamBytes = null,
            voiceCount = voiceCount,
            languages = langs,
            accents = accents,
            license = license,
            sha256Verified = sha256AllVerified,
            downloadedBytes = totalSizeBytes
        )
    }
}
