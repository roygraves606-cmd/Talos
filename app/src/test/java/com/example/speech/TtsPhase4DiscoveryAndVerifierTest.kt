package com.example.speech

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.huggingface.HfCardDataDto
import com.example.huggingface.HfModelSummaryDto
import com.example.huggingface.HfTreeEntryDto
import com.example.huggingface.HfTreeLfsDto
import com.example.speech.core.TtsRuntimeKind
import com.example.speech.models.HuggingFaceTtsRepository
import com.example.speech.models.InstalledTtsModelEntity
import com.example.speech.models.TTSModelVerifier
import com.example.speech.models.TtsArtifactRole
import com.example.speech.models.TtsCompatibilityStatus
import com.example.speech.models.TtsDownloadTaskEntity
import com.example.speech.models.TtsModelCategory
import com.example.speech.models.TtsModelDownloadWorker
import com.example.speech.models.TtsModelsDatabase
import com.example.speech.models.TtsRepoFile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TtsPhase4DiscoveryAndVerifierTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `repo id normalization validates owner-name format and rejects unsafe inputs`() {
        assertEquals("onnx-community/Kokoro-82M-ONNX", TTSModelVerifier.normalizeRepoId("onnx-community/Kokoro-82M-ONNX"))
        assertEquals(
            "onnx-community/Kokoro-82M-ONNX",
            TTSModelVerifier.normalizeRepoId("https://huggingface.co/onnx-community/Kokoro-82M-ONNX/tree/main")
        )
        assertNull(TTSModelVerifier.normalizeRepoId("../evil/repo"))
        assertNull(TTSModelVerifier.normalizeRepoId("only-one-segment"))
        assertNull(TTSModelVerifier.normalizeRepoId("a/b/c"))
        assertNull(TTSModelVerifier.normalizeRepoId(""))
    }

    @Test
    fun `resolveSafeFile and uninstallModelDirectory block path traversal`() {
        val baseDir = tempFolder.newFolder("tts_models")
        val installDir = TTSModelVerifier.installDirFor(baseDir, "org/sample-tts")
        installDir.mkdirs()

        val safe = TTSModelVerifier.resolveSafeFile(installDir, "onnx/model.onnx")
        assertTrue(safe.canonicalPath.startsWith(installDir.canonicalPath + File.separator))

        val threwDotDot = runCatching {
            TTSModelVerifier.resolveSafeFile(installDir, "../other_model/secret.bin")
        }.isFailure
        assertTrue("Expected .. traversal to be rejected", threwDotDot)

        val threwAbs = runCatching {
            TTSModelVerifier.resolveSafeFile(installDir, "/etc/passwd")
        }.isFailure
        assertTrue("Expected absolute path to be rejected", threwAbs)

        val outsideDir = tempFolder.newFolder("outside")
        assertFalse(TTSModelVerifier.uninstallModelDirectory(baseDir, outsideDir.absolutePath))
        assertTrue(outsideDir.exists())
        assertTrue(TTSModelVerifier.uninstallModelDirectory(baseDir, installDir.absolutePath))
        assertFalse(installDir.exists())
    }

    @Test
    fun `real SHA-256 verification catches corrupted files and verifies intact manifest`() {
        val installDir = tempFolder.newFolder("verify_model")
        val weightsFile = File(installDir, "model.onnx").apply { writeBytes("fake-onnx-bytes-123".toByteArray()) }
        val configFile = File(installDir, "config.json").apply { writeText("""{"sample_rate":24000}""") }

        val realWeightsSha = TTSModelVerifier.computeSha256Hex(weightsFile)
        val manifest = listOf(
            TtsRepoFile("model.onnx", weightsFile.length(), realWeightsSha, TtsArtifactRole.ONNX_MODEL, isRequired = true),
            TtsRepoFile("config.json", configFile.length(), null, TtsArtifactRole.CONFIG, isRequired = true)
        )

        val valid = TTSModelVerifier.verifyInstalledModel(installDir, manifest)
        assertTrue(valid.isComplete)
        assertTrue(valid.offlineReady)
        assertTrue(valid.anyChecksumVerified)
        assertFalse("Should not claim ALL verified when config lacks upstream SHA", valid.allChecksumsVerified)
        assertEquals(weightsFile.length() + configFile.length(), valid.verifiedTotalBytes)

        // Corrupt a single byte and confirm SHA-256 catches it
        weightsFile.writeBytes("fake-onnx-bytes-999".toByteArray())
        val tampered = TTSModelVerifier.verifyInstalledModel(installDir, manifest)
        assertFalse(tampered.isComplete)
        assertFalse(tampered.offlineReady)
        assertEquals(listOf("model.onnx"), tampered.mismatchedChecksumFiles)

        // Manifest JSON round-trip preserves roles, sizes, and hashes
        val json = org.json.JSONArray()
            .put(org.json.JSONObject().put("path", "model.onnx").put("role", "ONNX_MODEL").put("sizeBytes", 19L).put("sha256", realWeightsSha).put("required", true))
            .toString()
        val parsed = TTSModelVerifier.parseManifestJson(json)
        assertEquals(1, parsed.size)
        assertEquals(realWeightsSha, parsed.first().sha256)
        assertEquals(TtsArtifactRole.ONNX_MODEL, parsed.first().role)
    }

    @Test
    fun `HuggingFaceTtsRepository inspects real tree entries honestly without fabricating ram or voice count`() {
        val fakeApi = com.example.huggingface.HuggingFaceApiClient()
        val repo = HuggingFaceTtsRepository(fakeApi)

        val dto = HfModelSummaryDto(
            id = "onnx-community/Kokoro-82M-ONNX",
            author = "onnx-community",
            tags = listOf("text-to-speech", "onnx", "en", "license:apache-2.0"),
            cardData = HfCardDataDto(license = "apache-2.0"),
            gated = false,
            downloads = 12345,
            likes = 50
        )
        val tree = listOf(
            HfTreeEntryDto(
                type = "file",
                path = "onnx/model_quantized.onnx",
                lfs = HfTreeLfsDto(sha256 = "a".repeat(64), size = 90_000_000L)
            ),
            HfTreeEntryDto(
                type = "file",
                path = "voices/af_heart.bin",
                lfs = HfTreeLfsDto(sha256 = "b".repeat(64), size = 500_000L)
            ),
            HfTreeEntryDto(type = "file", path = "config.json", size = 2048L),
            HfTreeEntryDto(type = "file", path = "tokenizer.json", size = 4096L),
            HfTreeEntryDto(type = "file", path = "README.md", size = 1024L)
        )

        val inspected = repo.inspectFromDtos(dto, tree)
        assertEquals(TtsModelCategory.KOKORO, inspected.category)
        assertEquals(TtsRuntimeKind.SHERPA_ONNX, inspected.runtimeKind)
        assertEquals("apache-2.0", inspected.license)
        assertTrue(inspected.hasOnnxWeights)
        assertTrue(inspected.hasVoicePack)
        assertTrue(inspected.hasConfigFile)
        assertTrue(inspected.hasTokenizerOrPhonemizer)
        assertTrue(inspected.hasSha256Checksums)
        assertTrue(inspected.hasCompleteSizes)
        assertEquals(90_000_000L + 500_000L + 2048L + 4096L, inspected.verifiedTotalSizeBytes)
        assertEquals(4, inspected.downloadFiles.size)
        assertEquals(TtsCompatibilityStatus.CAUTION, inspected.compatibilityStatus)

        val metadata = inspected.toMetadata()
        assertNull("Never fabricate RAM estimate", metadata.estimatedRamBytes)
        assertNull("Never fabricate voice count", metadata.voiceCount)
        assertEquals(inspected.verifiedTotalSizeBytes, metadata.verifiedSizeBytes)

        // Repo without ONNX/GGUF is marked incompatible
        val incompatible = repo.inspectFromDtos(
            HfModelSummaryDto(id = "someone/pytorch-only-tts", tags = listOf("text-to-speech")),
            listOf(HfTreeEntryDto(type = "file", path = "model.safetensors", size = 1000L))
        )
        assertEquals(TtsCompatibilityStatus.INCOMPATIBLE, incompatible.compatibilityStatus)
        assertTrue(incompatible.downloadFiles.isEmpty())
    }

    @Test
    fun `buildResolveUrl encodes path segments safely`() {
        val url = TtsModelDownloadWorker.buildResolveUrl("org/my model", "voices/speaker 1.bin")
        assertEquals("https://huggingface.co/org/my model/resolve/main/voices/speaker%201.bin", url)
    }

    @Test
    fun `isolated TtsModelsDatabase persists installed models, tasks, and active selection`() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = Room.inMemoryDatabaseBuilder(context, TtsModelsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val installedDao = db.installedModelDao()
            val taskDao = db.downloadTaskDao()

            installedDao.upsert(
                InstalledTtsModelEntity(
                    id = "hf_org_m1",
                    repoId = "org/m1",
                    displayName = "Model 1",
                    categoryName = TtsModelCategory.KOKORO.name,
                    runtimeKindName = TtsRuntimeKind.SHERPA_ONNX.name,
                    installDirPath = "/data/tts_models/org_m1",
                    totalSizeBytes = 1000L,
                    license = "apache-2.0",
                    languagesCsv = "en",
                    accentsCsv = "",
                    voiceCount = null,
                    sha256AllVerified = true,
                    sha256PartialVerified = true,
                    manifestJson = "[]",
                    offlineReady = true
                )
            )
            installedDao.setActiveModel("hf_org_m1")
            assertTrue(installedDao.getById("hf_org_m1")?.isActive == true)

            taskDao.upsert(
                TtsDownloadTaskEntity(
                    taskId = "task_1",
                    modelId = "hf_org_m2",
                    repoId = "org/m2",
                    displayName = "Model 2",
                    categoryName = TtsModelCategory.PHONON.name,
                    runtimeKindName = TtsRuntimeKind.ONNX_RUNTIME.name,
                    installDirPath = "/data/tts_models/org_m2",
                    manifestJson = "[]",
                    license = null,
                    totalBytes = 2000L,
                    downloadedBytes = 500L,
                    completedFilesCount = 0,
                    totalFilesCount = 2,
                    currentFileName = "model.onnx",
                    status = TtsModelDownloadWorker.STATUS_PAUSED,
                    errorMessage = null,
                    workRequestId = null
                )
            )
            val tasks = taskDao.observeAll().first()
            assertEquals(1, tasks.size)
            assertNotNull(taskDao.getByRepoId("org/m2"))
        } finally {
            db.close()
        }
    }
}
