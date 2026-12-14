package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DeveloperBoard
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.data.local.ThemeMode
import com.example.hardware.ModelCompatibilityManager
import com.example.inference.InferenceRuntimeState
import com.example.ui.WorkstationViewModel
import com.example.ui.screens.AgentModeScreen
import com.example.ui.screens.AiChatScreen
import com.example.ui.screens.CharactersScreen
import com.example.ui.screens.DeviceMonitorScreen
import com.example.ui.screens.FilesScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.McpToolsScreen
import com.example.ui.screens.ModelsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.LocalMindTheme
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable data object HomeRoute
@Serializable data object AiChatRoute
@Serializable data object CharactersRoute
@Serializable data object ModelsRoute
@Serializable data object AgentModeRoute
@Serializable data object McpToolsRoute
@Serializable data object FilesRoute
@Serializable data object DeviceMonitorRoute
@Serializable data object SettingsRoute

private data class NavDestinationItem(
    val route: Any,
    val label: String,
    val shortLabel: String,
    val icon: ImageVector,
    val tag: String,
    val showInBottomBar: Boolean
)

private val WORKSTATION_DESTINATIONS = listOf(
    NavDestinationItem(HomeRoute, "Home", "Home", Icons.Default.Home, "nav_home", true),
    NavDestinationItem(AiChatRoute, "AI Chat", "Chat", Icons.AutoMirrored.Filled.Chat, "nav_chat", true),
    NavDestinationItem(CharactersRoute, "Characters", "Chars", Icons.Default.Person, "nav_characters", true),
    NavDestinationItem(ModelsRoute, "Models", "Models", Icons.Default.DeveloperBoard, "nav_models", true),
    NavDestinationItem(AgentModeRoute, "Agent Mode", "Agent", Icons.Default.AutoAwesome, "nav_agent", true),
    NavDestinationItem(McpToolsRoute, "MCP Tools", "MCP", Icons.Default.Hub, "nav_mcp", false),
    NavDestinationItem(FilesRoute, "Files", "Files", Icons.Default.Folder, "nav_files", false),
    NavDestinationItem(DeviceMonitorRoute, "Device Monitor", "Device", Icons.Default.Memory, "nav_device", false),
    NavDestinationItem(SettingsRoute, "Settings", "Settings", Icons.Default.Settings, "nav_settings", false)
)

class MainActivity : ComponentActivity() {

    private val viewModel: WorkstationViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        viewModel.handleOAuthRedirect(intent)

