package com.example.speech.models

import com.example.speech.core.TtsRuntimeKind
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * Detected role of an individual file inside a Hugging Face TTS repository.
 */
enum class TtsArtifactRole(val label: String) {
    ONNX_MODEL("ONNX Model"),
    GGUF_MODEL("GGUF Model"),
    CONFIG("Config"),
    TOKENIZER("Tokenizer / Phonemes"),
    VOICE_DATA("Voice Pack / Embeddings"),
    METADATA("Metadata"),
    OTHER("Other")
}

/**
 * Verified descriptor for a single file inside a TTS repository tree.
 */
data class TtsRepoFile(
    val path: String,
    val sizeBytes: Long?,
    val sha256: String?,
    val role: TtsArtifactRole,
    val isRequired: Boolean
) {
    val fileName: String
        get() = path.substringAfterLast('/')
}

/**
 * Result of inspecting a live Hugging Face TTS repository (no invented metadata).
 */
data class TtsInspectedRepo(
    val repoId: String,
    val displayName: String,
    val author: String?,
    val category: TtsModelCategory,
    val runtimeKind: TtsRuntimeKind,
    val description: String,
    val license: String?,
    val tags: List<String>,
    val languages: List<String>,
    val isGated: Boolean,
    val downloads: Long,
    val likes: Long,
    val files: List<TtsRepoFile>,
    val downloadFiles: List<TtsRepoFile>,
    val verifiedTotalSizeBytes: Long?,
    val hasCompleteSizes: Boolean,
    val hasSha256Checksums: Boolean,
    val hasOnnxWeights: Boolean,
    val hasGgufWeights: Boolean,
    val hasConfigFile: Boolean,
    val hasTokenizerOrPhonemizer: Boolean,
    val hasVoicePack: Boolean,
    val compatibilityStatus: TtsCompatibilityStatus,
    val compatibilityReason: String
) {
    val modelId: String
        get() = TTSModelVerifier.modelIdForRepo(repoId)

    fun toMetadata(
        installState: TtsModelInstallState = TtsModelInstallState.NOT_INSTALLED,
        downloadProgress: Float? = null,
        downloadedBytes: Long = 0L,
        sha256Verified: Boolean = false,
        errorMessage: String? = null
    ): TTSModelMetadata {
        return TTSModelMetadata(
            id = modelId,
            repoId = repoId,
            displayName = displayName,
            category = category,
            runtimeKind = runtimeKind,
            description = description,
            verificationStatus = TtsMetadataVerificationStatus.HF_VERIFIED,
            installState = installState,
            compatibilityStatus = compatibilityStatus,
            compatibilityReason = compatibilityReason,
            verifiedSizeBytes = verifiedTotalSizeBytes,
            estimatedRamBytes = null, // Never fabricated before runtime adapter profiling
            voiceCount = null,        // Never guessed from repo name or file count
            languages = languages,
            license = license,
            qualityBadge = when {
                hasOnnxWeights && hasVoicePack -> "ONNX + Voices"
                hasOnnxWeights -> "ONNX"
                hasGgufWeights -> "GGUF"
                else -> null
            },
            sha256Verified = sha256Verified,
            downloadProgress = downloadProgress,
            downloadedBytes = downloadedBytes,
            errorMessage = errorMessage
        )
    }

    fun manifestToJson(): String {
        val arr = JSONArray()
        downloadFiles.forEach { f ->
            val obj = JSONObject()
                .put("path", f.path)
                .put("role", f.role.name)
                .put("required", f.isRequired)
            if (f.sizeBytes != null) obj.put("sizeBytes", f.sizeBytes)
            if (!f.sha256.isNullOrBlank()) obj.put("sha256", f.sha256)
            arr.put(obj)
        }
        return arr.toString()
    }
}

/**
 * Outcome of verifying an installed or freshly downloaded TTS model directory.
 */
