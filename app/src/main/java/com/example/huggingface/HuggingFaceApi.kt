package com.example.huggingface

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.Query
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
        @Query("limit") limit: Int = 30,
        @Query("full") full: Boolean = true,
        @Header("Authorization") authHeader: String? = null
    ): List<HfModelSummaryDto>

    @GET("api/models/{repoId}")
    suspend fun getModelDetails(
        @Path("repoId", encoded = true) repoId: String,
        @Header("Authorization") authHeader: String? = null
    ): HfModelSummaryDto
}

class HuggingFaceApiClient {

    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val retrofit: Retrofit = Retrofit.Builder()
        .baseUrl("https://huggingface.co/")
        .client(okHttpClient)
        .addConverterFactory(MoshiConverterFactory.create(moshi))
        .build()

    val service: HuggingFaceHubService = retrofit.create(HuggingFaceHubService::class.java)

    fun fetchModelReadmeExcerpt(repoId: String, token: String?): String? {
        return try {
            val builder = Request.Builder()
                .url("https://huggingface.co/$repoId/raw/main/README.md")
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
}
