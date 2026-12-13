package com.example

import android.app.Application
import com.example.agent.AgentOrchestrator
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
import com.example.gmail.GmailApiClient
import com.example.gmail.GmailOAuthManager
import com.example.hardware.DeviceHardwareDetector
import com.example.hardware.ModelCompatibilityManager
import com.example.huggingface.HuggingFaceApiClient
import com.example.huggingface.HuggingFaceCompatibilityFilter
import com.example.huggingface.ModelDownloadManager
import com.example.inference.LiteRtLmInferenceEngine
import com.example.mcp.AndroidDeviceMcpServer
import com.example.mcp.CodeMcpServer
import com.example.mcp.EmbeddedPythonRuntime
import com.example.mcp.ExcelMcpServer
import com.example.mcp.FileSystemMcpServer
import com.example.mcp.GmailMcpServer
import com.example.mcp.LocalMcpServerManager
import com.example.mcp.PdfMcpServer
import com.example.mcp.PowerPointMcpServer
import com.example.mcp.SearchMcpServer
import com.example.mcp.WordMcpServer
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
    lateinit var gmailOAuthManager: GmailOAuthManager
        private set
    lateinit var gmailApiClient: GmailApiClient
        private set
    lateinit var mcpServerManager: LocalMcpServerManager
        private set
    lateinit var agentOrchestrator: AgentOrchestrator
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
    private var latestRequireCodeConfirm = true

    @Volatile
    private var latestRequireDeleteConfirm = true

    @Volatile
    private var latestGmailClientId = ""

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
        gmailOAuthManager = GmailOAuthManager(this, cryptoManager)
        gmailApiClient = GmailApiClient()

        appScope.launch {
            try {
                preferencesRepository.preferencesFlow.collect { prefs ->
                    latestOfflineMode = prefs.offlineMode
                    latestRequireCodeConfirm = prefs.requireCodeRunConfirmation
                    latestRequireDeleteConfirm = prefs.requireFileDeleteConfirmation
                    latestGmailClientId = prefs.gmailOAuthClientId
                    gmailOAuthManager.updateClientIdAvailability(prefs.gmailOAuthClientId)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }

        val pythonRuntime = EmbeddedPythonRuntime(workspaceFileManager)
        val servers = listOf(
            FileSystemMcpServer(workspaceFileManager) { latestRequireDeleteConfirm },
            ExcelMcpServer(workspaceFileManager, excelEngine, templateEngine),
            PdfMcpServer(workspaceFileManager, pdfEngine),
            WordMcpServer(workspaceFileManager, wordEngine, templateEngine),
            PowerPointMcpServer(workspaceFileManager, pptEngine),
            CodeMcpServer(workspaceFileManager, pythonRuntime) { latestRequireCodeConfirm },
            AndroidDeviceMcpServer(hardwareDetector, inferenceEngine, downloadManager.modelsDir),
            SearchMcpServer(workspaceFileManager, database.downloadedModelDao(), pdfEngine),
            GmailMcpServer(
                oauthManager = gmailOAuthManager,
                gmailApi = gmailApiClient,
                workspace = workspaceFileManager,
                getClientId = { latestGmailClientId },
                isOfflineMode = { latestOfflineMode }
            )
        )

        mcpServerManager = LocalMcpServerManager(servers, database.mcpServerDao())
        agentOrchestrator = AgentOrchestrator(
            context = this,
            hardwareDetector = hardwareDetector,
            compatibilityManager = compatibilityManager,
            inferenceEngine = inferenceEngine,
            mcpManager = mcpServerManager,
            prefsRepo = preferencesRepository,
            agentTaskDao = database.agentTaskDao(),
            downloadedModelDao = database.downloadedModelDao(),
            modelsDir = downloadManager.modelsDir,
            workspaceDir = workspaceFileManager.rootDir
        )

        // Collect initial hardware telemetry on launch and create a default welcome note if workspace is empty
        appScope.launch {
            try {
                runCatching { hardwareDetector.collectSnapshot(downloadManager.modelsDir) }
                runCatching {
                    if (workspaceFileManager.listFiles().isEmpty()) {
                        workspaceFileManager.writeText(
                            "README_workspace.txt",
                            "LocalMind AI Workstation Workspace\nAll generated Excel, Word, PDF, PowerPoint, and Python files live privately here on your device."
                        )
                    }
                }
                // Start Device MCP server by default on localhost
                val initialPrefs = runCatching { preferencesRepository.preferencesFlow.first() }.getOrNull()
                if (initialPrefs != null) {
                    latestOfflineMode = initialPrefs.offlineMode
                }
                runCatching { mcpServerManager.startServer("device_mcp") }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
    }

    override fun onTerminate() {
        mcpServerManager.stopAll()
        inferenceEngine.shutdown()
        super.onTerminate()
    }
}
