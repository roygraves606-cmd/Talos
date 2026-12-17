package com.example

import android.app.Application
import com.example.character.CharacterGeneratorService
import com.example.character.CharacterMediaManager
import com.example.character.PngCharacterCardImporter
import com.example.data.local.LocalMindDatabase
import com.example.data.local.PreferencesRepository
import com.example.documents.DocumentTemplateEngine
import com.example.documents.ExcelDocumentEngine
import com.example.documents.PdfDocumentEngine
import com.example.documents.PowerPointDocumentEngine
import com.example.documents.WordDocumentEngine
import com.example.documents.WorkspaceFileManager
import com.example.hardware.DeviceHardwareDetector
import com.example.hardware.ModelCompatibilityManager
import com.example.huggingface.HuggingFaceApiClient
import com.example.huggingface.HuggingFaceCompatibilityFilter
import com.example.huggingface.ModelDownloadManager
import com.example.inference.LiteRtLmInferenceEngine
import com.example.security.KeystoreCryptoManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class LocalMindApplication : Application() {

    private val appExceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + appExceptionHandler)

    lateinit var database: LocalMindDatabase
        private set
    lateinit var preferencesRepository: PreferencesRepository
        private set
    lateinit var cryptoManager: KeystoreCryptoManager
        private set
    lateinit var hardwareDetector: DeviceHardwareDetector
        private set
    lateinit var compatibilityManager: ModelCompatibilityManager
        private set
    lateinit var workspaceFileManager: WorkspaceFileManager
        private set
    lateinit var excelEngine: ExcelDocumentEngine
        private set
    lateinit var pdfEngine: PdfDocumentEngine
        private set
    lateinit var wordEngine: WordDocumentEngine
        private set
    lateinit var pptEngine: PowerPointDocumentEngine
        private set
    lateinit var templateEngine: DocumentTemplateEngine
        private set
    lateinit var hfApiClient: HuggingFaceApiClient
        private set
    lateinit var hfFilter: HuggingFaceCompatibilityFilter
        private set
    lateinit var downloadManager: ModelDownloadManager
        private set
    lateinit var inferenceEngine: LiteRtLmInferenceEngine
        private set
    lateinit var characterMediaManager: CharacterMediaManager
        private set
    lateinit var characterGeneratorService: CharacterGeneratorService
        private set
    lateinit var pngCardImporter: PngCharacterCardImporter
        private set

    @Volatile
    private var latestOfflineMode = false

    @Volatile
    private var latestRequireDeleteConfirm = true

    override fun onCreate() {
        super.onCreate()
        database = LocalMindDatabase.getInstance(this)
        preferencesRepository = PreferencesRepository(this)
        cryptoManager = KeystoreCryptoManager(this)
        hardwareDetector = DeviceHardwareDetector(this)
        compatibilityManager = ModelCompatibilityManager()

        workspaceFileManager = WorkspaceFileManager(this)
        excelEngine = ExcelDocumentEngine()
        pdfEngine = PdfDocumentEngine(this)
        wordEngine = WordDocumentEngine()
        pptEngine = PowerPointDocumentEngine()
        templateEngine = DocumentTemplateEngine(
            workspaceFileManager,
            excelEngine,
            pdfEngine,
            wordEngine,
            pptEngine
        )

        hfApiClient = HuggingFaceApiClient()
        hfFilter = HuggingFaceCompatibilityFilter(compatibilityManager)
        downloadManager = ModelDownloadManager(
            this,
            database,
            hardwareDetector,
            compatibilityManager,
            hfApiClient,
            hfFilter,
            cryptoManager
        )

        inferenceEngine = LiteRtLmInferenceEngine(this, hardwareDetector, compatibilityManager)
        characterMediaManager = CharacterMediaManager(this)
        characterGeneratorService = CharacterGeneratorService(inferenceEngine)
        pngCardImporter = PngCharacterCardImporter(this, database.characterDao())

        appScope.launch {
            try {
                preferencesRepository.preferencesFlow.collect { prefs ->
                    latestOfflineMode = prefs.offlineMode
                    latestRequireDeleteConfirm = prefs.requireFileDeleteConfirmation
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }

        // Collect initial hardware telemetry on launch and create a default welcome note if workspace is empty
        appScope.launch {
            try {
                runCatching { hardwareDetector.collectSnapshot(downloadManager.modelsDir) }
                runCatching {
                    if (workspaceFileManager.listFiles().isEmpty()) {
                        workspaceFileManager.writeText(
                            "README_workspace.txt",
                            "LocalMind AI Workstation Workspace\nAll generated Excel, Word, PDF, and PowerPoint files live privately here on your device."
                        )
                    }
                }
                val initialPrefs = runCatching { preferencesRepository.preferencesFlow.first() }.getOrNull()
                if (initialPrefs != null) {
                    latestOfflineMode = initialPrefs.offlineMode
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
    }

    override fun onTerminate() {
        inferenceEngine.shutdown()
        super.onTerminate()
    }
}