        setContent {
            val prefs by viewModel.preferences.collectAsStateWithLifecycle()
            val darkTheme = when (prefs.themeMode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }

            DisposableEffect(darkTheme) {
                val barStyle = if (darkTheme) {
                    SystemBarStyle.dark(AndroidColor.BLACK)
                } else {
                    SystemBarStyle.light(AndroidColor.WHITE, AndroidColor.WHITE)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle
                )
                onDispose {}
            }

            LocalMindTheme(darkTheme = darkTheme, dynamicColor = false) {
                WorkstationRoot(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.handleOAuthRedirect(intent)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkstationRoot(viewModel: WorkstationViewModel) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDest = backStackEntry?.destination
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val hardware by viewModel.hardware.collectAsStateWithLifecycle()
    val downloadedModels by viewModel.downloadedModels.collectAsStateWithLifecycle()
    val downloadHistory by viewModel.downloadHistory.collectAsStateWithLifecycle()
    val inferenceState by viewModel.inferenceState.collectAsStateWithLifecycle()
    val mcpStatuses by viewModel.mcpStatuses.collectAsStateWithLifecycle()
    val mcpLogs by viewModel.mcpLogs.collectAsStateWithLifecycle()
    val agentState by viewModel.agentState.collectAsStateWithLifecycle()
    val recentTasks by viewModel.recentAgentTasks.collectAsStateWithLifecycle()
    val modelsUi by viewModel.modelsUi.collectAsStateWithLifecycle()
    val chatUi by viewModel.chatUi.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val activeConversation by viewModel.activeConversation.collectAsStateWithLifecycle()
    val activeChatCharacter by viewModel.activeChatCharacter.collectAsStateWithLifecycle()
    val characters by viewModel.characters.collectAsStateWithLifecycle()
    val characterStudio by viewModel.characterStudio.collectAsStateWithLifecycle()
    val activeMessages by viewModel.activeMessages.collectAsStateWithLifecycle()
    val workspaceFiles by viewModel.workspaceFiles.collectAsStateWithLifecycle()
    val filePreview by viewModel.filePreview.collectAsStateWithLifecycle()
    val mcpToolOutput by viewModel.mcpToolOutput.collectAsStateWithLifecycle()
    val snackbarMsg by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val hasHfToken by viewModel.hasHfTokenSaved.collectAsStateWithLifecycle()
    val gmailAuth by viewModel.gmailAuthState.collectAsStateWithLifecycle()

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(snackbarMsg) {
        snackbarMsg?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    fun navigateTo(route: Any) {
        navController.navigate(route) {
            popUpTo(HomeRoute) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val currentTitle = WORKSTATION_DESTINATIONS.firstOrNull { dest ->
        currentDest?.hasRoute(dest.route::class) == true
    }?.label ?: "LocalMind AI"

    var hideLoadingPopup by remember { mutableStateOf(false) }
    LaunchedEffect(inferenceState.isLoading) {
        if (inferenceState.isLoading) {
            hideLoadingPopup = false
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 680.dp

        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = !useRail,
            drawerContent = {
                ModalDrawerSheet(
                    drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    drawerContentColor = MaterialTheme.colorScheme.onSurface
                ) {
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "LocalMind AI",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                    )
                    Text(
                        text = "Offline AI Workstation",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)
                    )
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(8.dp))
                    WORKSTATION_DESTINATIONS.forEach { item ->
                        val selected = currentDest?.hasRoute(item.route::class) == true
                        NavigationDrawerItem(
                            label = { Text(item.label) },
                            selected = selected,
                            onClick = {
                                scope.launch { drawerState.close() }
                                navigateTo(item.route)
                            },
                            icon = { Icon(item.icon, contentDescription = item.label) },
                            colors = NavigationDrawerItemDefaults.colors(
                                selectedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                            ),
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 2.dp)
                                .testTag("drawer_${item.tag}")
                        )
                    }
                }
            }
        ) {
            Row(modifier = Modifier.fillMaxSize()) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.background,
                        windowInsets = WindowInsets.safeDrawing
                    ) {
                        Spacer(Modifier.height(8.dp))
                        WORKSTATION_DESTINATIONS.forEach { item ->
                            val selected = currentDest?.hasRoute(item.route::class) == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(item.route) },
                                icon = { Icon(item.icon, contentDescription = item.label) },
                                label = { Text(item.shortLabel) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag(item.tag)
                            )
                        }
                    }
                    VerticalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                }

                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    topBar = {
                        Column {
                            TopAppBar(
                                title = {
                                    Text(
                                        currentTitle,
                                        style = MaterialTheme.typography.titleLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                colors = TopAppBarDefaults.topAppBarColors(
                                    containerColor = MaterialTheme.colorScheme.background,
                                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                                    navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
                                    actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                navigationIcon = {
                                    if (!useRail) {
                                        IconButton(
                                            onClick = { scope.launch { drawerState.open() } },
                                            modifier = Modifier.testTag("open_drawer_btn")
                                        ) {
                                            Icon(Icons.Default.Menu, contentDescription = "Open Workstation Navigation")
                                        }
                                    }
                                },
                                actions = {
                                    if (!useRail) {
                                        IconButton(
                                            onClick = { navigateTo(FilesRoute) },
                                            modifier = Modifier.testTag("top_files_btn")
                                        ) {
                                            Icon(Icons.Default.Folder, contentDescription = "Files")
                                        }
                                        IconButton(
                                            onClick = { navigateTo(McpToolsRoute) },
                                            modifier = Modifier.testTag("top_mcp_btn")
                                        ) {
                                            Icon(Icons.Default.Hub, contentDescription = "MCP Tools")
                                        }
                                        IconButton(
                                            onClick = { navigateTo(DeviceMonitorRoute) },
                                            modifier = Modifier.testTag("top_device_btn")
                                        ) {
                                            Icon(Icons.Default.Memory, contentDescription = "Device Monitor")
                                        }
                                        IconButton(
                                            onClick = { navigateTo(SettingsRoute) },
                                            modifier = Modifier.testTag("top_settings_btn")
                                        ) {
                                            Icon(Icons.Default.Settings, contentDescription = "Settings")
                                        }
                                    }
                                }
                            )
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                        }
                    },
                    bottomBar = {
                        if (!useRail) {
                            Column {
                                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                                NavigationBar(
                                    containerColor = MaterialTheme.colorScheme.background,
                                    tonalElevation = 0.dp
                                ) {
                                    WORKSTATION_DESTINATIONS.filter { it.showInBottomBar }.forEach { item ->
                                        val selected = currentDest?.hasRoute(item.route::class) == true
                                        NavigationBarItem(
                                            selected = selected,
                                            onClick = { navigateTo(item.route) },
                                            icon = { Icon(item.icon, contentDescription = item.label) },
                                            label = { Text(item.shortLabel) },
                                            colors = NavigationBarItemDefaults.colors(
                                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                                indicatorColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                            ),
                                            modifier = Modifier.testTag(item.tag)
                                        )
                                    }
                                }
                            }
                        }
                    }
                ) { innerPadding ->
                    NavHost(
                        navController = navController,
                        startDestination = HomeRoute,
                        enterTransition = { fadeIn(animationSpec = tween(200)) },
                        exitTransition = { fadeOut(animationSpec = tween(160)) },
                        popEnterTransition = { fadeIn(animationSpec = tween(200)) },
                        popExitTransition = { fadeOut(animationSpec = tween(160)) },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        composable<HomeRoute> {
                            HomeScreen(
                                hardware = hardware,
                                inferenceState = inferenceState,
                                mcpStatuses = mcpStatuses,
                                recentTasks = recentTasks,
                                offlineMode = prefs.offlineMode,
                                onNavigateToModels = { navigateTo(ModelsRoute) },
                                onNavigateToChat = { navigateTo(AiChatRoute) },
                                onNavigateToAgent = { navigateTo(AgentModeRoute) },
                                onNavigateToMcp = { navigateTo(McpToolsRoute) },
                                onNavigateToDevice = { navigateTo(DeviceMonitorRoute) },
                                onQuickCreateTemplate = { tpl ->
                                    viewModel.generateTemplateDocument(tpl)
                                    navigateTo(FilesRoute)
                                }
                            )
                        }
                        composable<AiChatRoute> {
                            AiChatScreen(
                                chatState = chatUi,
                                conversations = conversations,
                                messages = activeMessages,
                                downloadedModels = downloadedModels,
                                inferenceState = inferenceState,
                                activeCharacter = activeChatCharacter,
                                activeConversation = activeConversation,
                                onCycleAlternateFirstMessage = viewModel::cycleAlternateFirstMessage,
                                onUpdateUserPersonaName = viewModel::updateActiveUserPersonaName,
                                onNewConversation = viewModel::createNewConversation,
                                onSelectConversation = viewModel::selectConversation,
                                onLoadModel = viewModel::loadModel,
                                onUpdateSettings = viewModel::updateChatSettings,
                                onSendMessage = viewModel::sendChatMessage,
                                onStopGeneration = viewModel::stopChatGeneration,
                                onDismissError = viewModel::clearChatError,
                                onGoToModels = { navigateTo(ModelsRoute) }
                            )
                        }
                        composable<CharactersRoute> {
                            CharactersScreen(
                                characters = characters,
                                studioState = characterStudio,
                                downloadedModels = downloadedModels,
                                inferenceState = inferenceState,
                                onOpenNewStudio = viewModel::openNewCharacterStudio,
                                onEditCharacter = viewModel::editCharacter,
                                onDeleteCharacter = viewModel::deleteCharacter,
                                onStartRoleplayChat = { charEntity ->
                                    viewModel.startRoleplayChat(charEntity) {
                                        navigateTo(AiChatRoute)
                                    }
                                },
                                onCloseStudio = viewModel::closeCharacterStudio,
                                onSetStep = viewModel::setCharacterStep,
                                onUpdateDraft = viewModel::updateCharacterDraft,
                                onClearDraft = viewModel::clearCharacterDraft,
                                onSaveCharacter = viewModel::saveCharacter,
                                onOpenGenerateModal = viewModel::openAiGenerateModal,
                                onDismissGenerateModal = viewModel::dismissAiGenerateModal,
                                onAutoGenerateWithAi = viewModel::autoGenerateCharacterWithAi,
                                onPickMedia = viewModel::pickCharacterMedia,
                                onPickGalleryMedia = viewModel::pickCharacterGalleryMedia,
                                onRemoveGalleryImage = viewModel::removeCharacterGalleryImage,
                                onImportLorebook = viewModel::importCharacterLorebook,
                                onImportCharacterPng = viewModel::importCharacterCardPng,
                                onConfirmImportCharacterPng = viewModel::confirmImportCharacterCard,
                                onDismissImportCharacterPng = viewModel::dismissCharacterCardImport
                            )
                        }
                        composable<ModelsRoute> {
                            ModelsScreen(
                                discoveryState = modelsUi,
                                downloadedModels = downloadedModels,
                                downloadHistory = downloadHistory,
                                inferenceState = inferenceState,
                                offlineMode = prefs.offlineMode,
                                evaluateLocalCompatibility = viewModel::evaluateDownloadedCompatibility,
                                onSelectSource = viewModel::setDiscoverySource,
                                onUpdateQuery = viewModel::updateSearchQuery,
                                onSearch = viewModel::searchModels,
                                onLoadMore = viewModel::loadMoreModels,
                                onInspectModel = viewModel::inspectModel,
                                onSelectRuntimeFile = viewModel::selectModelRuntimeFile,
                                onDismissDetail = viewModel::dismissModelDetail,
                                onDownloadModel = viewModel::downloadModel,
                                onUpdateOllamaInput = viewModel::updateOllamaInput,
                                onLookupOllama = viewModel::lookupOllamaModel,
                                onDownloadOllama = viewModel::downloadOllamaModel,
                                onPauseDownload = viewModel::pauseDownload,
                                onResumeDownload = viewModel::resumeDownload,
                                onCancelDownload = viewModel::cancelDownload,
                                onLoadModel = viewModel::loadModel,
                                onUnloadModel = viewModel::unloadActiveModel,
                                onDeleteModel = viewModel::deleteDownloadedModel,
                                availableRamBytes = hardware.availablePhysicalRamBytes,
                                totalRamBytes = hardware.totalPhysicalRamBytes,
                                onDismissRuntimeError = viewModel::clearInferenceError,
                                onDismissSearchError = viewModel::clearSearchError,
                                onDismissOllamaError = viewModel::clearOllamaError
                            )
                        }
                        composable<AgentModeRoute> {
                            AgentModeScreen(
                                agentState = agentState,
                                recentTasks = recentTasks,
                                downloadedModels = downloadedModels,
                                inferenceState = inferenceState,
                                onLoadModel = viewModel::loadModel,
                                onStartAgent = viewModel::startAgent,
                                onApproveAction = viewModel::approveAgentAction,
                                onCancelAgent = viewModel::cancelAgent,
                                onClearAgent = viewModel::clearAgentOutput,
                                onOpenFiles = { navigateTo(FilesRoute) },
                                onGoToModels = { navigateTo(ModelsRoute) }
                            )
                        }
                        composable<McpToolsRoute> {
                            McpToolsScreen(
                                statuses = mcpStatuses,
                                logs = mcpLogs,
                                toolOutput = mcpToolOutput,
                                gmailAuthState = gmailAuth,
                                onToggleServer = viewModel::toggleMcpServer,
                                onExecuteTool = viewModel::executeMcpToolDirect,
                                onDismissToolOutput = viewModel::dismissMcpToolOutput,
                                onClearLogs = viewModel::clearMcpLogs,
                                onOpenSettings = { navigateTo(SettingsRoute) }
                            )
                        }
                        composable<FilesRoute> {
                            FilesScreen(
                                files = workspaceFiles,
                                filePreview = filePreview,
                                requireDeleteConfirmation = prefs.requireFileDeleteConfirmation,
                                resolveFile = viewModel::resolveWorkspaceFile,
                                onRefresh = viewModel::refreshWorkspaceFiles,
                                onGenerateTemplate = { tpl -> viewModel.generateTemplateDocument(tpl) },
                                onPreviewFile = viewModel::previewWorkspaceFile,
                                onClosePreview = viewModel::closeFilePreview,
                                onDeleteFile = viewModel::deleteWorkspaceFile
                            )
                        }
                        composable<DeviceMonitorRoute> {
                            DeviceMonitorScreen(
                                hardware = hardware,
                                inferenceState = inferenceState,
                                onRefresh = viewModel::refreshHardware
                            )
                        }
                        composable<SettingsRoute> {
                            SettingsScreen(
                                prefs = prefs,
                                hasHfTokenSaved = hasHfToken,
                                gmailAuthState = gmailAuth,
                                onSetTheme = viewModel::setThemeMode,
                                onSetOfflineMode = viewModel::setOfflineMode,
                                onSaveHfToken = viewModel::saveHuggingFaceToken,
                                onSaveGmailClientId = viewModel::saveGmailClientId,
                                onStartGmailOAuth = { clientId -> viewModel.startGmailOAuth(clientId) },
                                onDisconnectGmail = viewModel::disconnectGmail,
                                onUpdateSecurityToggles = viewModel::updateSecurityToggles,
                                onUpdateMaxIterations = viewModel::updateMaxAgentIterations
                            )
                        }
                    }
                }
            }
        }
        }

