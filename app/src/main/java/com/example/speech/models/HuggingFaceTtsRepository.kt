package com.example.speech.models

import com.example.huggingface.HfModelSummaryDto
import com.example.huggingface.HfTreeEntryDto
import com.example.huggingface.HuggingFaceApiClient
import com.example.speech.core.TtsRuntimeKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

data class TtsRepoSearchPage(
    val repos: List<TtsInspectedRepo>,
    val nextPageUrl: String?,
    val query: String
)

/**
 * Public Hugging Face TTS discovery & repository inspection client.
 *
 * Reuses the existing [HuggingFaceApiClient] HTTP stack without touching the LLM
 * compatibility filter or LLM repository cache. All unknown fields (RAM estimate,
 * voice count, missing LFS sizes) stay `null` until actually verified.
 */
class HuggingFaceTtsRepository(
    private val apiClient: HuggingFaceApiClient,
    private val tokenProvider: () -> String? = { null }
) {

    private fun authHeader(): String? {
        val token = runCatching { tokenProvider() }.getOrNull()?.trim()
        return if (!token.isNullOrEmpty()) "Bearer $token" else null
    }

    /**
     * Searches public Hugging Face models tagged `text-to-speech` (or fetches the next page
     * via the `Link: rel="next"` header returned by Hugging Face).
     */
    suspend fun searchTtsModels(
        query: String = "",
        category: TtsModelCategory? = null,
        limit: Int = 20,
        nextPageUrl: String? = null
    ): Result<TtsRepoSearchPage> = withContext(Dispatchers.IO) {
        runCatching {
            val effectiveQuery = buildEffectiveQuery(query, category)
            val response = if (!nextPageUrl.isNullOrBlank()) {
                apiClient.service.getModelsByUrl(
                    url = nextPageUrl,
                    authHeader = authHeader()
                )
            } else {
                apiClient.service.searchModels(
                    search = effectiveQuery.ifBlank { null },
                    pipelineTag = "text-to-speech",
                    sort = "downloads",
                    direction = "-1",
                    limit = limit.coerceIn(1, 50),
                    full = true,
                    authHeader = authHeader()
                )
            }

            if (!response.isSuccessful) {
                error("Hugging Face search failed (HTTP ${response.code()}): ${response.message()}")
            }

            val dtos = response.body().orEmpty()
            val parsedNext = HuggingFaceApiClient.extractNextPageUrl(response.headers()["Link"])
            val repos = dtos
                .filter { !it.private }
                .map { dto -> summarizeFromDto(dto) }

            TtsRepoSearchPage(
                repos = repos,
                nextPageUrl = parsedNext,
                query = effectiveQuery
            )
        }
    }

    /**
     * Performs a full live inspection of a specific Hugging Face repo ID (`owner/name`):
     * - validates repo ID format (accepts raw HF URLs or `owner/name`)
     * - fetches `/api/models/{repoId}?blobs=true`
     * - fetches recursive `/api/models/{repoId}/tree/main?recursive=true`
     * - classifies ONNX / GGUF / config / tokenizer / voice files
     * - calculates exact verified byte sizes (never inventing missing sizes)
     * - gates Android compatibility honestly based on detected artifacts
     */
    suspend fun inspectRepository(rawRepoId: String): Result<TtsInspectedRepo> = withContext(Dispatchers.IO) {
        runCatching {
            val repoId = TTSModelVerifier.normalizeRepoId(rawRepoId)
                ?: error("Enter a valid Hugging Face repo ID like owner/model-name.")
            val auth = authHeader()
            val details = apiClient.service.getModelDetails(
                repoId = repoId,
                blobs = true,
                authHeader = auth
            )
            val treeEntries = runCatching {
                val res = apiClient.service.getModelTree(
                    repoId = repoId,
                    recursive = true,
                    authHeader = auth
                )
                if (res.isSuccessful) res.body().orEmpty() else emptyList()
            }.getOrDefault(emptyList())

            inspectFromDtos(details, treeEntries)
        }
    }

    internal fun inspectFromDtos(
        dto: HfModelSummaryDto,
        treeEntries: List<HfTreeEntryDto>
    ): TtsInspectedRepo {
        val repoFiles = if (treeEntries.isNotEmpty()) {
            treeEntries
                .filter { it.type.equals("file", ignoreCase = true) && it.path.isNotBlank() }
                .map { entry ->
                    val size = entry.lfs?.size ?: entry.size
                    val sha = entry.lfs?.sha256?.takeIf { it.isNotBlank() }
                        ?: entry.lfs?.oid?.removePrefix("sha256:")?.takeIf { it.length == 64 }
                    val role = classifyArtifactRole(entry.path)
                    TtsRepoFile(
                        path = entry.path,
                        sizeBytes = size?.takeIf { it >= 0L },
                        sha256 = sha,
                        role = role,
                        isRequired = isRequiredRole(role, entry.path)
                    )
                }
        } else {
            dto.siblings.map { sib ->
                val size = sib.lfs?.size ?: sib.size
                val sha = sib.lfs?.sha256?.takeIf { it.isNotBlank() }
                    ?: sib.lfs?.oid?.removePrefix("sha256:")?.takeIf { it.length == 64 }
                val role = classifyArtifactRole(sib.rfilename)
                TtsRepoFile(
                    path = sib.rfilename,
                    sizeBytes = size?.takeIf { it >= 0L },
                    sha256 = sha,
                    role = role,
                    isRequired = isRequiredRole(role, sib.rfilename)
                )
            }
        }

        val downloadCandidates = selectDownloadableFiles(repoFiles)
        val hasCompleteSizes = downloadCandidates.isNotEmpty() && downloadCandidates.all { it.sizeBytes != null }
        val verifiedTotalSize = when {
            downloadCandidates.isEmpty() -> null
            hasCompleteSizes -> downloadCandidates.sumOf { it.sizeBytes ?: 0L }
            downloadCandidates.any { (it.sizeBytes ?: 0L) > 0L } -> downloadCandidates.sumOf { it.sizeBytes ?: 0L }
            else -> null
        }

        val hasOnnx = repoFiles.any { it.role == TtsArtifactRole.ONNX_MODEL }
        val hasGguf = repoFiles.any { it.role == TtsArtifactRole.GGUF_MODEL }
        val hasConfig = repoFiles.any { it.role == TtsArtifactRole.CONFIG }
        val hasTokenizer = repoFiles.any { it.role == TtsArtifactRole.TOKENIZER }
        val hasVoices = repoFiles.any { it.role == TtsArtifactRole.VOICE_DATA }
        val hasSha = downloadCandidates.any { !it.sha256.isNullOrBlank() }

        val category = inferCategory(dto.id, dto.tags)
        val runtime = inferRuntimeKind(category, hasOnnx, hasGguf)
        val isGated = isGatedFlag(dto.gated)
        val license = extractLicense(dto)
        val languages = extractLanguageTags(dto.tags)

        val (compatStatus, compatReason) = evaluateCompatibility(
            isGated = isGated,
            hasOnnx = hasOnnx,
            hasGguf = hasGguf,
            hasConfig = hasConfig,
            hasCompleteSizes = hasCompleteSizes
        )

        val description = buildString {
            append(
                when {
                    hasOnnx && hasVoices -> "ONNX TTS repo with voice pack files detected."
                    hasOnnx -> "ONNX speech model files detected in repository."
                    hasGguf -> "GGUF model files detected (verify runtime adapter support)."
                    else -> "No ONNX or GGUF weights detected in repository tree."
                }
            )
            if (isGated) append(" Gated repo — Hugging Face token required.")
            if (!hasCompleteSizes && downloadCandidates.isNotEmpty()) {
                append(" Some file sizes were not reported by Hugging Face.")
            }
        }

        return TtsInspectedRepo(
            repoId = dto.id,
            displayName = dto.id.substringAfter('/').ifBlank { dto.id },
            author = dto.author ?: dto.id.substringBefore('/').takeIf { it != dto.id },
            category = category,
            runtimeKind = runtime,
            description = description,
            license = license,
            tags = dto.tags,
            languages = languages,
            isGated = isGated,
            downloads = dto.downloads,
            likes = dto.likes,
            files = repoFiles,
            downloadFiles = downloadCandidates,
            verifiedTotalSizeBytes = verifiedTotalSize,
            hasCompleteSizes = hasCompleteSizes,
            hasSha256Checksums = hasSha,
            hasOnnxWeights = hasOnnx,
            hasGgufWeights = hasGguf,
            hasConfigFile = hasConfig,
            hasTokenizerOrPhonemizer = hasTokenizer,
            hasVoicePack = hasVoices,
            compatibilityStatus = compatStatus,
            compatibilityReason = compatReason
        )
    }

    private fun summarizeFromDto(dto: HfModelSummaryDto): TtsInspectedRepo {
        val inspected = inspectFromDtos(dto, emptyList())
        return inspected.copy(
            compatibilityStatus = if (inspected.isGated) {
                TtsCompatibilityStatus.CAUTION
            } else {
                TtsCompatibilityStatus.UNKNOWN
            },
            compatibilityReason = if (inspected.isGated) {
                "Gated repository — inspect files and configure Hugging Face token before download."
            } else {
                "Tap Inspect to verify file tree, sizes, and SHA-256 checksums before downloading."
            }
        )
    }

    companion object {
        private val LANGUAGE_CODE_REGEX = Regex("^[a-z]{2}(-[A-Z]{2})?$")
        private val IGNORED_TAG_WORDS = setOf("en", "tts", "ai", "ml", "pt", "tf", "ja")

        fun buildEffectiveQuery(query: String, category: TtsModelCategory?): String {
            val trimmed = query.trim()
            if (trimmed.isNotBlank()) return trimmed
            return when (category) {
                TtsModelCategory.PHONON -> "phonon"
                TtsModelCategory.KITTEN_TTS -> "kitten tts"
                TtsModelCategory.KOKORO -> "kokoro"
                TtsModelCategory.SUPERTONIC -> "supertonic"
                else -> ""
            }
        }

        fun classifyArtifactRole(path: String): TtsArtifactRole {
            val lower = path.lowercase(Locale.US)
            val name = lower.substringAfterLast('/')
            return when {
                name.endsWith(".onnx") || name.endsWith(".onnx.data") -> TtsArtifactRole.ONNX_MODEL
                name.endsWith(".gguf") -> TtsArtifactRole.GGUF_MODEL
                (name.contains("voice") || lower.contains("/voices/") || lower.startsWith("voices/") ||
                    lower.contains("/voice_styles/") || lower.startsWith("voice_styles/")) &&
                    (name.endsWith(".bin") || name.endsWith(".pt") || name.endsWith(".npy") || name.endsWith(".npz") || name.endsWith(".json")) ->
                    TtsArtifactRole.VOICE_DATA
                (name.contains("speaker") || lower.contains("/speakers/") || lower.startsWith("speakers/")) &&
                    (name.endsWith(".bin") || name.endsWith(".json") || name.endsWith(".txt")) ->
                    TtsArtifactRole.VOICE_DATA
                name.contains("tokenizer") || name.contains("vocab") || name.contains("tokens") ||
                    name.contains("phoneme") || name.contains("lexicon") || name.contains("indexer") ||
                    name.endsWith(".dic") ->
                    TtsArtifactRole.TOKENIZER
                name.endsWith("config.json") || name.endsWith(".onnx.json") ||
                    name == "tts.json" || name == "model.json" || name == "configuration.json" ->
                    TtsArtifactRole.CONFIG
                name == "readme.md" || name == "license" || name == "license.md" || name == ".gitattributes" ->
                    TtsArtifactRole.METADATA
                else -> TtsArtifactRole.OTHER
            }
        }

        private fun isRequiredRole(role: TtsArtifactRole, path: String): Boolean {
            if (role == TtsArtifactRole.METADATA || role == TtsArtifactRole.OTHER) return false
            val lower = path.lowercase(Locale.US)
            if (lower.contains("sample") || lower.contains("example") || lower.contains("demo")) return false
            return true
        }

        fun selectDownloadableFiles(files: List<TtsRepoFile>): List<TtsRepoFile> {
            return files.filter { file ->
                file.role == TtsArtifactRole.ONNX_MODEL ||
                    file.role == TtsArtifactRole.GGUF_MODEL ||
                    file.role == TtsArtifactRole.CONFIG ||
                    file.role == TtsArtifactRole.TOKENIZER ||
                    file.role == TtsArtifactRole.VOICE_DATA
            }
        }

        fun inferCategory(repoId: String, tags: List<String>): TtsModelCategory {
            val haystack = (repoId + " " + tags.joinToString(" ")).lowercase(Locale.US)
            return when {
                "phonon" in haystack -> TtsModelCategory.PHONON
                "kitten" in haystack -> TtsModelCategory.KITTEN_TTS
                "kokoro" in haystack -> TtsModelCategory.KOKORO
                "supertonic" in haystack -> TtsModelCategory.SUPERTONIC
                else -> TtsModelCategory.CUSTOM_HF
            }
        }

        fun inferRuntimeKind(category: TtsModelCategory, hasOnnx: Boolean, hasGguf: Boolean): TtsRuntimeKind {
            return when {
                category == TtsModelCategory.KOKORO && hasOnnx -> TtsRuntimeKind.SHERPA_ONNX
                hasOnnx -> TtsRuntimeKind.ONNX_RUNTIME
                hasGguf -> TtsRuntimeKind.ONNX_RUNTIME
                else -> TtsRuntimeKind.UNKNOWN
            }
        }

        fun extractLicense(dto: HfModelSummaryDto): String? {
            val cardLicense = when (val raw = dto.cardData?.license) {
                is String -> raw.trim().takeIf { it.isNotEmpty() }
                is List<*> -> raw.firstOrNull()?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                else -> null
            }
            if (cardLicense != null) return cardLicense
            return dto.tags
                .firstOrNull { it.startsWith("license:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }

        fun extractLanguageTags(tags: List<String>): List<String> {
            return tags
                .map { it.trim() }
                .filter { tag ->
                    tag.length in 2..5 &&
                        LANGUAGE_CODE_REGEX.matches(tag) &&
                        !tag.startsWith("0") &&
                        (tag == "en" || tag == "ja" || tag !in IGNORED_TAG_WORDS)
                }
                .distinct()
                .take(8)
        }

        private fun isGatedFlag(gated: Any?): Boolean = when (gated) {
            is Boolean -> gated
            is String -> gated.isNotBlank() && !gated.equals("false", ignoreCase = true)
            else -> false
        }

        private fun evaluateCompatibility(
            isGated: Boolean,
            hasOnnx: Boolean,
            hasGguf: Boolean,
            hasConfig: Boolean,
            hasCompleteSizes: Boolean
        ): Pair<TtsCompatibilityStatus, String> {
            return when {
                !hasOnnx && !hasGguf ->
                    TtsCompatibilityStatus.INCOMPATIBLE to "No Android-compatible ONNX or GGUF TTS weights found in repo."
                isGated ->
                    TtsCompatibilityStatus.CAUTION to "Gated repo: requires a Hugging Face token with accepted terms."
                hasOnnx && !hasConfig ->
                    TtsCompatibilityStatus.CAUTION to "ONNX weights found, but no config.json metadata detected. Local synthesis may require an external config/phonemizer."
                hasOnnx && hasCompleteSizes ->
                    TtsCompatibilityStatus.CAUTION to "ONNX TTS artifacts verified for download into private storage; load locally to confirm runtime tensors."
                hasGguf ->
                    TtsCompatibilityStatus.CAUTION to "GGUF artifact detected. Dedicated TTS GGUF adapter is not enabled in this build."
                else ->
                    TtsCompatibilityStatus.UNKNOWN to "Artifacts detected; verify sizes and runtime adapter compatibility."
            }
        }
    }
}