data class TtsVerificationResult(
    val isComplete: Boolean,
    val offlineReady: Boolean,
    val allChecksumsVerified: Boolean,
    val anyChecksumVerified: Boolean,
    val missingFiles: List<String>,
    val mismatchedChecksumFiles: List<String>,
    val corruptedSizeFiles: List<String>,
    val verifiedTotalBytes: Long,
    val summary: String
)

/**
 * Real SHA-256 verification, path-traversal protection, required-file checking,
 * and private-storage install/uninstall helper for TTS models.
 */
object TTSModelVerifier {

    const val TTS_MODELS_DIR_NAME = "tts_models"
    private val VALID_REPO_ID_REGEX = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")
    private val SAFE_ID_REGEX = Regex("[^A-Za-z0-9._-]")
    private val HEX_64_REGEX = Regex("^[0-9a-fA-F]{64}$")

    fun isValidRepoId(raw: String): Boolean = VALID_REPO_ID_REGEX.matches(raw.trim())

    fun normalizeRepoId(raw: String): String? {
        val cleaned = raw.trim()
            .removePrefix("https://huggingface.co/")
            .removePrefix("http://huggingface.co/")
            .removePrefix("huggingface.co/")
            .trim('/')
            .substringBefore("/tree/")
            .substringBefore("/blob/")
            .substringBefore("/resolve/")
        return cleaned.takeIf { isValidRepoId(it) }
    }

    fun modelIdForRepo(repoId: String): String {
        val safe = repoId.trim().replace('/', '_').replace(SAFE_ID_REGEX, "_")
        return "hf_$safe"
    }

    fun installDirFor(baseModelsDir: File, repoId: String): File {
        val safeFolder = repoId.trim().replace('/', '_').replace(SAFE_ID_REGEX, "_")
        val resolved = File(baseModelsDir, safeFolder).canonicalFile
        val rootCanonical = baseModelsDir.canonicalFile
        require(resolved.path.startsWith(rootCanonical.path + File.separator)) {
            "Rejected unsafe install path for repo: $repoId"
        }
        return resolved
    }

    /**
     * Resolves a repository-relative path inside `installDir`, rejecting any `..`,
     * absolute paths, or symlink escapes outside `installDir`.
     */
    fun resolveSafeFile(installDir: File, relativePath: String): File {
        require(relativePath.isNotBlank()) { "Repository file path must not be blank." }
        require(!relativePath.startsWith("/") && !relativePath.startsWith("\\")) {
            "Rejected absolute repository file path: $relativePath"
        }
        val normalizedSegments = relativePath.replace('\\', '/').split('/')
        require(normalizedSegments.none { it == ".." || it.isEmpty() || it == "." }) {
            "Rejected unsafe repository file path: $relativePath"
        }
        val rootCanonical = installDir.canonicalFile
        val targetCanonical = File(rootCanonical, normalizedSegments.joinToString(File.separator)).canonicalFile
        require(targetCanonical.path.startsWith(rootCanonical.path + File.separator)) {
            "Path escapes private TTS directory: $relativePath"
        }
        return targetCanonical
    }