        AnimatedVisibility(
            visible = inferenceState.isLoading && !hideLoadingPopup,
            enter = fadeIn(tween(220)) + scaleIn(initialScale = 0.96f, animationSpec = tween(220)),
            exit = fadeOut(tween(180)) + scaleOut(targetScale = 0.96f, animationSpec = tween(180))
        ) {
            ModelLoadingPopup(
                inferenceState = inferenceState,
                onDismissToBackground = { hideLoadingPopup = true }
            )
        }
    }
}

@Composable
private fun ModelLoadingPopup(
    inferenceState: InferenceRuntimeState,
    onDismissToBackground: () -> Unit
) {
    val model = inferenceState.activeModel
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.65f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .testTag("model_loading_popup"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 360.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(30.dp),
                    strokeWidth = 2.5.dp,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Loading Local Model",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = model?.displayName ?: "Initializing local engine…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = buildString {
                    model?.let {
                        append("${ModelCompatibilityManager.formatParamsOrUnknown(it.parameterBillions.takeIf { p -> p > 0.0 })} · ${it.quantization}")
                    }
                    inferenceState.activeBackend?.let {
                        if (isNotEmpty()) append(" · ")
                        append(it.label)
                    }
                    if (inferenceState.estimatedModelRamBytes > 0L) {
                        if (isNotEmpty()) append(" · ")
                        append("Est. ${ModelCompatibilityManager.formatBytes(inferenceState.estimatedModelRamBytes)}")
                    }
                }
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .clip(RoundedCornerShape(1.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                )
                Text(
                    text = inferenceState.loadingStatusText ?: "Preparing weights and KV cache on device…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                TextButton(
                    onClick = onDismissToBackground,
                    modifier = Modifier.testTag("hide_loading_popup_btn")
                ) {
                    Text("Run in Background")
                }
            }
        }
    }
}
