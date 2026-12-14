package com.example.huggingface

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Url
import java.util.concurrent.TimeUnit

interface HuggingFaceHubService {
    @GET("api/models")
    suspend fun searchModels(
        @Query("search") search: String? = null,
        @Query("author") author: String? = null,
        @Query("pipeline_tag") pipelineTag: String? = null,
        @Query("filter") filter: String? = null,
        @Query("sort") sort: String = "downloads",
        @Query("direction") direction: String = "-1",
        @Query("limit") limit: Int = 20,
        @Query("full") full: Boolean = true,
        @Header("Authorization") authHeader: String? = null
    ): Response<List<HfModelSummaryDto>>

    @GET
    suspend fun getModelsByUrl(
        @Url url: String,
        @Header("Authorization") authHeader: String? = null
    ): Response<List<HfModelSummaryDto>>

    @GET("api/models/{repoId}")
    suspend fun getModelDetails(
        @Path("repoId", encoded = true) repoId: String,
        @Query("blobs") blobs: Boolean = true,
        @Header("Authorization") authHeader: String? = null
    ): HfModelSummaryDto

    @GET("api/models/{repoId}/tree/main")
    suspend fun getModelTree(
        @Path("repoId", encoded = true) repoId: String,
        @Query("recursive") recursive: Boolean = true,
        @Header("Authorization") authHeader: String? = null
    ): Response<List<HfTreeEntryDto>>
}

class HuggingFaceApiClient(
    private val baseUrl: String = "https://huggingface.co/"
) {

    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val retrofit: Retrofit = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(okHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()

    val service: HuggingFaceHubService = retrofit.create(HuggingFaceHubService::class.java)

    fun fetchModelReadmeExcerpt(repoId: String, token: String?): String? {
        return try {
            val trimmedBase = baseUrl.trimEnd('/')
            val builder = Request.Builder()
                .url("$trimmedBase/$repoId/raw/main/README.md")
            if (!token.isNullOrBlank()) {
                builder.addHeader("Authorization", "Bearer $token")
            }
            okHttpClient.newCall(builder.build()).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                body.lineSequence()
                    .filter { !it.startsWith("---") && !it.startsWith("license:") }
                    .take(28)
                    .joinToString("\n")
                    .take(1800)
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private val NEXT_LINK_REGEX = Regex("""<([^<>]+)>;\s*rel=["']?next["']?""", RegexOption.IGNORE_CASE)

        fun extractNextPageUrl(linkHeader: String?): String? {
            if (linkHeader.isNullOrBlank()) return null
            return NEXT_LINK_REGEX.find(linkHeader)?.groupValues?.getOrNull(1)
        }
    }
}