    fun computeSha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(Locale.US, it) }
    }

    fun verifyFileSha256(file: File, expectedHex: String): Boolean {
        val trimmed = expectedHex.trim()
        if (!HEX_64_REGEX.matches(trimmed) || !file.isFile) return false
        return computeSha256Hex(file).equals(trimmed, ignoreCase = true)
    }

    fun parseManifestJson(manifestJson: String): List<TtsRepoFile> {
        if (manifestJson.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(manifestJson)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val path = obj.optString("path").takeIf { it.isNotBlank() } ?: continue
                    val roleName = obj.optString("role")
                    val role = runCatching { TtsArtifactRole.valueOf(roleName) }
                        .getOrDefault(TtsArtifactRole.OTHER)
                    val sizeBytes = if (obj.has("sizeBytes") && !obj.isNull("sizeBytes")) {
                        obj.optLong("sizeBytes")
                    } else null
                    val sha256 = if (obj.has("sha256") && !obj.isNull("sha256")) {
                        obj.optString("sha256").takeIf { it.isNotBlank() }
                    } else null
                    val required = obj.optBoolean("required", true)
                    add(TtsRepoFile(path = path, sizeBytes = sizeBytes, sha256 = sha256, role = role, isRequired = required))
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Verifies all files listed in a model manifest on disk using exact size checks and
     * real SHA-256 hashing wherever Hugging Face provides an LFS/tree checksum.
     */
    fun verifyInstalledModel(
        installDir: File,
        manifestFiles: List<TtsRepoFile>
    ): TtsVerificationResult {
        if (!installDir.isDirectory || manifestFiles.isEmpty()) {
            return TtsVerificationResult(
                isComplete = false,
                offlineReady = false,
                allChecksumsVerified = false,
                anyChecksumVerified = false,
                missingFiles = manifestFiles.filter { it.isRequired }.map { it.path },
                mismatchedChecksumFiles = emptyList(),
                corruptedSizeFiles = emptyList(),
                verifiedTotalBytes = 0L,
                summary = if (manifestFiles.isEmpty()) "Manifest is empty." else "Install directory is missing."
            )
        }

        val missing = mutableListOf<String>()
        val mismatchedSha = mutableListOf<String>()
        val corruptedSize = mutableListOf<String>()
        var totalBytes = 0L
        var filesWithExpectedSha = 0
        var filesPassingSha = 0

        for (entry in manifestFiles) {
            val file = runCatching { resolveSafeFile(installDir, entry.path) }.getOrNull()
            if (file == null || !file.isFile || file.length() <= 0L) {
                if (entry.isRequired) missing.add(entry.path)
                continue
            }

            if (entry.sizeBytes != null && entry.sizeBytes > 0L && file.length() != entry.sizeBytes) {
                corruptedSize.add(entry.path)
                continue
            }

            if (!entry.sha256.isNullOrBlank()) {
                filesWithExpectedSha++
                if (verifyFileSha256(file, entry.sha256)) {
                    filesPassingSha++
                } else {
                    mismatchedSha.add(entry.path)
                    continue
                }
            }

            totalBytes += file.length()
        }

        val isComplete = missing.isEmpty() && corruptedSize.isEmpty() && mismatchedSha.isEmpty()
        val allVerified = isComplete && filesWithExpectedSha == manifestFiles.size && filesWithExpectedSha > 0
        val anyVerified = filesPassingSha > 0
        val summary = when {
            missing.isNotEmpty() -> "Missing ${missing.size} required file(s)."
            corruptedSize.isNotEmpty() -> "Size mismatch in ${corruptedSize.size} file(s)."
            mismatchedSha.isNotEmpty() -> "SHA-256 mismatch in ${mismatchedSha.size} file(s)."
            allVerified -> "All files complete & SHA-256 verified."
            anyVerified -> "Complete ($filesPassingSha/$filesWithExpectedSha checksums verified; non-LFS files checked by size)."
            else -> "Files present locally (no upstream SHA-256 provided)."
        }

        return TtsVerificationResult(
            isComplete = isComplete,
            offlineReady = isComplete,
            allChecksumsVerified = allVerified,
            anyChecksumVerified = anyVerified,
            missingFiles = missing,
            mismatchedChecksumFiles = mismatchedSha,
            corruptedSizeFiles = corruptedSize,
            verifiedTotalBytes = totalBytes,
            summary = summary
        )
    }

    /**
     * Safely removes a model's private directory, refusing to delete anything outside `baseModelsDir`.
     */
    fun uninstallModelDirectory(baseModelsDir: File, installDirPath: String): Boolean {
        return runCatching {
            val rootCanonical = baseModelsDir.canonicalFile
            val targetCanonical = File(installDirPath).canonicalFile
            if (!targetCanonical.path.startsWith(rootCanonical.path + File.separator)) {
                return false
            }
            if (!targetCanonical.exists()) return true
            targetCanonical.deleteRecursively()
        }.getOrDefault(false)
    }
}
