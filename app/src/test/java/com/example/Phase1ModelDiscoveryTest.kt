package com.example

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import com.example.data.local.LocalMindDatabase
import com.example.hardware.DeviceHardwareDetector
import com.example.hardware.DeviceHardwareSnapshot
import com.example.hardware.InferenceBackendCapability
import com.example.hardware.ModelCompatibilityManager
import com.example.hardware.ThermalCondition
import com.example.huggingface.HfModelSummaryDto
import com.example.huggingface.HfSiblingDto
import com.example.huggingface.HuggingFaceApiClient
import com.example.huggingface.HuggingFaceCompatibilityFilter
import com.example.huggingface.ModelDownloadManager
import com.example.huggingface.ModelFamilyFilter
import com.example.huggingface.ModelSearchQuery
import com.example.huggingface.ModelSortOption
import com.example.huggingface.OllamaRegistryClient
import com.example.inference.InferenceRuntimeState
import com.example.security.KeystoreCryptoManager
import com.example.ui.ModelDiscoverySource
import com.example.ui.ModelsDiscoveryUiState
import com.example.ui.screens.ModelsScreen
import com.example.ui.theme.LocalMindTheme
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase1ModelDiscoveryTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val compatManager = ModelCompatibilityManager()
    private val filter = HuggingFaceCompatibilityFilter(compatManager)

    private fun fakeSnapshot(totalRamGb: Long = 8L, availRamGb: Long = 5L): DeviceHardwareSnapshot {
        val gb = 1024L * 1024L * 1024L
        return DeviceHardwareSnapshot(
            manufacturer = "TestOEM",
            model = "WorkstationPhone",
            deviceName = "TestOEM WorkstationPhone",
            androidVersion = "15",
            apiLevel = 35,
            cpuArchitecture = "arm64-v8a",
            supportedAbis = listOf("arm64-v8a"),
            cpuCores = 8,
            totalPhysicalRamBytes = totalRamGb * gb,
            availablePhysicalRamBytes = availRamGb * gb,
            appRamUsedBytes = 180L * 1024L * 1024L,
            totalStorageBytes = 128L * gb,
            freeStorageBytes = 64L * gb,
            downloadedModelsStorageBytes = 0L,
            gpuRenderer = "Adreno 750",
            gpuVendor = "Qualcomm",
            hasVulkanSupport = true,
            vulkanHardwareLevel = 1,
            hasOpenClHint = true,
            supportedBackends = listOf(InferenceBackendCapability.CPU, InferenceBackendCapability.GPU),
            thermalStatus = ThermalCondition.NONE,
            batteryLevelPercent = 85,
            isCharging = true,
            batteryTemperatureC = 31f,
            isLowMemorySystemFlag = false
        )
    }

    @Test
    fun `never formats 0 MB and unknown-size models are excluded from discoverable phone-fit list`() {
        assertEquals("0 B", ModelCompatibilityManager.formatBytes(0L))
        assertEquals("512 KB", ModelCompatibilityManager.formatBytes(512L * 1024L))
        assertEquals("1 MB", ModelCompatibilityManager.formatBytes(1024L * 1024L))
        assertEquals("Unknown", ModelCompatibilityManager.formatModelSizeOrUnknown(0L))
        assertEquals("Unknown", ModelCompatibilityManager.formatModelSizeOrUnknown(null))
        assertEquals("512 KB", ModelCompatibilityManager.formatModelSizeOrUnknown(512L * 1024L))

        val dto = HfModelSummaryDto(
            id = "community/uncensored-custom-GGUF",
            author = "community",
            downloads = 1200,
            likes = 45,
            gated = "manual",
            tags = listOf("gguf", "license:apache-2.0"),
            siblings = listOf(
                HfSiblingDto("custom-Q4_K_M.gguf", size = null, lfs = null),
                HfSiblingDto("README.md", size = null, lfs = null)
            )
        )
        val analyzed = filter.analyzeModel(dto, fakeSnapshot())
        assertNull(analyzed.parameterBillions)
        assertEquals(0L, analyzed.spec.weightSizeBytes)
        assertEquals("Unknown", ModelCompatibilityManager.formatParamsOrUnknown(analyzed.parameterBillions))
        assertEquals("Unknown", ModelCompatibilityManager.formatModelSizeOrUnknown(analyzed.selectedRuntimeFile?.sizeBytes))
        assertEquals("apache-2.0", analyzed.license)
        assertTrue(analyzed.isGated)
        assertEquals("Gated (Manual)", analyzed.gatedStatus)
        assertFalse(filter.isDiscoverableAndCompatible(analyzed))
    }

    @Test
    fun `gguf filter excludes mmproj and split shards, keeps fitting quants, and switches quant`() {
        val dto = HfModelSummaryDto(
            id = "bartowski/Ministral-3B-Instruct-GGUF",
            author = "bartowski",
            downloads = 8900,
            likes = 210,
            gated = false,
            pipelineTag = "text-generation",
            tags = listOf("gguf", "license:mistral"),
            siblings = listOf(
                HfSiblingDto("mmproj-Ministral-3B-f16.gguf", size = 600_000_000L),
                HfSiblingDto("Ministral-3B-Instruct-F16-00001-of-00002.gguf", size = 3_100_000_000L),
                HfSiblingDto("Ministral-3B-Instruct-F16-00002-of-00002.gguf", size = 3_100_000_000L),
                HfSiblingDto("Ministral-3B-Instruct-Q4_K_M.gguf", size = 1_900_000_000L),
                HfSiblingDto("Ministral-3B-Instruct-Q8_0.gguf", size = 3_250_000_000L),
                HfSiblingDto("Ministral-3B-Instruct-F16.gguf", size = 6_400_000_000L),
                HfSiblingDto("README.md", size = 2048L)
            )
        )
        val snap = fakeSnapshot(totalRamGb = 8L, availRamGb = 5L)
        val analyzed = filter.analyzeModel(dto, snap)
        assertTrue(filter.isDiscoverableAndCompatible(analyzed))
        assertEquals("Q4_K_M", analyzed.quantization)
        assertEquals("Ministral-3B-Instruct-Q4_K_M.gguf", analyzed.selectedRuntimeFile?.fileName)
        assertFalse(analyzed.files.any { it.fileName.contains("mmproj") })
        assertFalse(analyzed.files.any { it.fileName.contains("-00001-of-") })
        assertFalse(analyzed.files.any { it.fileName.endsWith("F16.gguf") })
        assertEquals(2, analyzed.files.count { it.isRunnableGguf })

        val q8File = analyzed.files.first { it.fileName.contains("Q8_0") }
        val switched = filter.selectRuntimeFile(analyzed, q8File, snap)
        assertEquals("Q8_0", switched.quantization)
        assertEquals(3_250_000_000L, switched.spec.weightSizeBytes)
        assertEquals("Ministral-3B-Instruct-Q8_0.gguf", switched.selectedRuntimeFile?.fileName)

        val unsupportedDto = HfModelSummaryDto(
            id = "org/stable-diffusion-xl-gguf",
            author = "org",
            pipelineTag = "text-to-image",
            tags = listOf("gguf"),
            siblings = listOf(HfSiblingDto("sdxl-Q4_K_M.gguf", size = 1_500_000_000L))
        )
        val unsupportedAnalyzed = filter.analyzeModel(unsupportedDto, snap)
        assertFalse(filter.isDiscoverableAndCompatible(unsupportedAnalyzed))
    }

    @Test
    fun `extractNextPageUrl parses multi-rel huggingface Link header cleanly`() {
        val link = "<https://huggingface.co/api/models?cursor=prev1>; rel=\"prev\", " +
            "<https://huggingface.co/api/models?search=gemma&filter=gguf&cursor=abc123&limit=25>; rel=\"next\""
        assertEquals(
            "https://huggingface.co/api/models?search=gemma&filter=gguf&cursor=abc123&limit=25",
            HuggingFaceApiClient.extractNextPageUrl(link)
        )
        assertNull(HuggingFaceApiClient.extractNextPageUrl(null))
    }

    @Test
    fun `search queries filter=gguf plus litertlm, fetches and caches tree sizes, follows Link pagination, and filters by device fit`() = runTest {
        val listHits = AtomicInteger(0)
        val treeHits = AtomicInteger(0)
        val capturedQueries = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        val baseUrl = "http://127.0.0.1:$port/"

        server.createContext("/api/models") { exchange ->
            val path = exchange.requestURI.path
            val queryStr = exchange.requestURI.rawQuery.orEmpty()
            if (path == "/api/models") {
                listHits.incrementAndGet()
                capturedQueries += queryStr
                val isCursorPage = queryStr.contains("cursor=page2")
                val isLiteRtQuery = queryStr.contains("litertlm")
                val body = when {
                    isCursorPage -> """
                        [
                          {
                            "id": "bartowski/SmolLM2-1.7B-Instruct-GGUF",
                            "author": "bartowski",
                            "downloads": 4500,
                            "likes": 90,
                            "pipeline_tag": "text-generation",
                            "tags": ["gguf", "license:apache-2.0"],
                            "gated": false,
                            "siblings": [{"rfilename": "SmolLM2-1.7B-Instruct-Q4_K_M.gguf"}]
                          }
                        ]
                    """.trimIndent()
                    isLiteRtQuery -> """
                        [
                          {
                            "id": "litert-community/Gemma-1B-IT",
                            "author": "litert-community",
                            "downloads": 8200,
                            "likes": 180,
                            "pipeline_tag": "text-generation",
                            "tags": ["litertlm", "license:gemma"],
                            "gated": false,
                            "siblings": [{"rfilename": "gemma-1b-it.litertlm"}]
                          }
                        ]
                    """.trimIndent()
                    else -> """
                        [
                          {
                            "id": "bartowski/Qwen2.5-3B-Instruct-GGUF",
                            "author": "bartowski",
                            "downloads": 15000,
                            "likes": 300,
                            "pipeline_tag": "text-generation",
                            "tags": ["gguf", "license:qwen"],
                            "gated": "auto",
                            "siblings": [
                              {"rfilename": "Qwen2.5-3B-Instruct-Q4_K_M.gguf"},
                              {"rfilename": "Qwen2.5-3B-Instruct-Q8_0.gguf"}
                            ]
                          },
                          {
                            "id": "org/Llama-70B-Instruct-GGUF",
                            "author": "org",
                            "downloads": 99000,
                            "likes": 500,
                            "pipeline_tag": "text-generation",
                            "tags": ["gguf", "license:llama3"],
                            "gated": false,
                            "siblings": [{"rfilename": "Llama-70B-Instruct-Q4_K_M.gguf"}]
                          },
                          {
                            "id": "org/sdxl-gguf",
                            "author": "org",
                            "downloads": 12000,
                            "likes": 200,
                            "pipeline_tag": "text-to-image",
                            "tags": ["gguf"],
                            "gated": false,
                            "siblings": [{"rfilename": "sdxl-Q4_K_M.gguf"}]
                          }
                        ]
                    """.trimIndent()
                }
                if (!isCursorPage && !isLiteRtQuery) {
                    exchange.responseHeaders.add(
                        "Link",
                        "<${baseUrl}api/models?search=qwen&filter=gguf&cursor=page2>; rel=\"next\""
                    )
                }
                val bytes = body.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            } else if (path.endsWith("/tree/main")) {
                treeHits.incrementAndGet()
                val body = when {
                    path.contains("Qwen2.5-3B-Instruct-GGUF") -> """
                        [
                          {"type": "file", "path": "mmproj-model-f16.gguf", "size": 520000000, "lfs": {"oid": "mmsha", "size": 520000000}},
                          {"type": "file", "path": "Qwen2.5-3B-Instruct-F16-00001-of-00002.gguf", "size": 3100000000, "lfs": {"oid": "sp1", "size": 3100000000}},
                          {"type": "file", "path": "Qwen2.5-3B-Instruct-Q4_K_M.gguf", "size": 1930000000, "lfs": {"oid": "abc", "size": 1930000000}},
                          {"type": "file", "path": "Qwen2.5-3B-Instruct-Q8_0.gguf", "size": 3250000000, "lfs": {"oid": "def", "size": 3250000000}}
                        ]
                    """.trimIndent()
                    path.contains("Gemma-1B-IT") -> """
                        [
                          {"type": "file", "path": "gemma-1b-it.litertlm", "size": 780000000, "lfs": {"oid": "litesha", "size": 780000000}}
                        ]
                    """.trimIndent()
                    path.contains("Llama-70B-Instruct-GGUF") -> """
                        [
                          {"type": "file", "path": "Llama-70B-Instruct-Q4_K_M.gguf", "size": 42000000000, "lfs": {"oid": "huge", "size": 42000000000}}
                        ]
                    """.trimIndent()
                    path.contains("sdxl-gguf") -> """
                        [
                          {"type": "file", "path": "sdxl-Q4_K_M.gguf", "size": 1500000000, "lfs": {"oid": "sdsha", "size": 1500000000}}
                        ]
                    """.trimIndent()
                    path.contains("SmolLM2-1.7B-Instruct-GGUF") -> """
                        [
                          {"type": "file", "path": "SmolLM2-1.7B-Instruct-Q4_K_M.gguf", "size": 1050000000, "lfs": {"oid": "smol", "size": 1050000000}}
                        ]
                    """.trimIndent()
                    else -> "[]"
                }
                val bytes = body.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            } else if (path.startsWith("/api/models/")) {
                val body = """
                {
                  "id": "bartowski/Qwen2.5-3B-Instruct-GGUF",
                  "author": "bartowski",
                  "downloads": 15000,
                  "likes": 300,
                  "pipeline_tag": "text-generation",
                  "tags": ["gguf", "license:qwen"],
                  "gated": "auto",
                  "siblings": [{"rfilename": "Qwen2.5-3B-Instruct-Q4_K_M.gguf"}]
                }
                """.trimIndent()
                val bytes = body.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.createContext("/bartowski/Qwen2.5-3B-Instruct-GGUF/raw/main/README.md") { exchange ->
            val bytes = "# Qwen2.5 3B GGUF\nQuantized model card.".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LocalMindDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val snap = fakeSnapshot(totalRamGb = 8L, availRamGb = 5L)
        val detector = object : DeviceHardwareDetector(context) {
            override fun collectSnapshot(modelsDirectory: java.io.File?): DeviceHardwareSnapshot = snap
        }
        try {
            val api = HuggingFaceApiClient(baseUrl = baseUrl)
            val manager = ModelDownloadManager(
                context = context,
                database = db,
                hardwareDetector = detector,
                compatibilityManager = compatManager,
                hfApi = api,
                filter = filter,
                crypto = KeystoreCryptoManager(context)
            )
            val query = ModelSearchQuery(query = "Qwen", sortOption = ModelSortOption.DOWNLOADS)

            // 1. Search calls filter=gguf + litertlm, hydrates real sizes from /tree/main,
            // hides sdxl (text-to-image), shows supported 1B-5B first, then 70B marked Unsupported with reason.
            val firstRes = manager.searchHubModels(query, offlineMode = false).getOrThrow()
            assertFalse(firstRes.fromCache)
            assertTrue(capturedQueries.any { it.contains("filter=gguf") && it.contains("search=Qwen") })
            assertTrue(capturedQueries.any { it.contains("litertlm") })
            assertEquals(3, firstRes.models.size)
            assertFalse(firstRes.models.any { it.repoId.contains("sdxl") })
            val supportedFirst = firstRes.models.take(2)
            assertTrue(supportedFirst.all { it.isSupportedForDevice })
            val qwen = supportedFirst.first { it.repoId.contains("Qwen2.5-3B") }
            assertEquals(1_930_000_000L, qwen.selectedRuntimeFile?.sizeBytes)
            assertFalse(qwen.files.any { it.fileName.contains("mmproj") || it.fileName.contains("-00001-of-") })
            assertTrue(supportedFirst.any { it.repoId.contains("Gemma-1B-IT") })
            val llama70b = firstRes.models.last()
            assertTrue(llama70b.repoId.contains("70B"))
            assertFalse(llama70b.isSupportedForDevice)
            assertTrue(!llama70b.unsupportedReason.isNullOrBlank())
            assertTrue(firstRes.nextPageUrls.isNotEmpty())
            val listHitsAfterSearch = listHits.get()
            val treeHitsAfterSearch = treeHits.get()
            assertTrue(treeHitsAfterSearch >= 2)

            // 2. Second search with same query hits cache (0 extra list or tree calls)
            val cachedRes = manager.searchHubModels(query, offlineMode = false).getOrThrow()
            assertTrue(cachedRes.fromCache)
            assertEquals(listHitsAfterSearch, listHits.get())
            assertEquals(treeHitsAfterSearch, treeHits.get())

            // 3. Inspecting Model Card reuses cached /tree/main sizes (0 extra /tree/main calls)
            val detail = manager.inspectModelDetails("bartowski/Qwen2.5-3B-Instruct-GGUF", offlineMode = false).getOrThrow()
            assertEquals(treeHitsAfterSearch, treeHits.get())
            assertTrue(detail.hasDetailedFileSizes)
            assertEquals(1_930_000_000L, detail.selectedRuntimeFile?.sizeBytes)
            assertEquals(3_250_000_000L, detail.files.first { it.fileName.contains("Q8_0") }.sizeBytes)

            // 4. Load More follows Link header cursor=page2, hydrates SmolLM2 size, and keeps 1B-5B supported ahead of Unsupported 70B
            val moreRes = manager.loadMoreHubModels(
                query = query,
                nextPageUrls = firstRes.nextPageUrls,
                existingModels = firstRes.models,
                offlineMode = false
            ).getOrThrow()
            assertEquals(4, moreRes.models.size)
            val smol = moreRes.models.first { it.repoId.contains("SmolLM2") }
            assertEquals(1_050_000_000L, smol.selectedRuntimeFile?.sizeBytes)
            assertTrue(moreRes.models.indexOf(smol) < moreRes.models.indexOfFirst { it.repoId.contains("70B") })
        } finally {
            db.close()
            server.stop(0)
        }
    }

    @Test
    fun `uncensored filter chip merges uncensored, unrestricted, and abliterated GGUF repos without duplicates and paginates`() = runTest {
        val capturedQueries = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        val baseUrl = "http://127.0.0.1:$port/"

        server.createContext("/api/models") { exchange ->
            val path = exchange.requestURI.path
            val queryStr = exchange.requestURI.rawQuery.orEmpty()
            if (path == "/api/models") {
                capturedQueries += queryStr
                val body = when {
                    queryStr.contains("cursor=unc_p2") -> """
                        [
                          {
                            "id": "community/Qwen2.5-3B-Abliterated-Page2-GGUF",
                            "author": "community",
                            "downloads": 3000,
                            "likes": 80,
                            "pipeline_tag": "text-generation",
                            "tags": ["gguf", "abliterated", "license:apache-2.0"],
                            "gated": false,
                            "siblings": [{"rfilename": "qwen2.5-3b-abliterated-Q4_K_M.gguf"}]
                          }
                        ]
                    """.trimIndent()
                    queryStr.contains("uncensored") -> """
                        [
                          {
                            "id": "community/Llama-3.2-3B-Uncensored-GGUF",
                            "author": "community",
                            "downloads": 9000,
                            "likes": 200,
                            "pipeline_tag": "text-generation",
                            "tags": ["gguf", "uncensored", "license:llama3.2"],
                            "gated": false,
                            "siblings": [{"rfilename": "llama-3.2-3b-uncensored-Q4_K_M.gguf"}]
                          },
                          {
                            "id": "community/Shared-Abliterated-3B-GGUF",
                            "author": "community",
                            "downloads": 6500,
                            "likes": 120,
                            "pipeline_tag": "text-generation",
                            "tags": ["gguf", "abliterated", "uncensored", "license:mit"],
                            "gated": false,
                            "siblings": [{"rfilename": "shared-3b-Q4_K_M.gguf"}]
                          }
                        ]
                    """.trimIndent()
                    queryStr.contains("unrestricted") -> """
                        [
                          {
                            "id": "community/Phi-3.5-3B-Unrestricted-GGUF",
                            "author": "community",
                            "downloads": 4200,
                            "likes": 95,
                            "pipeline_tag": "text-generation",
                            "tags": ["gguf", "unrestricted", "license:mit"],
                            "gated": false,
                            "siblings": [{"rfilename": "phi-3.5-unrestricted-Q4_K_M.gguf"}]
                          }
                        ]
                    """.trimIndent()
                    queryStr.contains("abliterated") -> """
                        [
                          {
                            "id": "community/Shared-Abliterated-3B-GGUF",
                            "author": "community",
                            "downloads": 6500,
                            "likes": 120,
                            "pipeline_tag": "text-generation",
                            "tags": ["gguf", "abliterated", "license:mit"],
                            "gated": false,
                            "siblings": [{"rfilename": "shared-3b-Q4_K_M.gguf"}]
                          },
                          {
                            "id": "community/Plain-Regular-3B-GGUF",
                            "author": "community",
                            "downloads": 12000,
                            "likes": 300,
                            "pipeline_tag": "text-generation",
                            "tags": ["gguf", "license:mit"],
                            "gated": false,
                            "siblings": [{"rfilename": "plain-3b-Q4_K_M.gguf"}]
                          }
                        ]
                    """.trimIndent()
                    else -> "[]"
                }
                if (queryStr.contains("uncensored") && !queryStr.contains("cursor=unc_p2")) {
                    exchange.responseHeaders.add(
                        "Link",
                        "<${baseUrl}api/models?search=uncensored&filter=gguf&cursor=unc_p2>; rel=\"next\""
                    )
                }
                val bytes = body.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            } else if (path.endsWith("/tree/main")) {
                val fileName = when {
                    path.contains("Llama-3.2-3B-Uncensored") -> "llama-3.2-3b-uncensored-Q4_K_M.gguf"
                    path.contains("Shared-Abliterated") -> "shared-3b-Q4_K_M.gguf"
                    path.contains("Phi-3.5-3B-Unrestricted") -> "phi-3.5-unrestricted-Q4_K_M.gguf"
                    path.contains("Qwen2.5-3B-Abliterated-Page2") -> "qwen2.5-3b-abliterated-Q4_K_M.gguf"
                    else -> "plain-3b-Q4_K_M.gguf"
                }
                val body = """[{"type":"file","path":"$fileName","size":1900000000,"lfs":{"oid":"abc","size":1900000000}}]"""
                val bytes = body.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.start()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, LocalMindDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val snap = fakeSnapshot(totalRamGb = 8L, availRamGb = 5L)
        val detector = object : DeviceHardwareDetector(context) {
            override fun collectSnapshot(modelsDirectory: java.io.File?): DeviceHardwareSnapshot = snap
        }
        try {
            val manager = ModelDownloadManager(
                context = context,
                database = db,
                hardwareDetector = detector,
                compatibilityManager = compatManager,
                hfApi = HuggingFaceApiClient(baseUrl = baseUrl),
                filter = filter,
                crypto = KeystoreCryptoManager(context)
            )
            val query = ModelSearchQuery(query = "", uncensoredOnly = true, sortOption = ModelSortOption.DOWNLOADS)
            val firstRes = manager.searchHubModels(query, offlineMode = false).getOrThrow()

            // Queries all 3 keywords with filter=gguf
            assertTrue(capturedQueries.any { it.contains("filter=gguf") && it.contains("uncensored") })
            assertTrue(capturedQueries.any { it.contains("filter=gguf") && it.contains("unrestricted") })
            assertTrue(capturedQueries.any { it.contains("filter=gguf") && it.contains("abliterated") })

            // Merged without duplicates and excludes non-uncensored Plain-Regular-3B-GGUF
            assertEquals(3, firstRes.models.size)
            assertEquals(3, firstRes.models.map { it.repoId.lowercase() }.distinct().size)
            assertFalse(firstRes.models.any { it.repoId.contains("Plain-Regular") })
            assertTrue(firstRes.nextPageUrls.isNotEmpty())

            // Pagination fetches page 2 and merges cleanly
            val page2 = manager.loadMoreHubModels(
                query = query,
                nextPageUrls = firstRes.nextPageUrls,
                existingModels = firstRes.models,
                offlineMode = false
            ).getOrThrow()
            assertEquals(4, page2.models.size)
            assertTrue(page2.models.any { it.repoId.contains("Abliterated-Page2") })
        } finally {
            db.close()
            server.stop(0)
        }
    }

    @Test
    fun `ollama registry enforces exact name tag, fetches size and license first, caches preview, and checks fit`() = runTest {
        assertTrue(OllamaRegistryClient.parseExactNameTag("llama3.2").isFailure)
        assertTrue(OllamaRegistryClient.parseExactNameTag("a:b:c").isFailure)
        assertEquals("llama3.2" to "1b", OllamaRegistryClient.parseExactNameTag("llama3.2:1b").getOrThrow())

        val manifestHits = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        val baseUrl = "http://127.0.0.1:$port/"

        val validSha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val licSha = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val cfgSha = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val hugeSha = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"

        server.createContext("/token") { exchange ->
            val json = """{"token":"test-oci-token"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, json.size.toLong())
            exchange.responseBody.use { it.write(json) }
        }
        server.createContext("/v2/library/llama3.2/manifests/1b") { exchange ->
            manifestHits.incrementAndGet()
            val auth = exchange.requestHeaders.getFirst("Authorization")
            if (auth != "Bearer test-oci-token") {
                exchange.responseHeaders.add(
                    "WWW-Authenticate",
                    """Bearer realm="${baseUrl}token",service="registry.ollama.ai",scope="repository:library/llama3.2:pull""""
                )
                exchange.sendResponseHeaders(401, 0)
                exchange.responseBody.close()
                return@createContext
            }
            val body = """
                {
                  "schemaVersion": 2,
                  "config": {"mediaType": "application/vnd.docker.container.image.v1+json", "digest": "sha256:$cfgSha", "size": 120},
                  "layers": [
                    {"mediaType": "application/vnd.ollama.image.model", "digest": "sha256:$validSha", "size": 900000000},
                    {"mediaType": "application/vnd.ollama.image.license", "digest": "sha256:$licSha", "size": 64}
                  ]
                }
            """.trimIndent().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/vnd.oci.image.manifest.v1+json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.createContext("/v2/library/llama3.2/blobs/sha256:$licSha") { exchange ->
            val bytes = "Llama 3.2 Community License Agreement\nCopyright Meta Platforms.".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/v2/library/llama3.2/blobs/sha256:$cfgSha") { exchange ->
            val bytes = """{"model_format":"gguf","model_family":"llama","model_type":"1B","file_type":"Q4_K_M"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/v2/library/llama3.3/manifests/70b") { exchange ->
            val body = """
                {
                  "schemaVersion": 2,
                  "layers": [
                    {"mediaType": "application/vnd.ollama.image.model", "digest": "sha256:$hugeSha", "size": 42000000000}
                  ]
                }
            """.trimIndent().toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/vnd.oci.image.manifest.v1+json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        val context = ApplicationProvider.getApplicationContext<Context>()
        runCatching { WorkManager.initialize(context, Configuration.Builder().build()) }
        val db = Room.inMemoryDatabaseBuilder(context, LocalMindDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val snap = fakeSnapshot(totalRamGb = 8L, availRamGb = 5L)
        val detector = object : DeviceHardwareDetector(context) {
            override fun collectSnapshot(modelsDirectory: java.io.File?): DeviceHardwareSnapshot = snap
        }
        try {
            val ollamaClient = OllamaRegistryClient(baseUrl = baseUrl)
            val manager = ModelDownloadManager(
                context = context,
                database = db,
                hardwareDetector = detector,
                compatibilityManager = compatManager,
                hfApi = HuggingFaceApiClient(baseUrl = baseUrl),
                filter = filter,
                crypto = KeystoreCryptoManager(context),
                ollamaClient = ollamaClient
            )

            // 1. Fetches size & license before downloading
            val preview = manager.inspectOllamaModel("llama3.2:1b", offlineMode = false).getOrThrow()
            assertEquals("llama3.2:1b", preview.reference)
            assertEquals(900_000_000L, preview.sizeBytes)
            assertEquals(validSha, preview.sha256Hex)
            assertEquals("Llama 3.2 Community License", preview.licenseSummary)
            assertTrue(preview.licenseText?.contains("Meta Platforms") == true)
            assertEquals("Q4_K_M", preview.quantization)
            assertTrue(preview.compatibility.canDownload)
            assertTrue(preview.compatibility.canRunOnDevice)
            val hitsAfterLookup = manifestHits.get()

            // 2. Cached on repeat inspect
            val cached = manager.inspectOllamaModel("llama3.2:1b", offlineMode = false).getOrThrow()
            assertEquals(hitsAfterLookup, manifestHits.get())
            assertEquals(900_000_000L, cached.sizeBytes)

            // 3. Oversized 70b cannot be downloaded onto 8 GB phone
            val hugePreview = manager.inspectOllamaModel("llama3.3:70b", offlineMode = false).getOrThrow()
            assertFalse(hugePreview.compatibility.canDownload)
            assertTrue(manager.enqueueOllamaDownload(hugePreview, offlineMode = false).isFailure)

            // 4. Fitting model enqueues download with SHA-256 and v2/library blob URL
            val downloadId = manager.enqueueOllamaDownload(preview, offlineMode = false).getOrThrow()
            val historyItem = db.downloadHistoryDao().getById(downloadId)!!
            assertEquals(validSha, historyItem.sha256Expected)
            assertEquals(900_000_000L, historyItem.totalBytes)
            assertTrue(historyItem.downloadUrl.contains("/v2/library/llama3.2/blobs/sha256:$validSha"))
        } finally {
            db.close()
            server.stop(0)
        }
    }

    @Test
    fun `models screen switches inline quantizations, never renders 0 MB or disabled download buttons`() {
        val snap = fakeSnapshot()
        val multiQuantModel = filter.analyzeModel(
            HfModelSummaryDto(
                id = "bartowski/Llama-3.2-3B-Instruct-GGUF",
                author = "bartowski",
                downloads = 9900,
                likes = 450,
                gated = false,
                pipelineTag = "text-generation",
                tags = listOf("gguf", "license:llama3.2"),
                siblings = listOf(
                    HfSiblingDto("Llama-3.2-3B-Instruct-Q4_K_M.gguf", size = 2_020_000_000L),
                    HfSiblingDto("Llama-3.2-3B-Instruct-Q8_0.gguf", size = 3_420_000_000L)
                )
            ),
            snap
        )

        var selectedQuantFile: String? = null
        var detailModel by mutableStateOf<com.example.huggingface.HfDiscoveredModel?>(null)

        composeRule.setContent {
            LocalMindTheme {
                ModelsScreen(
                    discoveryState = ModelsDiscoveryUiState(
                        results = listOf(multiQuantModel),
                        nextPageUrls = listOf("https://huggingface.co/api/models?cursor=next"),
                        selectedModelDetail = detailModel
                    ),
                    downloadedModels = emptyList(),
                    downloadHistory = emptyList(),
                    inferenceState = InferenceRuntimeState(),
                    offlineMode = false,
                    evaluateLocalCompatibility = {
                        compatManager.evaluate(multiQuantModel.spec, snap, alreadyDownloaded = true)
                    },
                    onUpdateQuery = {},
                    onSearch = {},
                    onLoadMore = {},
                    onInspectModel = { detailModel = it },
                    onSelectRuntimeFile = { _, file -> selectedQuantFile = file.fileName },
                    onDismissDetail = { detailModel = null },
                    onDownloadModel = {},
                    onPauseDownload = {},
                    onResumeDownload = {},
                    onCancelDownload = {},
                    onLoadModel = { _, _ -> },
                    onUnloadModel = {},
                    onDeleteModel = {}
                )
            }
        }

        composeRule.waitForIdle()
        // Never show "0 MB" (or "0.0 MB") or LiteRT-LM-only filter
        assertNoZeroMbRendered()
        assertEquals(0, composeRule.onAllNodesWithText("LiteRT-LM (.litertlm) only").fetchSemanticsNodes().size)

        // Scroll to discovery card, assert Download button is enabled, and click inline quant chip
        composeRule.onNodeWithTag("models_screen")
            .performScrollToNode(hasTestTag("hf_download_btn_bartowski/Llama-3.2-3B-Instruct-GGUF"))
        composeRule.onNodeWithTag("hf_download_btn_bartowski/Llama-3.2-3B-Instruct-GGUF").assertIsEnabled()
        composeRule.onNodeWithTag("card_quant_chip_bartowski/Llama-3.2-3B-Instruct-GGUF_Llama-3.2-3B-Instruct-Q8_0.gguf")
            .performClick()
        assertEquals("Llama-3.2-3B-Instruct-Q8_0.gguf", selectedQuantFile)

        // Open Model Card dialog and verify quant picker + enabled Download button
        composeRule.onNodeWithTag("hf_model_card_bartowski/Llama-3.2-3B-Instruct-GGUF").performClick()
        composeRule.waitForIdle()
        assertNoZeroMbRendered()
        composeRule.onNodeWithTag("model_card_download_btn").assertIsEnabled()
        composeRule.onNodeWithTag("model_card_dialog_list")
            .performScrollToNode(hasTestTag("quant_row_Llama-3.2-3B-Instruct-Q8_0.gguf"))
        composeRule.onNodeWithText("GGUF Quantizations (2)").assertExists()
    }

    @Test
    fun `models screen hides download buttons offline and renders ollama size and license before download`() = runTest {
        val snap = fakeSnapshot(totalRamGb = 8L, availRamGb = 5L)
        val unknownModel = filter.analyzeModel(
            HfModelSummaryDto(
                id = "community/Phi-Uncensored-GGUF",
                author = "community",
                downloads = 500,
                likes = 12,
                gated = "manual",
                pipelineTag = "text-generation",
                tags = listOf("gguf", "license:mit"),
                siblings = listOf(HfSiblingDto("phi-Q4_K_M.gguf", size = null))
            ),
            snap
        )

        val previewServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = previewServer.address.port
        val baseUrl = "http://127.0.0.1:$port/"
        val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val licSha = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        previewServer.createContext("/v2/library/qwen2.5/manifests/3b") { exchange ->
            val body = """
                {
                  "schemaVersion": 2,
                  "layers": [
                    {"mediaType": "application/vnd.ollama.image.model", "digest": "sha256:$sha", "size": 1950000000},
                    {"mediaType": "application/vnd.ollama.image.license", "digest": "sha256:$licSha", "size": 32}
                  ]
                }
            """.trimIndent().toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        previewServer.createContext("/v2/library/qwen2.5/blobs/sha256:$licSha") { exchange ->
            val bytes = "Qwen Research License Agreement".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        previewServer.start()

        try {
            val preview = OllamaRegistryClient(baseUrl = baseUrl)
                .fetchModelPreview("qwen2.5:3b", snap, compatManager)
                .getOrThrow()

            var isOffline by mutableStateOf(false)
            composeRule.setContent {
                LocalMindTheme {
                    ModelsScreen(
                        discoveryState = ModelsDiscoveryUiState(
                            activeSource = ModelDiscoverySource.OLLAMA,
                            ollamaInput = "qwen2.5:3b",
                            ollamaPreview = preview,
                            results = listOf(unknownModel)
                        ),
                        downloadedModels = emptyList(),
                        downloadHistory = emptyList(),
                        inferenceState = InferenceRuntimeState(),
                        offlineMode = isOffline,
                        evaluateLocalCompatibility = {
                            compatManager.evaluate(unknownModel.spec, snap, alreadyDownloaded = true)
                        },
                        onUpdateQuery = {},
                        onSearch = {},
                        onLoadMore = {},
                        onInspectModel = {},
                        onSelectRuntimeFile = { _, _ -> },
                        onDismissDetail = {},
                        onDownloadModel = {},
                        onPauseDownload = {},
                        onResumeDownload = {},
                        onCancelDownload = {},
                        onLoadModel = { _, _ -> },
                        onUnloadModel = {},
                        onDeleteModel = {}
                    )
                }
            }

            composeRule.waitForIdle()
            assertNoZeroMbRendered()
            composeRule.onNodeWithTag("models_screen").performScrollToNode(hasTestTag("ollama_preview_card"))
            composeRule.onNodeWithText("Size: 1.82 GB").assertExists()
            composeRule.onNodeWithText("License: Qwen License").assertExists()
            composeRule.onNodeWithTag("models_screen").performScrollToNode(hasTestTag("ollama_download_btn"))
            composeRule.onNodeWithTag("ollama_download_btn").assertIsEnabled()

            // When offlineMode is true, Download button is completely hidden (never shown disabled)
            composeRule.runOnIdle { isOffline = true }
            composeRule.waitForIdle()
            assertEquals(0, composeRule.onAllNodesWithText("Download", substring = true).fetchSemanticsNodes().size)
        } finally {
            previewServer.stop(0)
        }
    }

    private fun assertNoZeroMbRendered() {
        val zeroMbRegex = Regex("""\b0(?:\.0+)?\s*MB\b""", RegexOption.IGNORE_CASE)
        val nodes = composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes()
        for (node in nodes) {
            val text = node.config[SemanticsProperties.Text].joinToString(" ") { it.text }
            assertFalse("Unexpected '0 MB' rendered in UI node: '$text'", zeroMbRegex.containsMatchIn(text))
        }
    }
}
