package com.example.huggingface

import com.example.hardware.CompatibilityReport
import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.ModelCompatibilityManager
import com.example.hardware.ModelSpecForCompatibility
import com.example.hardware.RuntimeFormatSupport
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

@JsonClass(generateAdapter = true)
data class OllamaManifestDescriptorDto(
    val mediaType: String? = null,
    val digest: String? = null,
    val size: Long = 0L
)

@JsonClass(generateAdapter = true)
data class OllamaManifestDto(
    val schemaVersion: Int = 2,
    val mediaType: String? = null,
    val config: OllamaManifestDescriptorDto? = null,
    val layers: List<OllamaManifestDescriptorDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class OllamaImageConfigDto(
    @Json(name = "model_format") val modelFormat: String? = null,
    @Json(name = "model_family") val modelFamily: String? = null,
    @Json(name = "model_families") val modelFamilies: List<String>? = null,
    @Json(name = "model_type") val modelType: String? = null,
    @Json(name = "file_type") val fileType: String? = null
)

@JsonClass(generateAdapter = true)
data class OllamaTokenResponseDto(
    val token: String? = null,
    @Json(name = "access_token") val accessToken: String? = null
)

data class OllamaModelPreview(
    val name: String,
    val tag: String,
    val reference: String,
    val repoId: String,
    val fileName: String,
    val blobUrl: String,
    val modelDigest: String,
    val sha256Hex: String,
    val sizeBytes: Long,
    val licenseSummary: String,
    val licenseText: String?,
    val architecture: String,
    val parameterBillions: Double?,
    val quantization: String,
    val spec: ModelSpecForCompatibility,
    val compatibility: CompatibilityReport
)

class OllamaRegistryClient(
    private val baseUrl: String = "https://registry.ollama.ai/",
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
    val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()
) {
    private val manifestAdapter = moshi.adapter(OllamaManifestDto::class.java)
    private val configAdapter = moshi.adapter(OllamaImageConfigDto::class.java)

    suspend fun fetchModelPreview(
        rawNameTag: String,
        hardware: DeviceHardwareSnapshot,
        compatibilityManager: ModelCompatibilityManager,
        alreadyDownloaded: Boolean = false
    ): Result<OllamaModelPreview> = withContext(Dispatchers.IO) {
        val parsed = parseExactNameTag(rawNameTag).getOrElse { return@withContext Result.failure(it) }
        val (name, tag) = parsed
        val trimmedBase = baseUrl.trimEnd('/')
        val manifestUrl = "$trimmedBase/v2/library/$name/manifests/$tag"

        try {
            var bearerToken: String? = null
            val manifestReq = Request.Builder()
                .url(manifestUrl)
                .header(
                    "Accept",
                    "application/vnd.docker.distribution.manifest.v2+json, application/vnd.oci.image.manifest.v1+json, application/json"
                )
                .build()

            val manifestJson: String = okHttpClient.newCall(manifestReq).execute().use { resp ->
                if (resp.code == 401) {
                    val challenge = resp.header("WWW-Authenticate")
                    bearerToken = fetchBearerToken(challenge)
                    if (bearerToken.isNullOrBlank()) {
                        return@withContext Result.failure(
                            IllegalStateException("Ollama registry authorization failed (HTTP 401) for $name:$tag.")
                        )
                    }
                    val retryReq = manifestReq.newBuilder()
                        .header("Authorization", "Bearer $bearerToken")
                        .build()
                    okHttpClient.newCall(retryReq).execute().use { retryResp ->
                        if (!retryResp.isSuccessful) {
                            return@withContext Result.failure(httpError(name, tag, retryResp.code, retryResp.message))
                        }
                        retryResp.body?.string() ?: ""
                    }
                } else {
                    if (!resp.isSuccessful) {
                        return@withContext Result.failure(httpError(name, tag, resp.code, resp.message))
                    }
                    resp.body?.string() ?: ""
                }
            }

            if (manifestJson.isBlank()) {
                return@withContext Result.failure(
                    IllegalStateException("Empty manifest returned by Ollama registry for $name:$tag.")
                )
            }

            val manifest = manifestAdapter.fromJson(manifestJson)
                ?: return@withContext Result.failure(
                    IllegalStateException("Could not parse OCI manifest for $name:$tag.")
                )

            val modelLayer = manifest.layers.firstOrNull {
                it.mediaType.equals(MEDIA_TYPE_MODEL, ignoreCase = true)
            } ?: return@withContext Result.failure(
                IllegalStateException("Manifest for $name:$tag does not contain a downloadable GGUF model layer.")
            )

            val digest = modelLayer.digest?.trim().orEmpty()
            if (!digest.startsWith("sha256:", ignoreCase = true) || digest.length <= 7) {
                return@withContext Result.failure(
                    IllegalStateException("Ollama model layer for $name:$tag is missing a valid SHA-256 digest.")
                )
            }
            val sha256Hex = digest.substringAfter(':').lowercase(Locale.US)
            if (modelLayer.size <= 0L) {
                return@withContext Result.failure(
                    IllegalStateException("Ollama model layer for $name:$tag reported an invalid size.")
                )
            }

            val licenseLayer = manifest.layers.firstOrNull {
                it.mediaType.equals(MEDIA_TYPE_LICENSE, ignoreCase = true)
            }
            val licenseText = licenseLayer?.digest?.takeIf { it.isNotBlank() }?.let { licDigest ->
                fetchSmallBlobText("$trimmedBase/v2/library/$name/blobs/$licDigest", bearerToken, maxChars = 65_536)
            }?.trim()?.takeIf { it.isNotBlank() }

            val licenseSummary = summarizeLicense(licenseText)

            val configDto = manifest.config?.digest?.takeIf { it.isNotBlank() }?.let { cfgDigest ->
                fetchSmallBlobText("$trimmedBase/v2/library/$name/blobs/$cfgDigest", bearerToken, maxChars = 32_768)
                    ?.let { raw -> runCatching { configAdapter.fromJson(raw) }.getOrNull() }
            }

            if (configDto?.modelFormat != null && !configDto.modelFormat.equals("gguf", ignoreCase = true)) {
                return@withContext Result.failure(
                    IllegalStateException("Unsupported Ollama model format '${configDto.modelFormat}'; only GGUF is supported.")
                )
            }

            val architecture = configDto?.modelFamily?.takeIf { it.isNotBlank() }
                ?.replaceFirstChar { it.uppercase() }
                ?: configDto?.modelFamilies?.firstOrNull()?.takeIf { it.isNotBlank() }
                    ?.replaceFirstChar { it.uppercase() }
                ?: inferArchitectureFromName(name)

            val paramsBillions = parseParamBillions(configDto?.modelType)
                ?: parseParamBillions(tag)
                ?: parseParamBillions(name)

            val quantization = configDto?.fileType?.takeIf { it.isNotBlank() }?.uppercase(Locale.US)
                ?: parseQuantFromTag(tag)
                ?: "GGUF"

            val reference = "$name:$tag"
            val repoId = "ollama/$reference"
            val safeFileName = "${name.replace('/', '_')}-${tag.replace('/', '_')}.gguf"
            val blobUrl = "$trimmedBase/v2/library/$name/blobs/$digest"

            val spec = ModelSpecForCompatibility(
                modelId = repoId,
                displayName = reference,
                architecture = architecture,
                parameterBillions = paramsBillions,
                quantization = quantization,
                weightSizeBytes = modelLayer.size,
                contextLength = 4096,
                runtimeFormat = RuntimeFormatSupport.GGUF,
                primaryArtifactName = safeFileName,
                requiresConversion = false,
                supportsGpuBackend = false,
                isGated = false
            )
            val compatibility = compatibilityManager.evaluate(
                model = spec,
                hardware = hardware,
                targetContextLength = 4096,
                alreadyDownloaded = alreadyDownloaded
            )

            Result.success(
                OllamaModelPreview(
                    name = name,
                    tag = tag,
                    reference = reference,
                    repoId = repoId,
                    fileName = safeFileName,
                    blobUrl = blobUrl,
                    modelDigest = digest,
                    sha256Hex = sha256Hex,
                    sizeBytes = modelLayer.size,
                    licenseSummary = licenseSummary,
                    licenseText = licenseText,
                    architecture = architecture,
                    parameterBillions = paramsBillions,
                    quantization = quantization,
                    spec = spec,
                    compatibility = compatibility
                )
            )
        } catch (t: Throwable) {
            Result.failure(
                IllegalStateException("Ollama lookup failed for $name:$tag: ${t.message ?: t::class.java.simpleName}", t)
            )
        }
    }

    private fun fetchSmallBlobText(url: String, bearerToken: String?, maxChars: Int): String? {
        return runCatching {
            val reqBuilder = Request.Builder().url(url)
            if (!bearerToken.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer $bearerToken")
            }
            okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()?.take(maxChars)
            }
        }.getOrNull()
    }

    private fun fetchBearerToken(wwwAuthenticate: String?): String? =
        Companion.fetchBearerToken(okHttpClient, wwwAuthenticate)

    private fun httpError(name: String, tag: String, code: Int, message: String): IllegalStateException {
        return when (code) {
            404 -> IllegalStateException("Model '$name:$tag' was not found in registry.ollama.ai/v2/library.")
            else -> IllegalStateException("Ollama registry HTTP $code for $name:$tag: $message")
        }
    }

    companion object {
        const val MEDIA_TYPE_MODEL = "application/vnd.ollama.image.model"
        const val MEDIA_TYPE_LICENSE = "application/vnd.ollama.image.license"

        private val SEGMENT_REGEX = Regex("""^[a-zA-Z0-9][a-zA-Z0-9._-]*$""")

        fun parseExactNameTag(rawInput: String): Result<Pair<String, String>> {
            val trimmed = rawInput.trim()
                .removePrefix("ollama/")
                .removePrefix("library/")
            val colonIdx = trimmed.indexOf(':')
            if (colonIdx <= 0 || colonIdx >= trimmed.lastIndex || trimmed.count { it == ':' } != 1) {
                return Result.failure(
                    IllegalArgumentException("Enter exact name:tag (for example: llama3.2:1b or qwen2.5:3b).")
                )
            }
            val name = trimmed.substring(0, colonIdx).trim()
            val tag = trimmed.substring(colonIdx + 1).trim()
            if (!SEGMENT_REGEX.matches(name) || !SEGMENT_REGEX.matches(tag)) {
                return Result.failure(
                    IllegalArgumentException("Invalid Ollama name:tag format. Use exact library name:tag (e.g. qwen2.5:3b).")
                )
            }
            return Result.success(name to tag)
        }

        fun summarizeLicense(licenseText: String?): String {
            val text = licenseText?.trim()?.takeIf { it.isNotEmpty() } ?: return "No license layer published"
            val lower = text.lowercase(Locale.US)
            return when {
                lower.contains("apache license") -> "Apache-2.0"
                lower.contains("mit license") || lower.contains("permission is hereby granted, free of charge") -> "MIT"
                lower.contains("llama 3.3") -> "Llama 3.3 Community License"
                lower.contains("llama 3.2") -> "Llama 3.2 Community License"
                lower.contains("llama 3.1") -> "Llama 3.1 Community License"
                lower.contains("llama 3") -> "Llama 3 Community License"
                lower.contains("gemma terms of use") -> "Gemma Terms of Use"
                lower.contains("qwen research") || lower.contains("tongyi qianwen") -> "Qwen License"
                lower.contains("mistral") -> "Mistral License"
                lower.contains("bsd 3-clause") -> "BSD-3-Clause"
                else -> text.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.isNotBlank() }
                    ?.take(48)
                    ?: "Custom License"
            }
        }

        private fun inferArchitectureFromName(name: String): String {
            val lower = name.lowercase(Locale.US)
            return when {
                lower.contains("gemma") -> "Gemma"
                lower.contains("qwen") -> "Qwen"
                lower.contains("llama") -> "Llama"
                lower.contains("ministral") -> "Ministral"
                lower.contains("mistral") -> "Mistral"
                lower.contains("phi") -> "Phi"
                lower.contains("smollm") -> "SmolLM"
                lower.contains("deepseek") -> "DeepSeek"
                else -> name.replaceFirstChar { it.uppercase() }
            }
        }

        private fun parseParamBillions(text: String?): Double? {
            if (text.isNullOrBlank()) return null
            val bMatch = Regex("""(?:^|[-_.\s])(\d+(?:\.\d+)?)\s*[bB](?=$|[-_.\s])""").find(text)
            bMatch?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it }
            val mMatch = Regex("""(?:^|[-_.\s])(\d+(?:\.\d+)?)\s*[mM](?=$|[-_.\s])""").find(text)
            mMatch?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it / 1000.0 }
            return null
        }

        private fun parseQuantFromTag(tag: String): String? {
            val regex = Regex("""(iq[1-4]_(?:xs|xxs|s|m|nl)|q[2-8]_(?:k_(?:s|m|l|xl)|[01]|k)|fp16|f16|q4|q8)""", RegexOption.IGNORE_CASE)
            return regex.find(tag)?.groupValues?.getOrNull(1)?.uppercase(Locale.US)
        }

        fun fetchBearerToken(client: OkHttpClient, wwwAuthenticate: String?): String? {
            if (wwwAuthenticate.isNullOrBlank()) return null
            val realm = Regex("""realm="([^"]+)"""").find(wwwAuthenticate)?.groupValues?.getOrNull(1) ?: return null
            val service = Regex("""service="([^"]+)"""").find(wwwAuthenticate)?.groupValues?.getOrNull(1)
            val scope = Regex("""scope="([^"]+)"""").find(wwwAuthenticate)?.groupValues?.getOrNull(1)
            val urlBuilder = realm.toHttpUrlOrNull()?.newBuilder() ?: return null
            if (!service.isNullOrBlank()) urlBuilder.addQueryParameter("service", service)
            if (!scope.isNullOrBlank()) urlBuilder.addQueryParameter("scope", scope)
            return runCatching {
                client.newCall(Request.Builder().url(urlBuilder.build()).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val body = resp.body?.string() ?: return@runCatching null
                    val json = org.json.JSONObject(body)
                    json.optString("token").takeIf { it.isNotBlank() }
                        ?: json.optString("access_token").takeIf { it.isNotBlank() }
                }
            }.getOrNull()
        }
    }
}
